package com.sap.olingo.jpa.metadata.api;

import java.util.Locale;
import org.apache.olingo.commons.api.data.ComplexValue;
import org.apache.olingo.server.api.ODataApplicationException;
import org.apache.olingo.server.api.ServiceMetadata;

/** An operation refusal whose business payload is a declared OData instance annotation. */
public final class JPAOperationError extends ODataApplicationException {
  private static final long serialVersionUID = 1L;
  private final transient ServiceMetadata metadata;
  private final transient ComplexValue payload;
  private final String term;

  public JPAOperationError(String message, int status, String code, String term, ComplexValue payload,
      ServiceMetadata metadata) {
    super(message, status, Locale.ROOT, code);
    this.metadata = metadata;
    this.payload = payload;
    this.term = term;
  }

  public ServiceMetadata getMetadata() { return metadata; }
  public ComplexValue getPayload() { return payload; }
  public String getTerm() { return term; }
}
