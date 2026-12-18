package com.sap.olingo.jpa.metadata.core.edm.annotation;

/**
 * The Bean Validation group of the rules a record must meet when a request through the OData API creates or edits it.
 * These rules do not apply to other persistence clients.
 */
// [impl -> dsn~change-records-through-sap~1]
public interface ODataRecordWriteValidationGroup {}
