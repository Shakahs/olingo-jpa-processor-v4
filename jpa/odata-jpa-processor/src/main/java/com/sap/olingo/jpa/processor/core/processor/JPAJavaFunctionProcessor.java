package com.sap.olingo.jpa.processor.core.processor;

import static com.sap.olingo.jpa.processor.core.exception.ODataJPAProcessorException.MessageKeys.ENUMERATION_UNKNOWN;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Parameter;
import java.util.ArrayList;
import java.util.List;

import org.apache.olingo.commons.api.data.ComplexValue;
import org.apache.olingo.commons.api.edm.EdmFunction;
import org.apache.olingo.commons.api.edm.EdmParameter;
import org.apache.olingo.commons.api.edm.EdmPrimitiveType;
import org.apache.olingo.commons.api.edm.EdmPrimitiveTypeException;
import org.apache.olingo.commons.api.edm.constants.EdmTypeKind;
import org.apache.olingo.commons.api.format.ContentType;
import org.apache.olingo.commons.api.http.HttpStatusCode;
import org.apache.olingo.server.api.ODataApplicationException;
import org.apache.olingo.server.api.ServiceMetadata;
import org.apache.olingo.server.api.deserializer.DeserializerException;
import org.apache.olingo.server.api.uri.UriInfoResource;
import org.apache.olingo.server.api.uri.UriParameter;
import org.apache.olingo.server.api.uri.UriResourceFunction;
import org.apache.olingo.server.core.deserializer.json.ODataJsonDeserializer;

import com.sap.olingo.jpa.metadata.core.edm.mapper.api.JPAEnumerationAttribute;
import com.sap.olingo.jpa.metadata.core.edm.mapper.api.JPAJavaFunction;
import com.sap.olingo.jpa.metadata.core.edm.mapper.api.JPAJavaOperation;
import com.sap.olingo.jpa.metadata.core.edm.mapper.api.JPAParameter;
import com.sap.olingo.jpa.metadata.core.edm.mapper.api.JPAServiceDocument;
import com.sap.olingo.jpa.metadata.core.edm.mapper.exception.ODataJPAModelException;
import com.sap.olingo.jpa.processor.core.exception.ODataJPADBAdaptorException;
import com.sap.olingo.jpa.processor.core.exception.ODataJPAProcessorException;

public class JPAJavaFunctionProcessor {

  private final UriResourceFunction uriResourceFunction;
  private final JPAJavaFunction jpaFunction;
  private final Object[] parameters;
  private final JPAServiceDocument sd;
  private final UriInfoResource uriInfo;
  private final ServiceMetadata serviceMetadata;

  public JPAJavaFunctionProcessor(final JPAServiceDocument sd, final UriResourceFunction uriResourceFunction,
      final JPAJavaFunction jpaFunction, final Object... parameter) {
    this(null, null, sd, uriResourceFunction, jpaFunction, parameter);
  }

  public JPAJavaFunctionProcessor(final UriInfoResource uriInfo, final ServiceMetadata serviceMetadata,
      final JPAServiceDocument sd, final UriResourceFunction uriResourceFunction,
      final JPAJavaFunction jpaFunction, final Object... parameter) {
    this.uriResourceFunction = uriResourceFunction;
    this.jpaFunction = jpaFunction;
    this.parameters = parameter;
    this.sd = sd;
    this.uriInfo = uriInfo;
    this.serviceMetadata = serviceMetadata;
  }

  public Object process() throws ODataApplicationException {
    try {
      final Object instance = createInstance(parameters, jpaFunction);
      final List<Object> parameter = fillParameter(uriResourceFunction, jpaFunction);

      return jpaFunction.getMethod().invoke(instance, parameter.toArray());
    } catch (InstantiationException | IllegalAccessException | IllegalArgumentException | ODataJPAModelException e) {
      throw new ODataJPAProcessorException(e, HttpStatusCode.INTERNAL_SERVER_ERROR);
    } catch (final InvocationTargetException e) {
      if (e.getCause() instanceof final ODataApplicationException cause) {
        throw cause;
      } else {
        throw new ODataJPAProcessorException(e, HttpStatusCode.INTERNAL_SERVER_ERROR);
      }
    }
  }

  private Object createInstance(final Object[] parameters, final JPAJavaOperation jpaOperation)
      throws InstantiationException, IllegalAccessException, InvocationTargetException {

    final Constructor<?> c = jpaOperation.getConstructor();
    final Object[] paramValues = new Object[c.getParameters().length];
    int i = 0;
    for (final Parameter p : c.getParameters()) {
      for (final Object o : parameters) {
        if (p.getType().isAssignableFrom(o.getClass())) {
          paramValues[i] = o;
          break;
        }
      }
      i++;
    }
    return c.newInstance(paramValues);
  }

  private List<Object> fillParameter(final UriResourceFunction uriResourceFunction, final JPAJavaOperation jpaOperation)
      throws ODataJPAModelException, ODataApplicationException {

    final Parameter[] methodParameter = jpaOperation.getMethod().getParameters();
    final List<Object> parameter = new ArrayList<>();

    for (final Parameter declaredParameter : methodParameter) {
      for (final UriParameter providedParameter : uriResourceFunction.getParameters()) {
        final JPAParameter jpaParameter = jpaOperation.getParameter(declaredParameter);
        if (jpaParameter.getName().equals(providedParameter.getName())) {
          final String value = providedParameter.getAlias() != null && uriInfo != null
              ? uriInfo.getValueForAlias(providedParameter.getAlias()) : providedParameter.getText();
          if (value != null)
            parameter.add(getValue(uriResourceFunction.getFunction(), jpaParameter, value));
          else
            parameter.add(null);
          break;
        }
      }
    }
    return parameter;
  }

  private Object getValue(final EdmFunction edmFunction, final JPAParameter parameter, final String uriValue)
      throws ODataApplicationException {
    final EdmParameter edmParam = edmFunction.getParameter(parameter.getName());
    try {
      if (edmParam.getType().getKind() == EdmTypeKind.COMPLEX && parameter.getType() == ComplexValue.class)
        return new ODataJsonDeserializer(ContentType.JSON, serviceMetadata).parameter(uriValue, edmParam).getValue();
      switch (edmParam.getType().getKind()) {
        case DEFINITION, PRIMITIVE:
          final var primitive = (EdmPrimitiveType) edmParam.getType();
          return primitive.valueOfString(primitive.fromUriLiteral(uriValue), false, edmParam.getMaxLength(),
              edmParam.getPrecision(), edmParam.getScale(), true, parameter.getType());
        case ENUM:
          final JPAEnumerationAttribute enumeration = sd.getEnumType(parameter.getTypeFQN()
              .getFullQualifiedNameAsString());
          if (enumeration == null)
            throw new ODataJPAProcessorException(ENUMERATION_UNKNOWN, HttpStatusCode.BAD_REQUEST, parameter.getName());
          return enumeration.enumOf(uriValue.replace("'", ""));
        default:
          throw new ODataJPADBAdaptorException(ODataJPADBAdaptorException.MessageKeys.PARAMETER_CONVERSION_ERROR,
              HttpStatusCode.NOT_IMPLEMENTED, uriValue, parameter.getName());
      }

    } catch (DeserializerException e) {
      throw new ODataJPADBAdaptorException(ODataJPADBAdaptorException.MessageKeys.PARAMETER_CONVERSION_ERROR,
          HttpStatusCode.BAD_REQUEST, e, uriValue, parameter.getName());
    } catch (EdmPrimitiveTypeException | ODataJPAModelException e) {
      // Unable to convert value %1$s of parameter %2$s
      throw new ODataJPADBAdaptorException(ODataJPADBAdaptorException.MessageKeys.PARAMETER_CONVERSION_ERROR,
          HttpStatusCode.NOT_IMPLEMENTED, e, uriValue, parameter.getName());
    }
  }
}
