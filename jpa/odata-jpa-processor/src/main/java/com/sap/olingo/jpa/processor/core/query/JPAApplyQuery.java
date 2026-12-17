package com.sap.olingo.jpa.processor.core.query;

import com.sap.olingo.jpa.metadata.core.edm.mapper.api.JPAEntityType;
import com.sap.olingo.jpa.metadata.core.edm.mapper.api.JPAPath;
import com.sap.olingo.jpa.metadata.core.edm.mapper.api.JPAStructuredType;
import com.sap.olingo.jpa.processor.core.api.JPAODataRequestContextAccess;
import com.sap.olingo.jpa.processor.core.exception.ODataJPANotImplementedException;
import jakarta.persistence.Tuple;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.From;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.Order;
import jakarta.persistence.criteria.Selection;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;
import org.apache.olingo.commons.api.data.ComplexValue;
import org.apache.olingo.commons.api.data.ContextURL;
import org.apache.olingo.commons.api.data.Entity;
import org.apache.olingo.commons.api.data.EntityCollection;
import org.apache.olingo.commons.api.data.Property;
import org.apache.olingo.commons.api.data.ValueType;
import org.apache.olingo.commons.api.edm.EdmPrimitiveTypeKind;
import org.apache.olingo.commons.api.edm.FullQualifiedName;
import org.apache.olingo.commons.api.edm.provider.CsdlAbstractEdmProvider;
import org.apache.olingo.commons.api.edm.provider.CsdlComplexType;
import org.apache.olingo.commons.api.edm.provider.CsdlEntityType;
import org.apache.olingo.commons.api.edm.provider.CsdlProperty;
import org.apache.olingo.commons.api.ex.ODataException;
import org.apache.olingo.commons.api.format.ContentType;
import org.apache.olingo.commons.api.http.HttpHeader;
import org.apache.olingo.commons.core.edm.EdmEntityTypeImpl;
import org.apache.olingo.commons.core.edm.EdmProviderImpl;
import org.apache.olingo.server.api.OData;
import org.apache.olingo.server.api.ODataApplicationException;
import org.apache.olingo.server.api.ODataResponse;
import org.apache.olingo.server.api.ServiceMetadata;
import org.apache.olingo.server.api.serializer.EntityCollectionSerializerOptions;
import org.apache.olingo.server.api.uri.UriResource;
import org.apache.olingo.server.api.uri.UriResourceCount;
import org.apache.olingo.server.api.uri.UriResourceNavigation;
import org.apache.olingo.server.api.uri.UriResourceProperty;
import org.apache.olingo.server.api.uri.queryoption.apply.Aggregate;
import org.apache.olingo.server.api.uri.queryoption.apply.AggregateExpression;
import org.apache.olingo.server.api.uri.queryoption.apply.Filter;
import org.apache.olingo.server.api.uri.queryoption.apply.GroupBy;
import org.apache.olingo.server.api.uri.queryoption.expression.Member;
import org.hibernate.query.criteria.JpaCriteriaQuery;

// [impl -> dsn~share-odata-collections-across-consumers~1]
/** SAP root query with a transformed projection instead of a persistent entity selection. */
public final class JPAApplyQuery extends JPAAbstractRootJoinQuery {
  private final Map<String, Expression<?>> projections = new LinkedHashMap<>();
  private final Map<String, List<JPAAssociationStep>> parents = new LinkedHashMap<>();
  private final Map<String, From<?, ?>> related = new LinkedHashMap<>();
  private final Map<String, EdmPrimitiveTypeKind> projectedTypes = new LinkedHashMap<>();

  private record JPAAssociationStep(String path, String attribute, JPAEntityType type) {}
  private final Map<String, Expression<?>> keys = new LinkedHashMap<>();

  public JPAApplyQuery(OData odata, JPAODataRequestContextAccess context) throws ODataException {
    super(odata, context);
  }

  public void writeResult(ServiceMetadata metadata, ContentType format, ODataResponse response)
      throws ODataException {
    var items = uriResource.getApplyOption().getApplyItems();
    int first = items.getFirst() instanceof Filter ? 1 : 0;
    if (items.size() != first + 1 || first == 1 && uriResource.getFilterOption() != null
        || uriResource.getExpandOption() != null || uriResource.getSelectOption() != null) {
      throw new ODataJPANotImplementedException("Unsupported $apply combination");
    }
    var transformation = items.get(first);
    var paths = new LinkedHashMap<String, JPAPath>();
    Aggregate aggregate = null;
    if (transformation instanceof GroupBy grouping) {
      for (var key : grouping.getGroupByItems()) {
        if (key.isRollupAll() || !key.getRollup().isEmpty()) {
          throw new ODataJPANotImplementedException("rollup");
        }
        resolvePath(key.getPath(), paths);
      }
      if (grouping.getApplyOption() != null) {
        var nested = grouping.getApplyOption().getApplyItems();
        if (nested.size() != 1 || !(nested.getFirst() instanceof Aggregate measures)) {
          throw new ODataJPANotImplementedException("groupby transformation");
        }
        aggregate = measures;
      }
    } else if (transformation instanceof Aggregate measures) {
      aggregate = measures;
    } else {
      throw new ODataJPANotImplementedException(transformation.getKind().name());
    }
    var keyNames = List.copyOf(paths.keySet());
    if (aggregate != null) {
      for (var measure : aggregate.getExpressions()) {
        if (measure.getExpression() instanceof Member member && measure.getStandardMethod() != null
            && measure.getFrom().isEmpty()) {
          resolvePath(member.getResourcePath().getUriResourceParts(), paths);
        } else if (measure.getPath() != null && measure.getPath().size() > 1
            && measure.getPath().getLast() instanceof UriResourceCount) {
          resolvePath(measure.getPath().subList(0, measure.getPath().size() - 1), paths);
        } else if (measure.getPath() == null || measure.getPath().size() != 1
            || !(measure.getPath().getFirst() instanceof UriResourceCount)) {
          throw new ODataJPANotImplementedException("aggregate expression");
        }
      }
    }
    Map<String, From<?, ?>> joins;
    try {
      joins = createFromClause(List.of(), paths.entrySet().stream()
          .filter(entry -> parents.get(entry.getKey()).isEmpty()).map(Map.Entry::getValue).toList(), cq, lastInfo);
    } catch (JPANoSelectionException denied) {
      throw new ODataApplicationException("Selection denied", 403, Locale.ROOT);
    }
    for (var name : keyNames) {
      var key = ExpressionUtility.convertToCriteriaPath(joins, joinParent(name), paths.get(name));
      keys.put(name, key);
      addProjection(name, key, paths.get(name).getLeaf().getEdmType());
    }
    if (aggregate != null) {
      for (var measure : aggregate.getExpressions()) {
        addAggregate(measure, joins, paths);
      }
    }
    cq.multiselect(new ArrayList<Selection<?>>(projections.values()));
    var predicate = createWhere();
    if (predicate != null) cq.where(predicate);
    if (!keys.isEmpty()) cq.groupBy(new ArrayList<>(keys.values()));
    var rows = new EntityCollection();
    if (uriResource.getCountOption() != null && uriResource.getCountOption().getValue()) {
      var count = ((JpaCriteriaQuery<Tuple>) cq).createCountQuery();
      rows.setCount(Math.toIntExact(em.createQuery(count).getSingleResult()));
    }
    orderGroups();
    var query = em.createQuery(cq);
    addTopSkip(query);
    var binding = Utility.determineBindingTarget(uriResource.getUriResourceParts());
    var typeName = binding.getEntityType().getFullQualifiedName();
    var projection = new ResultProjection();
    projectedTypes.forEach(projection::addColumn);
    for (var row : query.getResultList()) {
      var entity = new Entity();
      projection.populate(row, entity.getProperties(), "", projection.fields);
      rows.getEntities().add(entity);
    }
    var resultType = new EdmEntityTypeImpl(new EdmProviderImpl(projection), typeName,
        new CsdlEntityType().setName(typeName.getName()).setProperties(projection.fields));
    var context = ContextURL.with().entitySetOrSingletonOrType(binding.getName())
        .selectList(String.join(",", projections.keySet())).build();
    var options = EntityCollectionSerializerOptions.with().contextURL(context)
        .count(uriResource.getCountOption()).build();
    response.setContent(odata.createSerializer(format)
        .entityCollection(metadata, resultType, rows, options).getContent());
    response.setHeader(HttpHeader.CONTENT_TYPE, format.toContentTypeString());
    response.setStatusCode(200);
  }

  private static String pathName(List<UriResource> parts) {
    return parts.stream().map(UriResource::getSegmentValue).collect(Collectors.joining("/"));
  }

  private void resolvePath(List<UriResource> parts, Map<String, JPAPath> paths) throws ODataException {
    JPAStructuredType owner = jpaEntity;
    var chain = new ArrayList<JPAAssociationStep>();
    int index = 0;
    while (index < parts.size() && parts.get(index) instanceof UriResourceNavigation navigation) {
      var association = owner.getAssociationPath(navigation.getProperty().getName());
      if (association == null || navigation.isCollection()
          || !(association.getTargetType() instanceof JPAEntityType entity)) {
        throw new ODataApplicationException("Invalid grouping association", 400, Locale.ROOT);
      }
      chain.add(new JPAAssociationStep(pathName(parts.subList(0, ++index)),
          association.getLeaf().getInternalName(), entity));
      owner = entity;
    }
    if (index == parts.size() || !(parts.getLast() instanceof UriResourceProperty)) {
      throw new ODataJPANotImplementedException("aggregate path");
    }
    var path = owner.getPath(pathName(parts.subList(index, parts.size())));
    if (path == null || !path.isPartOfGroups(groups)) {
      throw new ODataApplicationException("Selection denied", 403, Locale.ROOT);
    }
    var name = pathName(parts);
    parents.put(name, chain);
    paths.put(name, path);
  }

  private From<?, ?> joinParent(String name) throws ODataException {
    From<?, ?> from = target;
    for (var step : parents.get(name)) {
      if (!related.containsKey(step.path())) {
        var join = from.join(step.attribute(), JoinType.LEFT);
        var protection = createProtectionWhereForEntityType(claimsProvider, step.type(), join);
        if (protection != null) join.on(protection);
        related.put(step.path(), join);
      }
      from = related.get(step.path());
    }
    return from;
  }

  // Grouping preserves the shape of the selected paths. Give Olingo only the
  // projected properties so it never serializes unselected entity fields.
  private static final class ResultProjection extends CsdlAbstractEdmProvider {
    private final List<CsdlProperty> fields = new ArrayList<>();
    private final Map<FullQualifiedName, CsdlComplexType> structures = new LinkedHashMap<>();

    @Override
    public CsdlComplexType getComplexType(FullQualifiedName name) {
      return structures.get(name);
    }

    void addColumn(String path, EdmPrimitiveTypeKind kind) {
      var members = fields;
      var prefix = new StringBuilder();
      var parts = path.split("/");
      for (int i = 0; i < parts.length - 1; ++i) {
        var field = parts[i];
        prefix.append('P').append(field.length()).append(field);
        var type = new FullQualifiedName("Grouping", prefix.toString());
        if (!structures.containsKey(type)) {
          members.add(new CsdlProperty().setName(field).setType(type));
          structures.put(type, new CsdlComplexType().setName(type.getName()).setProperties(new ArrayList<>()));
        }
        members = structures.get(type).getProperties();
      }
      members.add(new CsdlProperty().setName(parts[parts.length - 1]).setType(kind.getFullQualifiedName()));
    }

    private void populate(Tuple row, List<Property> output, String prefix, List<CsdlProperty> members) {
      for (var field : members) {
        var name = field.getName();
        var nested = structures.get(field.getTypeAsFQNObject());
        if (nested == null) {
          output.add(new Property(field.getType(), name, ValueType.PRIMITIVE, row.get(prefix + name)));
        } else {
          var value = new ComplexValue();
          populate(row, value.getValue(), prefix + name + "/", nested.getProperties());
          output.add(new Property(field.getType(), name, ValueType.COMPLEX, value));
        }
      }
    }
  }

  private void addProjection(String alias, Expression<?> value, EdmPrimitiveTypeKind kind)
      throws ODataApplicationException {
    if (alias == null || projections.putIfAbsent(alias, value) != null) {
      throw new ODataApplicationException("Invalid aggregate alias", 400, Locale.ROOT);
    }
    value.alias(alias);
    projectedTypes.put(alias, kind);
  }

  private <T extends Comparable<? super T>> void addAggregate(AggregateExpression measure, Map<String, From<?, ?>> joins,
      Map<String, JPAPath> paths) throws ODataException {
    var alias = measure.getAlias();
    if (measure.getStandardMethod() == null) {
      var parts = measure.getPath();
      var name = pathName(parts.subList(0, parts.size() - 1));
      Expression<?> counted = name.isEmpty() ? target
          : ExpressionUtility.convertToCriteriaPath(joins, joinParent(name), paths.get(name));
      addProjection(alias, cb.count(counted), EdmPrimitiveTypeKind.Int64);
      return;
    }
    var member = (Member) measure.getExpression();
    var name = pathName(member.getResourcePath().getUriResourceParts());
    var path = paths.get(name);
    var kind = path.getLeaf().getEdmType();
    var operand = ExpressionUtility.<Number>convertToCriteriaPath(joins, joinParent(name), path);
    switch (measure.getStandardMethod()) {
      case COUNT_DISTINCT -> addProjection(alias, cb.countDistinct(operand), EdmPrimitiveTypeKind.Int64);
      case SUM -> addProjection(alias, cb.sum(operand), switch (kind) {
        case Byte, SByte, Int16, Int32 -> EdmPrimitiveTypeKind.Int64;
        default -> kind;
      });
      case AVERAGE -> addProjection(alias, cb.avg(operand), EdmPrimitiveTypeKind.Double);
      case MIN -> addProjection(alias, cb.least(ExpressionUtility.<T>convertToCriteriaPath(joins, target, path)), kind);
      case MAX -> addProjection(alias, cb.greatest(ExpressionUtility.<T>convertToCriteriaPath(joins, target, path)), kind);
    }
  }

  private void orderGroups() throws ODataApplicationException {
    var remaining = new LinkedHashMap<>(keys);
    var orders = new ArrayList<Order>();
    if (uriResource.getOrderByOption() != null) {
      for (var item : uriResource.getOrderByOption().getOrders()) {
        if (!(item.getExpression() instanceof Member member)) {
          throw new ODataJPANotImplementedException("aggregate order");
        }
        var name = pathName(member.getResourcePath().getUriResourceParts());
        var value = projections.get(name);
        if (value == null) {
          throw new ODataApplicationException("Unknown group column", 400, Locale.ROOT);
        }
        orders.add(item.isDescending() ? cb.desc(value) : cb.asc(value));
        remaining.remove(name);
      }
    }
    remaining.values().forEach(key -> orders.add(cb.asc(key)));
    cq.orderBy(orders);
  }
}
