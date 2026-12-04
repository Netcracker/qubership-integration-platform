package org.qubership.integration.platform.io.readers.migrations.system;

import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.List;
import java.util.Map;

public record ServiceDocuments(
        ObjectNode service,
        List<ObjectNode> groups,
        List<ObjectNode> versions,
        Map<String, String> resources
) { }
