package com.sap.olingo.jpa.processor.core.api;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.function.BiFunction;
import jakarta.persistence.criteria.AbstractQuery;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.Subquery;

/**
 * Container that contains the claims that must be fulfilled, so an entity my be modified or read.
 * @author Oliver Grande
 *
 */
public class JPAODataClaimsProvider implements JPAODataClaimProvider {

  private final Map<String, List<JPAClaimsPair<?>>> claims = new HashMap<>();
  private final Map<String, Supplier<List<JPAClaimsPair<?>>>> lookups = new HashMap<>();
  private final Map<String, BiFunction<CriteriaBuilder, AbstractQuery<?>, Subquery<?>>> queries = new HashMap<>();
  private final Optional<String> user;

  public JPAODataClaimsProvider() {
    this(null);
  }

  public JPAODataClaimsProvider(final String user) {
    super();
    this.user = Optional.ofNullable(user);
  }

  public void add(final String attributeName, final JPAClaimsPair<?> claimsPair) {

    claims.computeIfAbsent(attributeName, k -> new ArrayList<>());
    claims.get(attributeName).add(claimsPair);
  }

  /** Resolve database-backed claims once, only for requests that use the protected attribute. */
  public void addLookup(String name, Supplier<List<JPAClaimsPair<?>>> lookup) {
    lookups.put(name, lookup);
  }

  public void addQuery(String name, BiFunction<CriteriaBuilder, AbstractQuery<?>, Subquery<?>> query) {
    queries.put(name, query);
  }

  @Override
  public Optional<Subquery<?>> getClaimQuery(String name, CriteriaBuilder builder, AbstractQuery<?> query) {
    var createQuery = queries.get(name);
    return createQuery == null ? Optional.empty() : Optional.of(createQuery.apply(builder, query));
  }

  @Override
  public boolean hasResolvedClaim(String name) {
    return claims.containsKey(name);
  }

  @Override
  public List<JPAClaimsPair<?>> get(final String attributeName) { // NOSONAR
    if (lookups.containsKey(attributeName))
      return claims.computeIfAbsent(attributeName, key -> List.copyOf(lookups.get(key).get()));
    if (!claims.containsKey(attributeName))
      return Collections.emptyList();
    return claims.get(attributeName);
  }

  @Override
  public Optional<String> user() {
    return user;
  }

  @Override
  public String toString() {
    return "JPAODataClaimsProvider [claims=" + claims + ", user=" + user + "]";
  }

}
