package com.sap.olingo.jpa.metadata.api;

import java.util.List;

import org.apache.olingo.commons.api.data.EntityCollection;
import org.apache.olingo.server.api.ODataApplicationException;

/** Converts an operation's authorized result records using the request's EDM and field permissions. */
@FunctionalInterface
public interface JPAOperationEntityWriter {
  EntityCollection writeRecords(Class<?> entityType, List<?> records) throws ODataApplicationException;
}
