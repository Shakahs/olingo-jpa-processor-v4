package com.sap.olingo.jpa.processor.core.processor;

import com.sap.olingo.jpa.processor.core.api.JPAManagedRecordHandler;
import com.sap.olingo.jpa.processor.core.api.JPAODataGroupProvider;
import com.sap.olingo.jpa.processor.core.api.JPAODataRequestContextAccess;
import java.util.List;
import java.util.Locale;
import org.apache.olingo.commons.api.edm.EdmAction;
import org.apache.olingo.commons.api.edm.EdmOperation;
import org.apache.olingo.commons.api.edm.provider.CsdlEdmProvider;
import org.apache.olingo.commons.api.edm.provider.CsdlOperation;
import org.apache.olingo.commons.api.edm.provider.annotation.CsdlCollection;
import org.apache.olingo.commons.api.edm.provider.annotation.CsdlConstantExpression;
import org.apache.olingo.commons.api.edm.provider.annotation.CsdlExpression;
import org.apache.olingo.commons.api.edm.provider.annotation.CsdlRecord;
import org.apache.olingo.commons.api.ex.ODataException;
import org.apache.olingo.server.api.ODataApplicationException;

/** Honor the standard Capabilities.OperationRestrictions permission alternatives. */
public final class JPAOperationAuthorization {
  private JPAOperationAuthorization() {}

  public static void requirePermissions(EdmOperation operation, JPAODataRequestContextAccess context)
      throws ODataApplicationException {
    final var groups = context.getGroupsProvider().map(JPAODataGroupProvider::getGroups).orElseGet(List::of);
    final var parameters = context.getRequestParameter();
    if (parameters != null && parameters.get(CsdlEdmProvider.class.getName()) instanceof CsdlEdmProvider contract)
      requirePermissions(operation, contract, groups);
  }

  public static void requirePermissions(EdmOperation operation, CsdlEdmProvider contract, List<String> groups)
      throws ODataApplicationException {
    // Referenced vocabulary definitions need not be loaded into the runtime EDM.
    // Read the annotations directly from the published CSDL in that case.
    final CsdlOperation declaration;
    try {
      final List<? extends CsdlOperation> operations = operation instanceof EdmAction
          ? contract.getActions(operation.getFullQualifiedName()) : contract.getFunctions(operation.getFullQualifiedName());
      declaration = operations == null ? null : operations.stream().filter(candidate -> matches(operation, candidate))
          .findFirst().orElse(null);
    } catch (ODataException failure) {
      throw new ODataApplicationException("Could not resolve operation permissions", 500, Locale.ROOT, failure);
    }
    if (declaration == null) throw JPAManagedRecordHandler.denyWrite();
    for (var annotation : declaration.getAnnotations()) {
      if (!"Org.OData.Capabilities.V1.OperationRestrictions".equals(annotation.getTerm())
          && !"Capabilities.OperationRestrictions".equals(annotation.getTerm())) continue;
      if (!(annotation.getExpression() instanceof CsdlRecord restrictions)) throw JPAManagedRecordHandler.denyWrite();
      var permissions = property(restrictions, "Permissions");
      if (permissions == null) continue;
      if (!(permissions instanceof CsdlCollection alternatives)) throw JPAManagedRecordHandler.denyWrite();
      if (!alternatives.getItems().isEmpty() && alternatives.getItems().stream().noneMatch(alternative -> {
        if (!(alternative instanceof CsdlRecord permission)) return false;
        if (!(property(permission, "Scopes") instanceof CsdlCollection scopes)) return false;
        return scopes.getItems().stream().allMatch(scope -> scope instanceof CsdlRecord record
            && property(record, "Scope") instanceof CsdlConstantExpression name && groups.contains(name.getValue()));
      })) throw JPAManagedRecordHandler.denyWrite();
    }
  }

  private static boolean matches(EdmOperation operation, CsdlOperation candidate) {
    if (operation.isBound() != candidate.isBound() || operation.getParameterNames().size() != candidate.getParameters().size())
      return false;
    return candidate.getParameters().stream().allMatch(parameter -> {
      var actual = operation.getParameter(parameter.getName());
      return actual != null && actual.isCollection() == parameter.isCollection()
          && actual.getType().getFullQualifiedName().equals(parameter.getTypeFQN());
    });
  }

  private static CsdlExpression property(CsdlRecord record, String name) {
    return record.getPropertyValues().stream().filter(value -> name.equals(value.getProperty()))
        .map(value -> value.getValue()).findFirst().orElse(null);
  }
}
