package org.qubership.integration.platform.io.readers.migrations.system;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.qubership.integration.platform.io.readers.migrations.FileMigrationService;
import org.qubership.integration.platform.io.readers.migrations.common.MigrationUtil;

import java.util.List;
import java.util.Map;

import static org.qubership.integration.platform.io.model.exportimport.system.ServiceDocument.*;
import static org.qubership.integration.platform.io.readers.migrations.system.V103ServiceFileMigration.*;

public final class V103ServiceFileRevert {
    private final FileMigrationService fileMigrationService;

    public V103ServiceFileRevert(FileMigrationService fileMigrationService) {
        this.fileMigrationService = fileMigrationService;
    }

    public ServiceDocuments revert(ServiceDocuments documents) {
        ObjectNode service = documents.service();
        ObjectNode serviceContent = content(service);
        var type = serviceType(service.path(SCHEMA).textValue());
        if (type != null) {
            serviceContent.put(SERVICE_TYPE, type.name());
        }
        MigrationUtil.removeMigrationVersion(serviceContent, Integer.toString(VERSION));

        V103ServiceFileMigration.readOwners(documents);
        List<ObjectNode> versions = documents.versions().stream()
                .map(version -> revertVersion(version, documents.resources()))
                .toList();
        List<ObjectNode> groups = documents.groups().stream().map(group -> {
            content(group).remove(APIS);
            return fileMigrationService.revert(group);
        }).toList();
        return new ServiceDocuments(fileMigrationService.revert(service), groups, versions, documents.resources());
    }

    private ObjectNode revertVersion(ObjectNode version, Map<String, String> resources) {
        if (hasSchema(version, API)) {
            ArrayNode metadata = content(version).putArray(SOURCES);
            V103ServiceFileMigration.readApi(version, resources::get).forEach(source -> metadata.addObject()
                    .put("id", source.getId()).put("name", source.getName()).put("fileName", source.getFileName())
                    .put("mainSource", source.isMainSource()).put("sourceHash", source.getSourceHash()));
            content(version).remove(List.of(SPECIFICATIONS, SPECIFICATION_TYPE, SPECIFICATION_VERSION));
            version.remove(SCHEMA);
        }
        return fileMigrationService.revert(version);
    }
}
