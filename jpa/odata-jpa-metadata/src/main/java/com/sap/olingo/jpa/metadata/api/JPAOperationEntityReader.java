package com.sap.olingo.jpa.metadata.api;

import org.apache.olingo.commons.api.data.Entity;
import org.apache.olingo.server.api.ODataApplicationException;

/** Decodes an entity-valued operation parameter without persisting it. */
@FunctionalInterface
public interface JPAOperationEntityReader {
  <T> T readRecord(Class<T> type, Entity value) throws ODataApplicationException;
}
