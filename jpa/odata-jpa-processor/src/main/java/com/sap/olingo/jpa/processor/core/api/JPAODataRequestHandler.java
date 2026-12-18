package com.sap.olingo.jpa.processor.core.api;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;

import org.apache.olingo.commons.api.ex.ODataException;
import org.apache.olingo.server.api.OData;
import org.apache.olingo.server.api.ODataHttpHandler;
import org.apache.olingo.server.api.ServiceMetadata;

import com.sap.olingo.jpa.metadata.api.JPAEdmProvider;
import com.sap.olingo.jpa.processor.core.processor.JPAODataInternalRequestContext;

public class JPAODataRequestHandler {
  private static final String REQUEST_MAPPING_ATTRIBUTE = "requestMapping";
  private final JPAODataSessionContextAccess serviceContext;
  private final JPAODataInternalRequestContext requestContext;
  final OData odata;

  /**
   * Create a handler without special request context. Default implementations are used if present.
   * @param serviceContext
   */
  public JPAODataRequestHandler(final JPAODataSessionContextAccess serviceContext) {
    this(serviceContext, OData.newInstance());
  }

  /**
   *
   * @param serviceContext
   * @param requestContext
   */
  public JPAODataRequestHandler(final JPAODataSessionContextAccess serviceContext,
      final JPAODataRequestContext requestContext) {
    this(serviceContext, requestContext, OData.newInstance());
  }

  /**
   * Give the option to inject the odata helper e.g. for testing
   * @param serviceContext
   * @param odata
   */
  JPAODataRequestHandler(final JPAODataSessionContextAccess serviceContext, final OData odata) {
    this(serviceContext, JPAODataRequestContext.with().build(), odata);
  }

  JPAODataRequestHandler(final JPAODataSessionContextAccess serviceContext, final JPAODataRequestContext requestContext,
      final OData odata) {
    this(serviceContext, new JPAODataInternalRequestContext(requestContext, serviceContext, odata), odata);
  }

  public JPAODataRequestHandler(final JPAODataSessionContextAccess serviceContext,
      final JPAODataInternalRequestContext requestContext, final OData odata) {
    this.serviceContext = serviceContext;
    this.requestContext = requestContext;
    this.odata = odata;
  }

  public void process(final HttpServletRequest request, final HttpServletResponse response) throws ODataException {
    processInternal(request, response);
  }

  private void processInternal(final HttpServletRequest request, final HttpServletResponse response)
      throws ODataException {

    final JPAEdmProvider jpaEdm = requestContext.getEdmProvider();
    process(request, response, odata.createServiceMetadata(jpaEdm, jpaEdm.getReferences()), 0);
  }

  public void process(final HttpServletRequest request, final HttpServletResponse response,
      final ServiceMetadata metadata, final int serviceRootSegments) throws ODataException {
    final JPAEdmProvider jpaEdm = requestContext.getEdmProvider();
    jpaEdm.setRequestLocales(request.getLocales());
    final HttpServletRequest mappedRequest = prepareRequestMapping(request, requestContext.getMappingPath());
    final var handler = createHandler(metadata);
    handler.setSplit(serviceRootSegments);
    handler.process(mappedRequest, response);
  }

  public ODataHttpHandler createHandler(final ServiceMetadata metadata) throws ODataException {
    final ODataHttpHandler handler = odata.createHandler(metadata);
    if (requestContext.getDebugSupport() != null) handler.register(requestContext.getDebugSupport());
    handler.register(new JPAODataRequestProcessor(serviceContext, requestContext));
    handler.register(serviceContext.getBatchProcessorFactory().getBatchProcessor(serviceContext, requestContext));
    handler.register(requestContext.getEdmProvider().getServiceDocument());
    handler.register(serviceContext.getErrorProcessor());
    handler.register(new JPAODataServiceDocumentProcessor(serviceContext));
    return handler;
  }

  private HttpServletRequest prepareRequestMapping(final HttpServletRequest request, final String requestPath) {
    if (requestPath != null && !requestPath.isEmpty()) {
      final HttpServletRequestWrapper wrappedRequest = new HttpServletRequestWrapper(request);
      wrappedRequest.setAttribute(REQUEST_MAPPING_ATTRIBUTE, requestPath);
      return wrappedRequest;
    } else {
      return request;
    }
  }
}
