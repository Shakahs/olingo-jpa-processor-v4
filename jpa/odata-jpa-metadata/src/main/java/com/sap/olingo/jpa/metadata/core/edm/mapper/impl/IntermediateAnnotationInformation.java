package com.sap.olingo.jpa.metadata.core.edm.mapper.impl;

import java.util.List;

import org.apache.olingo.commons.api.edm.provider.CsdlSchema;
import org.apache.olingo.commons.api.edmx.EdmxReference;

import com.sap.olingo.jpa.metadata.api.JPAEdmMetadataPostProcessor;
import com.sap.olingo.jpa.metadata.core.edm.extension.vocabularies.AnnotationProvider;
import com.sap.olingo.jpa.metadata.core.edm.extension.vocabularies.JPAReferences;
import com.sap.olingo.jpa.metadata.core.edm.mapper.extension.IntermediateReferenceList;

final class IntermediateAnnotationInformation {
  private final List<AnnotationProvider> annotationProvider;
  private final IntermediateReferences references;
  private final JPAEdmMetadataPostProcessor postProcessor;

  IntermediateAnnotationInformation(final List<AnnotationProvider> annotationProvider,
      final IntermediateReferences references) {
    this(annotationProvider, references, null);
  }

  IntermediateAnnotationInformation(final List<AnnotationProvider> annotationProvider,
      final IntermediateReferences references, final JPAEdmMetadataPostProcessor postProcessor) {
    super();
    this.annotationProvider = annotationProvider;
    this.references = references;
    this.postProcessor = postProcessor;
  }

  IntermediateAnnotationInformation(final List<AnnotationProvider> annotationProvider) {
    this(annotationProvider, new IntermediateReferences());
  }

  JPAEdmMetadataPostProcessor getPostProcessor() {
    return postProcessor;
  }

  List<AnnotationProvider> getAnnotationProvider() {
    return annotationProvider;
  }

  JPAReferences getReferences() {
    return references;
  }

  IntermediateReferenceList asReferenceList() {
    return references;
  }

  /**
   * Returns the schemas of the provided references
   */
  List<CsdlSchema> getSchemas() {
    return references.getSchemas();
  }

  List<EdmxReference> getEdmReferences() {
    return references.getEdmReferences();
  }

  @Override
  public String toString() {
    return "IntermediateAnnotationInformation [references=" + references + ", annotationProvider=" + annotationProvider
        + "]";
  }
}
