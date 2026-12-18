package com.sap.olingo.jpa.processor.core.filter;

import java.util.List;

import org.apache.olingo.commons.api.edm.EdmEnumType;
import org.apache.olingo.commons.api.http.HttpStatusCode;
import org.apache.olingo.server.api.ODataApplicationException;

import com.sap.olingo.jpa.metadata.core.edm.mapper.api.JPAEnumerationAttribute;
import com.sap.olingo.jpa.metadata.core.edm.mapper.exception.ODataJPAModelException;
import com.sap.olingo.jpa.processor.core.exception.ODataJPAFilterException;

public final class JPAEnumerationOperator implements JPAEnumerationBasedOperator {

  /** Resolves a model enum member stored as a textual value by the persistence model. */
  @FunctionalInterface
  public interface TextValueResolver {
    String resolve(EdmEnumType type, String member);
  }

  private final JPAEnumerationAttribute jpaAttribute;
  private final List<String> value;
  private final String textValue;

  JPAEnumerationOperator(JPAEnumerationAttribute jpaEnumerationAttribute, List<String> enumValues) {
    super();
    this.jpaAttribute = jpaEnumerationAttribute;
    this.value = enumValues;
    this.textValue = null;
  }

  JPAEnumerationOperator(String textValue, List<String> enumValues) {
    this.jpaAttribute = null;
    this.value = enumValues;
    this.textValue = textValue;
  }

  /**
   * Returns either an instance of an enumeration or an array of enumerations. This is sufficient for <i>eq</i>,
   * <i>ne</i> and <i>has</i> operations, but will not work with any operation that requires a <code>comparable</code>
   * like <i>gt</i>. As of now such operations are already blocked by Olingo in ExpressionParser.checkType().<br>
   * In case in the future these operations shall be supported this method has to return an array of
   * <code>comparable</code>, which goes with an incompatible change of annotation EdmEnumeration, as converters are
   * required using such an array.
   */
  @Override
  public Object get() throws ODataApplicationException {
    if (jpaAttribute == null) return textValue;
    try {
      return jpaAttribute.convert(value);
    } catch (ODataJPAModelException e) {
      throw new ODataJPAFilterException(e, HttpStatusCode.INTERNAL_SERVER_ERROR);
    }
  }

  @Override
  public boolean isNull() {
    return value == null;
  }

  /*
   * (non-Javadoc)
   * 
   * @see com.sap.olingo.jpa.processor.core.filter.JPAEnumerationBasedOperator#getValue()
   */
  @Override
  public Number getValue() throws ODataJPAFilterException {
    if (jpaAttribute == null)
      throw new ODataJPAFilterException(ODataJPAFilterException.MessageKeys.NOT_SUPPORTED_FILTER,
          HttpStatusCode.NOT_IMPLEMENTED, "Numeric operation on a textual enum");
    try {
      return jpaAttribute.valueOf(value);
    } catch (ODataJPAModelException e) {
      throw new ODataJPAFilterException(e, HttpStatusCode.INTERNAL_SERVER_ERROR);
    }
  }

  @Override
  public String getName() {
    return "";
  }
}
