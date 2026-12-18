package com.sap.olingo.jpa.processor.core.api;

import com.sap.olingo.jpa.metadata.api.JPAEdmProvider;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Map;
import org.apache.olingo.client.core.edm.ClientCsdlEdmProvider;
import org.apache.olingo.commons.api.edm.FullQualifiedName;
import org.apache.olingo.commons.api.edm.provider.CsdlActionImport;
import org.apache.olingo.commons.api.edm.provider.CsdlEntityContainer;
import org.apache.olingo.commons.api.edm.provider.CsdlEntitySet;
import org.apache.olingo.commons.api.edm.provider.CsdlEntityType;
import org.apache.olingo.commons.api.edm.provider.CsdlFunctionImport;
import org.apache.olingo.commons.api.edm.provider.CsdlSchema;
import org.apache.olingo.commons.api.edm.provider.CsdlSingleton;
import org.apache.olingo.commons.api.ex.ODataException;

/**
 * The published contract with only the collections and navigations SAP serves to one user. SAP leaves an entity out of
 * the user's model when the user holds none of its permissions, so Olingo answers 404 for a URL that names it. The
 * metadata document still describes the whole contract.
 */
// [impl -> dsn~enforce-odata-record-and-property-access~1]
public final class JPAUserVisibleCsdlEdmProvider extends ClientCsdlEdmProvider {
  private final List<CsdlSchema> publishedSchemas;
  private final List<JPAEdmProvider> visible;

  public JPAUserVisibleCsdlEdmProvider(Map<String, CsdlSchema> lookupSchemas, List<CsdlSchema> publishedSchemas,
      List<JPAEdmProvider> visible) {
    super(lookupSchemas);
    this.publishedSchemas = List.copyOf(publishedSchemas);
    this.visible = List.copyOf(visible);
  }

  @Override
  public List<CsdlSchema> getSchemas() {
    return publishedSchemas;
  }

  @Override
  public CsdlEntityContainer getEntityContainer() throws ODataException {
    var published = super.getEntityContainer();
    if (published == null) return null;
    var name = super.getEntityContainerInfo(null).getContainerName();
    var sets = new ArrayList<CsdlEntitySet>();
    var singletons = new ArrayList<CsdlSingleton>();
    var actions = new ArrayList<CsdlActionImport>();
    var functions = new ArrayList<CsdlFunctionImport>();
    for (var set : published.getEntitySets())
      if (getEntitySet(name, set.getName()) != null) sets.add(set);
    for (var singleton : published.getSingletons())
      if (getSingleton(name, singleton.getName()) != null) singletons.add(singleton);
    for (var action : published.getActionImports())
      if (getActionImport(name, action.getName()) != null) actions.add(action);
    for (var function : published.getFunctionImports())
      if (getFunctionImport(name, function.getName()) != null) functions.add(function);
    return new CsdlEntityContainer().setName(published.getName()).setAnnotations(published.getAnnotations())
        .setEntitySets(sets).setSingletons(singletons).setActionImports(actions).setFunctionImports(functions);
  }

  @Override
  public CsdlSingleton getSingleton(FullQualifiedName container, String name) throws ODataException {
    for (var unit : visible) if (unit.getSingleton(container, name) != null) return super.getSingleton(container, name);
    return null;
  }

  @Override
  public CsdlEntitySet getEntitySet(FullQualifiedName container, String name) throws ODataException {
    for (var unit : visible) if (unit.getEntitySet(container, name) != null) return super.getEntitySet(container, name);
    return null;
  }

  @Override
  public CsdlFunctionImport getFunctionImport(FullQualifiedName container, String name) throws ODataException {
    for (var unit : visible) if (unit.getFunctionImport(container, name) != null) return super.getFunctionImport(container, name);
    return null;
  }

  @Override
  public CsdlActionImport getActionImport(FullQualifiedName container, String name) throws ODataException {
    for (var unit : visible) if (unit.getActionImport(container, name) != null) return super.getActionImport(container, name);
    return null;
  }

  @Override
  public CsdlEntityType getEntityType(FullQualifiedName name) throws ODataException {
    var published = super.getEntityType(name);
    var mapped = visible.stream().map(unit -> unit.getServiceDocument().getEntity(name))
        .filter(Objects::nonNull).findFirst().orElse(null);
    if (published == null || mapped == null) return published;
    var readable = new HashSet<String>();
    for (var association : mapped.getAssociationPathList()) readable.add(association.getAlias());
    var navigations = published.getNavigationProperties().stream()
        .filter(navigation -> readable.contains(navigation.getName())).toList();
    var type = new CsdlEntityType().setName(published.getName()).setKey(published.getKey())
        .setHasStream(published.hasStream()).setOpenType(published.isOpenType()).setAbstract(published.isAbstract())
        .setProperties(published.getProperties()).setNavigationProperties(navigations)
        .setAnnotations(published.getAnnotations());
    return published.getBaseType() == null ? type : type.setBaseType(published.getBaseTypeFQN());
  }
}
