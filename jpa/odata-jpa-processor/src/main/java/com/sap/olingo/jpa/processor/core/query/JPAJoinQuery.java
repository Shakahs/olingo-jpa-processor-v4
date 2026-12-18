package com.sap.olingo.jpa.processor.core.query;

import static com.sap.olingo.jpa.processor.core.converter.JPAExpandResult.ROOT_RESULT_KEY;

import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;

import javax.annotation.Nonnull;

import jakarta.persistence.Tuple;
import jakarta.persistence.TypedQuery;

import org.apache.olingo.commons.api.ex.ODataException;
import org.apache.olingo.server.api.OData;
import org.apache.olingo.server.api.ODataApplicationException;

import com.sap.olingo.jpa.metadata.core.edm.mapper.api.JPACollectionAttribute;
import com.sap.olingo.jpa.metadata.core.edm.mapper.api.JPAPath;
import com.sap.olingo.jpa.processor.core.api.JPAODataRequestContextAccess;
import com.sap.olingo.jpa.processor.core.exception.ODataJPAQueryException;
import com.sap.olingo.jpa.processor.core.properties.JPAProcessorCountAttribute;

public class JPAJoinQuery extends JPAAbstractRootJoinQuery implements JPAQuery {

  public JPAJoinQuery(final OData odata, final JPAODataRequestContextAccess requestContext)
      throws ODataException {
    super(odata, requestContext);
  }

  private JPAJoinQuery(final OData odata, final JPAODataRequestContextAccess requestContext,
      final jakarta.persistence.criteria.CriteriaQuery<Tuple> statement) throws ODataException {
    super(odata, requestContext, statement);
  }

  /** Apply the collection filter, query restrictions and claims to a caller's tuple projection. */
  public static jakarta.persistence.criteria.Predicate collectionPredicate(final OData odata,
      final JPAODataRequestContextAccess context, final jakarta.persistence.criteria.CriteriaQuery<Tuple> statement,
      final jakarta.persistence.criteria.Root<?> row) throws ODataException {
    final var query = new JPAJoinQuery(odata, context, statement);
    query.root = row;
    try {
      query.createFromClause(List.of(), List.of(), statement, query.lastInfo);
    } catch (final JPANoSelectionException e) {
      throw new ODataJPAQueryException(e, org.apache.olingo.commons.api.http.HttpStatusCode.BAD_REQUEST);
    }
    final var restriction = query.createWhere();
    return restriction == null ? query.cb.conjunction() : query.cb.isTrue(restriction);
  }

  @Override
  public JPAConvertibleResult execute() throws ODataApplicationException {
    return execute(null);
  }

  public JPAConvertibleResult execute(com.sap.olingo.jpa.processor.core.api.JPAChangeTracking.Window window)
      throws ODataApplicationException {
    // Pre-process URI parameter, so they can be used at different places
    final var selectionPath = buildSelectionPathList(this.uriResource);
    try (var measurement = debugger.newMeasurement(this, "execute")) {
      final var orderByAttributes = getOrderByAttributes(uriResource.getOrderByOption());

      final var joinTables = createFromClause(orderByAttributes, selectionPath.joinedPersistent(), cq,
          lastInfo);

      final var selections = createSelectClause(joinTables, selectionPath.joinedPersistent(), target, groups);
      final var calculated = new java.util.HashSet<>(selectionPath.getTransientSelections());
      for (final var attribute : orderByAttributes) {
        if (attribute instanceof com.sap.olingo.jpa.processor.core.properties.JPAProcessorSimpleAttribute simple
            && !simple.requiresJoin() && simple.getJPAPath().isTransient()) {
          final var expression = calculatedProperty(simple.getJPAPath(), target);
          if (expression.isPresent()) {
            simple.setOrderExpression(expression.get());
            calculated.add(simple.getJPAPath());
          }
        }
      }
      for (final var path : calculated) {
        calculatedProperty(path, target).ifPresent(expression -> selections.add(expression.alias(path.getAlias())));
      }
      final boolean groupByOrder = orderByAttributes.stream().anyMatch(JPAProcessorCountAttribute.class::isInstance);
      final boolean distinct = determineDistinct() && !groupByOrder;
      final var ordering = createOrderByBuilder().createOrderByList(joinTables, orderByAttributes, lastInfo.getUriInfo());
      if (distinct) {
        for (final var order : ordering) {
          final var expression = order.getExpression();
          if (!selections.contains(expression))
            selections.add(expression);
        }
      }
      cq.multiselect(selections).distinct(distinct);

      final var whereClause = createWhere();
      if (window != null) {
        var changes = window.changes(cb, target);
        cq.where(whereClause == null ? changes : cb.and(whereClause, changes));
      } else if (whereClause != null) {
        cq.where(whereClause);
      }

      cq.orderBy(ordering);

      if (groupByOrder) {
        cq.groupBy(createGroupBy(joinTables, root, selectionPath.joinedPersistent(), orderByAttributes));
      }

      final TypedQuery<Tuple> typedQuery = em.createQuery(cq);
      addTopSkip(typedQuery);

      final var result = new HashMap<String, List<Tuple>>(1);
      List<Tuple> intermediateResult;
      try (var resultMeasurement = debugger.newMeasurement(this, "getResultList")) {
        intermediateResult = typedQuery.getResultList();
      }
      result.put(ROOT_RESULT_KEY, intermediateResult);
      return returnResult(selectionPath.joinedRequested(), result);
    } catch (final JPANoSelectionException e) {
      return returnEmptyResult(selectionPath.joinedRequested());
    }
  }

  private JPAOrderByBuilder createOrderByBuilder() throws ODataJPAQueryException {
    if (entitySet.isPresent()) {
      return new JPAOrderByBuilder(entitySet.get(), jpaEntity, target, cb, groups);
    }
    return new JPAOrderByBuilder(jpaEntity, target, cb, groups);
  }

  public List<JPANavigationPropertyInfo> getNavigationInfo() {
    return navigationInfo;
  }

  /**
   * Desired if SELECT DISTINCT shall be generated. This is required e.g. if multiple values for the same claims are
   * present. As a DISTINCT is usually slower the decision algorithm my need to be enhanced in the future
   * @return
   */
  private boolean determineDistinct() {
    return claimsProvider.isPresent();
  }

  private JPAConvertibleResult returnEmptyResult(final Collection<JPAPath> selectionPath) {
    if (lastInfo.getAssociationPath() != null
        && (lastInfo.getAssociationPath().getLeaf() instanceof JPACollectionAttribute)) {
      return new JPACollectionQueryResult(jpaEntity, lastInfo.getAssociationPath(), selectionPath);
    }
    return new JPAExpandQueryResult(jpaEntity, selectionPath);
  }

  private JPAConvertibleResult returnResult(@Nonnull final Collection<JPAPath> selectionPath,
      final HashMap<String, List<Tuple>> result) throws ODataApplicationException {
    final var odataEntityType = determineODataTargetEntityType(requestContext);
    if (lastInfo.getAssociationPath() != null
        && (lastInfo.getAssociationPath().getLeaf() instanceof JPACollectionAttribute)) {
      return new JPACollectionQueryResult(result, null, odataEntityType, lastInfo.getAssociationPath(), selectionPath);
    }
    return new JPAExpandQueryResult(result, Collections.emptyMap(), odataEntityType, selectionPath, Optional.empty());
  }
}
