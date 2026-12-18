package com.sap.olingo.jpa.processor.core.api;

import java.util.List;
import java.util.Optional;

import javax.annotation.Nonnull;
import jakarta.persistence.criteria.AbstractQuery;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.Subquery;

/**
 * Container that provides claims
 *
 * @author Oliver Grande
 * Created: 30.06.2019
 *
 */
public interface JPAODataClaimProvider {
  /**
   * @param attributeName
   * @return Provides a list claim values for a given attribute.
   */
  @Nonnull
  List<JPAClaimsPair<?>> get(final String attributeName); // NOSONAR

  /** Resolve database-backed grant keys inside the same statement as the protected records. */
  default Optional<Subquery<?>> getClaimQuery(String name, CriteriaBuilder builder, AbstractQuery<?> query) {
    return Optional.empty();
  }

  /** An explicitly resolved empty grant list matches no records. A missing claim still fails authorization. */
  default boolean hasResolvedClaim(final String attributeName) {
    return false;
  }

  /**
   *
   * @return An optional that may contain the user id for the current request
   */
  default Optional<String> user() {
    return Optional.empty();
  }
}
