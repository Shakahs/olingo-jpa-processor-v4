package com.sap.olingo.jpa.metadata.core.edm.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * The application permissions required to create and to delete a record of the entity. Every listed permission is
 * required. An API request cannot make a change that lists none.
 */
// [impl -> dsn~enforce-odata-record-and-property-access~1]
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface EntityWritePermissions {
    String[] insert() default {};

    String[] delete() default {};
}
