package org.qubership.integration.platform.runtime.catalog.service.parsers;

import org.qubership.integration.platform.parsers.SpecificationParser;

import java.util.Set;
import java.util.function.Consumer;

public final class OperationIds {

    private OperationIds() {
    }

    public static String allocate(String modelId, String operationName, Set<String> ids, Consumer<String> onDuplicate) {
        String prefix = (modelId + SpecificationParser.ID_SEPARATOR + operationName).replaceAll("[\\[\\]]", "");
        String id = prefix;
        if (ids.contains(id)) {
            onDuplicate.accept("Duplicated operation identifier: " + operationName + ". ");
            for (int suffix = 1; ids.contains(id); suffix++) {
                id = prefix + "-" + suffix;
            }
        }
        ids.add(id);
        return id;
    }
}
