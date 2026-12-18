package com.sap.olingo.jpa.processor.core.api;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import jakarta.persistence.CascadeType;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityExistsException;
import jakarta.persistence.OneToMany;
import jakarta.persistence.criteria.Predicate;
import jakarta.validation.Validation;
import jakarta.validation.Validator;

import org.apache.olingo.commons.api.edm.FullQualifiedName;
import org.apache.olingo.commons.api.edm.provider.CsdlEdmProvider;
import org.apache.olingo.commons.api.ex.ODataException;
import org.apache.olingo.commons.api.ex.ODataErrorDetail;
import org.apache.olingo.commons.api.http.HttpMethod;
import org.apache.olingo.commons.api.http.HttpStatusCode;
import org.hibernate.exception.ConstraintViolationException;

import com.sap.olingo.jpa.metadata.core.edm.annotation.EdmEntityType;
import com.sap.olingo.jpa.metadata.core.edm.annotation.EdmVisibleFor;
import com.sap.olingo.jpa.metadata.core.edm.annotation.EntityWritePermissions;
import com.sap.olingo.jpa.metadata.core.edm.annotation.ODataRecordWriteValidationGroup;
import com.sap.olingo.jpa.metadata.core.edm.annotation.RecordFieldEditPermissions;
import com.sap.olingo.jpa.metadata.core.edm.mapper.exception.ODataJPAModelException;
import com.sap.olingo.jpa.metadata.core.edm.mapper.api.JPAEntityType;
import com.sap.olingo.jpa.processor.core.exception.ODataJPAProcessException;
import com.sap.olingo.jpa.processor.core.modify.JPAUpdateResult;
import com.sap.olingo.jpa.processor.core.processor.JPARequestEntity;
import com.sap.olingo.jpa.processor.core.query.JPAAbstractQuery;

/** Managed field-access entities. The request processor owns the transaction, including change sets. */
// [impl -> dsn~change-records-through-sap~1,dsn~enforce-odata-record-and-property-access~1]
public final class JPAManagedRecordHandler extends JPAAbstractCUDRequestHandler {
  private final CsdlEdmProvider contract;

  public JPAManagedRecordHandler(CsdlEdmProvider contract) {
    this.contract = contract;
  }

  static final class RecordError extends ODataJPAProcessException {
    private static final long serialVersionUID = 1L;
    final List<ODataErrorDetail> details;

    RecordError(String code, HttpStatusCode status, List<ODataErrorDetail> details) {
      this(code, code, status, details);
    }

    RecordError(String code, String message, HttpStatusCode status, List<ODataErrorDetail> details) {
      super(code, message, status, new String[0]);
      this.details = details;
    }

    @Override public String getODataErrorCode() { return id; }
    @Override protected String getBundleName() { return null; }
  }

  public static ODataJPAProcessException denyWrite() {
    return new RecordError("AccessForbidden", "You do not have permission to make this change.",
        HttpStatusCode.FORBIDDEN, List.of());
  }

  private static void requirePermissions(JPARequestEntity request, String[] permissions)
      throws ODataJPAProcessException {
    if (permissions.length == 0 || !request.getGroups().containsAll(Arrays.asList(permissions)))
      throw denyWrite();
  }

  private static void requireVisibility(JPARequestEntity request, EdmVisibleFor visibility)
      throws ODataJPAProcessException {
    if (visibility != null && visibility.value().length != 0
        && Collections.disjoint(request.getGroups(), Arrays.asList(visibility.value())))
      throw denyWrite();
  }

  private static EntityWritePermissions authorizeEntity(JPARequestEntity request) throws ODataJPAProcessException {
    var type = request.getEntityType().getTypeClass();
    var visibility = type.getAnnotation(EdmEntityType.class);
    if (visibility != null) requireVisibility(request, visibility.visibleFor());
    return type.getAnnotation(EntityWritePermissions.class);
  }

  private static Field mappedField(EntityManager em, JPARequestEntity request, String name)
      throws ODataJPAProcessException {
    var member = em.getMetamodel().entity(request.getEntityType().getTypeClass()).getAttribute(name).getJavaMember();
    if (!(member instanceof Field field) || !field.trySetAccessible()) throw denyWrite();
    requireVisibility(request, field.getAnnotation(EdmVisibleFor.class));
    return field;
  }

  private static void authorizeFields(EntityManager em, JPARequestEntity request, boolean insert)
      throws ODataJPAProcessException {
    for (var name : request.getData().keySet()) {
      var field = mappedField(em, request, name);
      var edit = field.getAnnotation(RecordFieldEditPermissions.class);
      if (edit == null || (!insert && (field.isAnnotationPresent(jakarta.persistence.Id.class)
          || field.isAnnotationPresent(jakarta.persistence.EmbeddedId.class)))) throw denyWrite();
      if (!insert || edit.value().length != 0) requirePermissions(request, edit.value());
    }
  }

  private static Object selectRecord(EntityManager em, JPARequestEntity request, Object written)
      throws ODataJPAProcessException {
    return selectRecord(em, request, request.getEntityType(), request.getKeys(), written);
  }

  private static Object selectRecord(EntityManager em, JPARequestEntity request, JPAEntityType type,
      Map<String, Object> keyValues, Object written) throws ODataJPAProcessException {
    var builder = em.getCriteriaBuilder();
    var selection = builder.createQuery(Object.class);
    var root = selection.from(type.getTypeClass());
    var predicates = new ArrayList<Predicate>();
    try {
      var scope = JPAAbstractQuery.createProtectionWhereForEntityType(builder, selection, request.getClaims(), type, root);
      if (written != null) {
        if (scope == null) return written;
        predicates.add(builder.equal(root, written));
      } else {
        var keys = type.getKey();
        if (keys.isEmpty() || keys.size() != keyValues.size()) throw denyWrite();
        for (var key : keys) {
          var name = key.getInternalName();
          var value = keyValues.get(name);
          if (value == null) throw denyWrite();
          predicates.add(builder.equal(root.get(name), value));
        }
      }
      if (scope != null) predicates.add(builder.isTrue(scope));
      selection.select(root).where(predicates.toArray(Predicate[]::new));
      var matches = em.createQuery(selection).getResultList();
      if (matches.isEmpty() && written == null)
        throw new RecordError(type.getExternalName() + "Missing", HttpStatusCode.NOT_FOUND, List.of());
      if (matches.size() != 1) throw denyWrite();
      return matches.get(0);
    } catch (ODataJPAModelException failure) {
      throw new RecordError("InvalidMapping", HttpStatusCode.INTERNAL_SERVER_ERROR, List.of());
    }
  }

  @Override
  public void deleteEntity(JPARequestEntity request, EntityManager em) throws ODataJPAProcessException {
    var permissions = authorizeEntity(request);
    if (permissions == null) throw denyWrite();
    requirePermissions(request, permissions.delete());
    em.remove(selectRecord(em, request, null));
  }

  @Override
  public JPAUpdateResult updateEntity(JPARequestEntity request, EntityManager em, HttpMethod method)
      throws ODataJPAProcessException {
    if (method != HttpMethod.PATCH)
      throw new RecordError("MethodNotAllowed", HttpStatusCode.METHOD_NOT_ALLOWED, List.of());
    authorizeEntity(request);
    if (!request.getRelatedEntities().isEmpty() || !request.getRelationLinks().isEmpty()
        || request.getData().isEmpty()) throw denyWrite();
    authorizeFields(em, request, false);
    var record = selectRecord(em, request, null);
    try {
      applyFields(em, request, record);
      validateRecord(request, record);
    } catch (ReflectiveOperationException failure) {
      throw new RecordError("InvalidMapping", HttpStatusCode.INTERNAL_SERVER_ERROR, List.of());
    }
    return new JPAUpdateResult(false, selectRecord(em, request, record));
  }

  @Override
  public Object createEntity(JPARequestEntity request, EntityManager em) throws ODataJPAProcessException {
    var records = new ArrayList<Map.Entry<JPARequestEntity, Object>>();
    try {
      var root = createRecord(em, request);
      composeChildren(em, request, root, records);
      for (var entry : records) validateRecord(entry.getKey(), entry.getValue());
      em.persist(root);
      // Materialize generated properties and surface key conflicts before SAP serializes the response.
      // The surrounding change set still owns the transaction.
      em.flush();
      for (var entry : records) selectRecord(em, entry.getKey(), entry.getValue());
      return root;
    } catch (EntityExistsException duplicate) {
      throw new RecordError("DuplicateRecord", HttpStatusCode.CONFLICT, List.of());
    } catch (ConstraintViolationException violation) {
      if (violation.getKind() != ConstraintViolationException.ConstraintKind.UNIQUE) throw violation;
      throw new RecordError("DuplicateRecord", HttpStatusCode.CONFLICT, List.of());
    } catch (ReflectiveOperationException | ODataJPAModelException failure) {
      throw new RecordError("InvalidMapping", HttpStatusCode.INTERNAL_SERVER_ERROR, List.of());
    }
  }

  private Object createRecord(EntityManager em, JPARequestEntity request)
      throws ReflectiveOperationException, ODataJPAModelException, ODataJPAProcessException {
    var permissions = authorizeEntity(request);
    if (permissions == null || !request.getKeys().isEmpty()) throw denyWrite();
    requirePermissions(request, permissions.insert());
    for (var binding : request.getRelationLinks().entrySet()) {
      if (binding.getKey().getLeaf().isCollection() || binding.getValue().size() != 1) throw denyWrite();
      for (var column : binding.getValue().get(0).getValues().entrySet()) {
        if (request.getData().containsKey(column.getKey())
            && !Objects.equals(request.getData().get(column.getKey()), column.getValue())) throw denyWrite();
        request.getData().put(column.getKey(), column.getValue());
      }
    }
    authorizeFields(em, request, true);
    var constructor = request.getEntityType().getTypeClass().getDeclaredConstructor();
    if (!constructor.trySetAccessible()) throw denyWrite();
    var parent = constructor.newInstance();
    for (var binding : request.getRelationLinks().entrySet()) {
      var link = binding.getValue().get(0);
      var target = link.getEntityType();
      var visibility = target.getTypeClass().getAnnotation(EdmEntityType.class);
      if (visibility != null) requireVisibility(request, visibility.visibleFor());
      var association = mappedField(em, request, binding.getKey().getLeaf().getInternalName());
      association.set(parent, selectRecord(em, request, target, link.getRelatedKeys(), null));
    }
    applyFields(em, request, parent);
    return parent;
  }

  private void composeChildren(EntityManager em, JPARequestEntity request, Object parent,
      List<Map.Entry<JPARequestEntity, Object>> records)
      throws ReflectiveOperationException, ODataJPAModelException, ODataJPAProcessException {
    records.add(Map.entry(request, parent));
    for (var children : request.getRelatedEntities().entrySet()) {
      var path = children.getKey();
      var association = mappedField(em, request, path.getLeaf().getInternalName());
      var mapping = association.getAnnotation(OneToMany.class);
      if (mapping == null || mapping.mappedBy().isEmpty() || Arrays.stream(mapping.cascade())
          .noneMatch(cascade -> cascade == CascadeType.PERSIST || cascade == CascadeType.ALL)) throw denyWrite();
      Collection<Object> inserted = java.util.Set.class.isAssignableFrom(association.getType())
          ? new java.util.LinkedHashSet<>() : new ArrayList<>();
      for (var childRequest : children.getValue()) {
        var child = createRecord(em, childRequest);
        for (var join : path.getJoinColumnsList()) {
          var parentKey = mappedField(em, request, join.getLeftPath().getLeaf().getInternalName()).get(parent);
          var name = join.getRightPath().getLeaf().getInternalName();
          var foreignKey = mappedField(em, childRequest, name);
          if (childRequest.getData().containsKey(name) && !Objects.equals(parentKey, foreignKey.get(child)))
            throw denyWrite();
          if (parentKey != null) foreignKey.set(child, parentKey);
        }
        mappedField(em, childRequest, mapping.mappedBy()).set(child, parent);
        composeChildren(em, childRequest, child, records);
        if (!inserted.add(child)) throw new RecordError("DuplicateRecord", HttpStatusCode.BAD_REQUEST, List.of());
      }
      association.set(parent, inserted);
    }
  }

  private static final class RecordValidation {
    static final Validator VALIDATOR = Validation.buildDefaultValidatorFactory().getValidator();
  }

  private static void applyFields(EntityManager em, JPARequestEntity request, Object record)
      throws ODataJPAProcessException, IllegalAccessException {
    for (var entry : request.getData().entrySet())
      mappedField(em, request, entry.getKey()).set(record, entry.getValue());
  }

  private void validateRecord(JPARequestEntity request, Object record) throws ODataJPAProcessException {
    var errors = new ArrayList<ODataErrorDetail>();
    for (var entry : request.getData().entrySet()) {
      var name = entry.getKey();
      var value = entry.getValue();
      try {
        var entity = contract.getEntityType(request.getEntityType().getExternalFQN());
        var attribute = request.getEntityType().getAttribute(name).orElseThrow(JPAManagedRecordHandler::denyWrite);
        var property = entity.getProperty(attribute.getExternalName());
        if (property == null) throw denyWrite();
        if (value == null) continue;
        var definition = contract.getTypeDefinition(new FullQualifiedName(property.getType()));
        if (definition == null) continue;
        for (var annotation : definition.getAnnotations()) {
          if (!"Org.OData.Validation.V1.AllowedValues".equals(annotation.getTerm())
              && !"Validation.AllowedValues".equals(annotation.getTerm())) continue;
          var permitted = annotation.getExpression().asDynamic().asCollection().getItems().stream()
              .flatMap(item -> item.asDynamic().asRecord().getPropertyValues().stream())
              .anyMatch(item -> "Value".equals(item.getProperty()) &&
                  Objects.equals(value, item.getValue().asConstant().getValue()));
          if (!permitted)
            errors.add(new ODataErrorDetail().setTarget(attribute.getExternalName())
                .setMessage("Choose one of the listed values"));
        }
      } catch (ODataJPAProcessException failure) {
        throw failure;
      } catch (ODataException failure) {
        throw new RecordError("InvalidMapping", HttpStatusCode.INTERNAL_SERVER_ERROR, List.of());
      }
    }
    for (var violation : RecordValidation.VALIDATOR.validate(record, ODataRecordWriteValidationGroup.class))
      errors.add(new ODataErrorDetail().setTarget(violation.getPropertyPath().toString())
          .setMessage(violation.getMessage()));
    if (!errors.isEmpty()) throw new RecordError("RejectedFields", HttpStatusCode.BAD_REQUEST, errors);
  }
}
