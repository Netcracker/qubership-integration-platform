package org.qubership.integration.platform.runtime.catalog.cr;

import org.qubership.integration.platform.runtime.catalog.service.variables.CommonVariablesService;
import org.qubership.integration.platform.runtime.catalog.service.variables.SecuredVariableService;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;

import static org.qubership.integration.platform.runtime.catalog.validation.EntityValidator.VARIABLE_NAME_PATTERN_PREDICATE;

final class RouteVariableLookup implements Function<String, String> {
    private static final String NAMESPACE_VARIABLE = "namespace";

    private final CommonVariablesService commonVariablesService;
    private final SecuredVariableService securedVariableService;
    private final String namespace;
    private final Map<String, Map<String, String>> namedSecrets = new HashMap<>();
    private Map<String, String> commonVariables;
    private Map<String, String> defaultSecretVariables;

    RouteVariableLookup(
            CommonVariablesService commonVariablesService,
            SecuredVariableService securedVariableService,
            String namespace
    ) {
        this.commonVariablesService = commonVariablesService;
        this.securedVariableService = securedVariableService;
        this.namespace = namespace;
    }

    @Override
    public String apply(String variableName) {
        int separator = variableName.indexOf(':');
        if (separator >= 0) {
            String secretName = variableName.substring(0, separator);
            if (!VARIABLE_NAME_PATTERN_PREDICATE.test(secretName)) {
                return null;
            }
            return namedSecrets.computeIfAbsent(secretName, securedVariableService::getNamedVariablesForResolution)
                    .get(variableName.substring(separator + 1));
        }

        if (defaultSecretVariables == null) {
            defaultSecretVariables = securedVariableService.getDefaultVariablesForResolution();
        }
        String securedValue = defaultSecretVariables.get(variableName);
        if (securedValue != null) {
            return securedValue;
        }
        if (NAMESPACE_VARIABLE.equals(variableName)) {
            return namespace;
        }
        if (commonVariables == null) {
            commonVariables = commonVariablesService.getVariables();
        }
        return commonVariables.get(variableName);
    }
}
