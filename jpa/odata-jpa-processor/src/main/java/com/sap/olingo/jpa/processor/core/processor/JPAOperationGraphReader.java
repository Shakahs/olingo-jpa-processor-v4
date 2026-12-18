package com.sap.olingo.jpa.processor.core.processor;

import java.lang.reflect.Field;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;

import jakarta.persistence.EntityManager;
import jakarta.persistence.OneToMany;
import org.apache.olingo.commons.api.data.Entity;
import org.apache.olingo.server.api.OData;
import org.apache.olingo.server.api.ODataApplicationException;
import org.apache.olingo.server.api.ServiceMetadata;
import org.apache.olingo.commons.api.edm.FullQualifiedName;
import org.apache.olingo.commons.api.edm.EdmProperty;

import com.sap.olingo.jpa.metadata.api.JPAOperationEntityReader;
import com.sap.olingo.jpa.metadata.core.edm.mapper.api.JPAEntityType;
import com.sap.olingo.jpa.metadata.core.edm.mapper.api.JPAServiceDocument;
import com.sap.olingo.jpa.metadata.core.edm.mapper.exception.ODataJPAModelException;
import com.sap.olingo.jpa.processor.core.modify.JPAConversionHelper;

/** The operation owns validation and persistence of the decoded aggregate. */
final class JPAOperationGraphReader implements JPAOperationEntityReader {
  private final OData odata;
  private final JPAServiceDocument model;
  private final EntityManager manager;
  private final ServiceMetadata metadata;
  private final JPAConversionHelper conversion = new JPAConversionHelper();

  JPAOperationGraphReader(OData odata, JPAServiceDocument model, EntityManager manager, ServiceMetadata metadata) {
    this.odata = odata;
    this.model = model;
    this.manager = manager;
    this.metadata = metadata;
  }

  @Override
  public <T> T readRecord(Class<T> type, Entity value) throws ODataApplicationException {
    try {
      var entity = model.getEntity(type);
      if (entity == null) throw invalid("The entity type is not available");
      return type.cast(readEntity(entity, value));
    } catch (ODataJPAModelException | ReflectiveOperationException failure) {
      throw new ODataApplicationException("The operation parameter could not be mapped", 500, Locale.ROOT, failure);
    } catch (IllegalArgumentException | java.time.DateTimeException failure) {
      throw invalid("An operation parameter has an invalid value");
    }
  }

  private Object readEntity(JPAEntityType type, Entity value)
      throws ODataJPAModelException, ReflectiveOperationException, ODataApplicationException {
    var record = type.getTypeClass().getDeclaredConstructor().newInstance();
    var edmType = metadata.getEdm().getEntityType(type.getExternalFQN());
    if (edmType == null) throw invalid("The entity type is not available");
    for (var property : value.getProperties()) {
      if (property.isNull()) continue;
      if (edmType.getProperty(property.getName()) instanceof EdmProperty declared
          && declared.getAnnotations().stream().anyMatch(annotation -> annotation.getTerm() != null
              && new FullQualifiedName("Org.OData.Core.V1", "Computed").equals(annotation.getTerm().getFullQualifiedName())
              && annotation.getExpression().isConstant()
              && Boolean.parseBoolean(annotation.getExpression().asConstant().getValueAsString()))) continue;
      var path = type.getPath(property.getName());
      if (path == null || path.getLeaf().isTransient()) {
        throw invalid("The operation cannot record property " + property.getName());
      }
      var attributes = conversion.convertProperties(odata, type, List.of(property));
      for (var attribute : attributes.entrySet()) {
        var field = mappedField(type, attribute.getKey());
        field.set(record, convertDateTime(field, attribute.getValue()));
      }
    }
    if (!value.getNavigationBindings().isEmpty()) throw invalid("Record references must use their key properties");
    for (var link : value.getNavigationLinks()) {
      var association = type.getAssociationPath(link.getTitle());
      if (association == null) throw invalid("Unknown record relationship " + link.getTitle());
      var field = mappedField(type, association.getLeaf().getInternalName());
      var collection = field.getAnnotation(OneToMany.class);
      if (collection == null || collection.mappedBy().isEmpty() || link.getInlineEntitySet() == null)
        throw invalid("Only owned record collections may be supplied inline");
      var childType = (JPAEntityType) association.getTargetType();
      var children = new ArrayList<>();
      for (var childValue : link.getInlineEntitySet().getEntities()) {
        var child = readEntity(childType, childValue);
        for (var join : association.getJoinColumnsList()) {
          var parentKey = mappedField(type, join.getLeftPath().getLeaf().getInternalName()).get(record);
          var childKey = mappedField(childType, join.getRightPath().getLeaf().getInternalName());
          var stated = childKey.get(child);
          // An operation may allocate new keys for a supplied record template. Preserve stated keys for its validation.
          if (stated == null) childKey.set(child, parentKey);
        }
        mappedField(childType, collection.mappedBy()).set(child, record);
        children.add(child);
      }
      field.set(record, children);
    }
    return record;
  }

  private Field mappedField(JPAEntityType type, String name) throws ODataApplicationException {
    var member = manager.getMetamodel().entity(type.getTypeClass()).getAttribute(name).getJavaMember();
    if (!(member instanceof Field field) || !field.trySetAccessible()) throw invalid("Invalid record mapping for " + name);
    return field;
  }

  private static Object convertDateTime(Field field, Object value) {
    if (field.getType() == LocalDateTime.class) {
      if (value instanceof String text) return LocalDateTime.parse(text);
      if (value instanceof LocalDate date) return date.atStartOfDay();
      if (value instanceof Calendar date) return date.toInstant().atZone(date.getTimeZone().toZoneId()).toLocalDateTime();
    }
    return value;
  }

  private static ODataApplicationException invalid(String reason) {
    return new ODataApplicationException(reason, 400, Locale.ROOT);
  }
}
