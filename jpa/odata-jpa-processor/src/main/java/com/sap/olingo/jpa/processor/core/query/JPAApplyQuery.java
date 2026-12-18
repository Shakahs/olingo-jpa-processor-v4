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
import org.apache.olingo.commons.api.edm.EdmPrimitiveType;
import org.apache.olingo.commons.api.edm.EdmEnumType;
import org.apache.olingo.commons.api.edm.EdmProperty;
import org.apache.olingo.commons.api.edm.EdmTypeDefinition;
import org.apache.olingo.commons.api.edm.FullQualifiedName;
import org.apache.olingo.commons.api.edm.provider.CsdlAbstractEdmProvider;
import org.apache.olingo.commons.api.edm.provider.CsdlComplexType;
import org.apache.olingo.commons.api.edm.provider.CsdlEntityType;
import org.apache.olingo.commons.api.edm.provider.CsdlEdmProvider;
import org.apache.olingo.commons.api.edm.provider.CsdlEnumType;
import org.apache.olingo.commons.api.edm.provider.CsdlProperty;
import org.apache.olingo.commons.api.edm.provider.CsdlTerm;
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
  private final Map<String, ProjectionType> projectedTypes = new LinkedHashMap<>();
  private final Map<String, EdmProperty> sourceProperties = new LinkedHashMap<>();

  private record ProjectionType(EdmPrimitiveTypeKind kind, Integer precision, Integer scale,
      FullQualifiedName enumeration) {
    ProjectionType(EdmPrimitiveTypeKind kind) { this(kind, null, null, null); }
    ProjectionType(EdmPrimitiveTypeKind kind, Integer precision, Integer scale) { this(kind, precision, scale, null); }
    FullQualifiedName typeName() { return enumeration == null ? kind.getFullQualifiedName() : enumeration; }
  }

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
      var key = selectExpression(joins, name, paths.get(name));
      keys.put(name, key);
      addProjection(name, key, sourceType(name, paths.get(name)));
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
    var projection = new ResultProjection((CsdlEdmProvider) getRequestParameter().get(CsdlEdmProvider.class.getName()));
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
    sourceProperties.put(name, ((UriResourceProperty) parts.getLast()).getProperty());
  }

  private ProjectionType sourceType(String name, JPAPath path) throws ODataException {
    var property = sourceProperties.get(name);
    var type = property.getType() instanceof EdmTypeDefinition definition
        ? definition.getUnderlyingType() : property.getType();
    if (type instanceof EdmEnumType enumeration)
      return new ProjectionType(path.getLeaf().getEdmType(), null, null, enumeration.getFullQualifiedName());
    var kind = type instanceof EdmPrimitiveType primitive
        ? EdmPrimitiveTypeKind.valueOfFQN(primitive.getFullQualifiedName()) : path.getLeaf().getEdmType();
    return new ProjectionType(kind, property.getPrecision(), property.getScale());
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
    private final java.util.Set<FullQualifiedName> enumerations = new java.util.HashSet<>();
    private final CsdlEdmProvider contract;

    ResultProjection(CsdlEdmProvider contract) { this.contract = contract; }

    @Override
    public CsdlEnumType getEnumType(FullQualifiedName name) throws ODataException {
      return contract == null ? null : contract.getEnumType(name);
    }

    @Override
    public CsdlTerm getTerm(FullQualifiedName name) throws ODataException {
      return contract == null ? null : contract.getTerm(name);
    }

    @Override
    public CsdlComplexType getComplexType(FullQualifiedName name) {
      return structures.get(name);
    }

    void addColumn(String path, ProjectionType projection) {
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
      if (projection.enumeration() != null) enumerations.add(projection.enumeration());
      members.add(new CsdlProperty().setName(parts[parts.length - 1])
          .setType(projection.typeName()).setPrecision(projection.precision()).setScale(projection.scale()));
    }

    private void populate(Tuple row, List<Property> output, String prefix, List<CsdlProperty> members) {
      for (var field : members) {
        var name = field.getName();
        var nested = structures.get(field.getTypeAsFQNObject());
        if (nested == null) {
          var value = row.get(prefix + name);
          if (value instanceof java.time.LocalDateTime dateTime) {
            if (EdmPrimitiveTypeKind.Date.getFullQualifiedName().equals(field.getTypeAsFQNObject()))
              value = dateTime.toLocalDate();
            else if (EdmPrimitiveTypeKind.String.getFullQualifiedName().equals(field.getTypeAsFQNObject()))
              value = dateTime.toString();
          }
          output.add(new Property(field.getType(), name, enumerations.contains(field.getTypeAsFQNObject())
              ? ValueType.ENUM : ValueType.PRIMITIVE, value));
        } else {
          var value = new ComplexValue();
          populate(row, value.getValue(), prefix + name + "/", nested.getProperties());
          output.add(new Property(field.getType(), name, ValueType.COMPLEX, value));
        }
      }
    }
  }

  private void addProjection(String alias, Expression<?> value, ProjectionType type)
      throws ODataApplicationException {
    if (alias == null || projections.putIfAbsent(alias, value) != null) {
      throw new ODataApplicationException("Invalid aggregate alias", 400, Locale.ROOT);
    }
    value.alias(alias);
    projectedTypes.put(alias, type);
  }

  private Expression<?> selectExpression(Map<String, From<?, ?>> joins, String name, JPAPath path)
      throws ODataException {
    var parent = joinParent(name);
    if (path.isTransient()) {
      return calculatedProperty(path, parent).orElseThrow(() ->
          new ODataJPANotImplementedException("Calculated aggregate property " + name));
    }
    return ExpressionUtility.convertToCriteriaPath(joins, parent, path);
  }

  private <T extends Comparable<? super T>> void addAggregate(AggregateExpression measure, Map<String, From<?, ?>> joins,
      Map<String, JPAPath> paths) throws ODataException {
    var alias = measure.getAlias();
    if (measure.getStandardMethod() == null) {
      var parts = measure.getPath();
      var name = pathName(parts.subList(0, parts.size() - 1));
      Expression<?> counted = name.isEmpty() ? target : selectExpression(joins, name, paths.get(name));
      addProjection(alias, cb.count(counted), new ProjectionType(EdmPrimitiveTypeKind.Int64));
      return;
    }
    var member = (Member) measure.getExpression();
    var name = pathName(member.getResourcePath().getUriResourceParts());
    var path = paths.get(name);
    var source = sourceType(name, path);
    var kind = source.kind();
    var operand = selectExpression(joins, name, path);
    switch (measure.getStandardMethod()) {
      case COUNT_DISTINCT -> addProjection(alias, cb.countDistinct(operand), new ProjectionType(EdmPrimitiveTypeKind.Int64));
      case SUM -> addProjection(alias, cb.sum(numericExpression(joins, name, path, operand)), switch (kind) {
        case Byte, SByte, Int16, Int32 -> new ProjectionType(EdmPrimitiveTypeKind.Int64);
        default -> new ProjectionType(kind, null, source.scale());
      });
      case AVERAGE -> addProjection(alias, cb.avg(numericExpression(joins, name, path, operand)), new ProjectionType(EdmPrimitiveTypeKind.Double));
      case MIN -> addProjection(alias, extreme(joins, name, path, operand, false), source);
      case MAX -> addProjection(alias, extreme(joins, name, path, operand, true), source);
    }
  }

  private Expression<? extends Number> numericExpression(Map<String, From<?, ?>> joins, String name,
      JPAPath path, Expression<?> operand) throws ODataException {
    if (!path.isTransient()) return ExpressionUtility.<Number>convertToCriteriaPath(joins, joinParent(name), path);
    return switch (path.getLeaf().getEdmType()) {
      case Decimal -> operand.as(java.math.BigDecimal.class);
      case Double -> operand.as(Double.class);
      case Single -> operand.as(Float.class);
      case Byte, SByte, Int16, Int32 -> operand.as(Integer.class);
      case Int64 -> operand.as(Long.class);
      default -> throw new ODataApplicationException("Numeric aggregate property required: " + name, 400, Locale.ROOT);
    };
  }

  private <T extends Comparable<? super T>> Expression<?> extreme(Map<String, From<?, ?>> joins, String name,
      JPAPath path, Expression<?> operand, boolean maximum) throws ODataException {
    if (!path.isTransient()) {
      var value = ExpressionUtility.<T>convertToCriteriaPath(joins, joinParent(name), path);
      return maximum ? cb.greatest(value) : cb.least(value);
    }
    return switch (path.getLeaf().getEdmType()) {
      case Decimal, Double, Single, Byte, SByte, Int16, Int32, Int64 -> maximum
          ? cb.max(numericExpression(joins, name, path, operand)) : cb.min(numericExpression(joins, name, path, operand));
      case String -> maximum ? cb.greatest(operand.as(String.class)) : cb.least(operand.as(String.class));
      case Date -> maximum ? cb.greatest(operand.as(java.time.LocalDate.class)) : cb.least(operand.as(java.time.LocalDate.class));
      case DateTimeOffset -> maximum ? cb.greatest(operand.as(java.time.Instant.class)) : cb.least(operand.as(java.time.Instant.class));
      default -> throw new ODataJPANotImplementedException("Calculated aggregate property " + name);
    };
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
