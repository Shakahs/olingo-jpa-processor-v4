package com.sap.olingo.jpa.processor.core.properties;

public interface JPAProcessorSimpleAttribute extends JPAProcessorAttribute {
  void setOrderExpression(jakarta.persistence.criteria.Expression<?> expression);

}
