package com.sap.olingo.jpa.metadata.core.edm.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * The application permissions required to change the field of a stored record. Every listed permission is required.
 * An empty list allows the field only while the record is created. An API request cannot set a field without this
 * annotation.
 */
// [impl -> dsn~enforce-odata-record-and-property-access~1]
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.FIELD)
public @interface RecordFieldEditPermissions {
    String[] value();
}
