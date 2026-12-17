package com.sap.olingo.jpa.processor.core.api;

import jakarta.persistence.EntityManager;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.From;
import jakarta.persistence.criteria.Predicate;
import org.apache.olingo.commons.api.data.EntityCollection;
import org.apache.olingo.server.api.OData;
import org.apache.olingo.server.api.ODataApplicationException;
import org.apache.olingo.server.api.ODataRequest;
import org.apache.olingo.server.api.ODataResponse;
import org.apache.olingo.server.api.uri.UriInfoResource;

/** A service can track changes on selected entity sets through the normal scoped join query. */
public interface JPAChangeTracking {
  Window beginRead(OData odata, EntityManager em, ODataRequest request, UriInfoResource uri)
      throws ODataApplicationException;

  interface Window {
    Predicate changes(CriteriaBuilder builder, From<?, ?> target);
    com.sap.olingo.jpa.processor.core.serializer.JPAEntityCollectionExtension completeRead(EntityCollection result, ODataResponse response) throws ODataApplicationException;
  }
}
