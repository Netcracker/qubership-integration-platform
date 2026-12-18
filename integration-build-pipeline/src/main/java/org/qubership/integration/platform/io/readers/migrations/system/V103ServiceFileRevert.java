package org.qubership.integration.platform.io.readers.migrations.system;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.qubership.integration.platform.chain.model.ImportSpecificationSource;
import org.qubership.integration.platform.io.model.exportimport.system.IntegrationSystemType;
import org.qubership.integration.platform.io.readers.migrations.FileMigrationService;
import org.qubership.integration.platform.io.readers.migrations.common.MigrationUtil;
import org.qubership.integration.platform.io.readers.system.ApiDocumentReader;
import org.qubership.integration.platform.io.readers.system.ServiceDocumentValidator;
import org.qubership.integration.platform.parsers.impl.WsdlSpecificationParser;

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
        IntegrationSystemType type = serviceType(service.path(SCHEMA).textValue());
        if (type != null) {
            serviceContent.put(SERVICE_TYPE, type.name());
            service.put(SCHEMA, schema("service"));
        }
        MigrationUtil.removeMigrationVersion(serviceContent, Integer.toString(VERSION));

        ServiceDocumentValidator.readOwners(documents);
        ServiceDocumentValidator.validateApiTypes(documents);
        String protocol = serviceContent.path("protocol").textValue();
        List<ObjectNode> versions = documents.versions().stream()
                .map(version -> revertVersion(version, protocol, documents.resources()))
                .toList();
        List<ObjectNode> groups = documents.groups().stream().map(group -> {
            content(group).remove(APIS);
            if (hasSchema(group, API_GROUP)) {
                group.put(SCHEMA, schema("specification-group"));
            }
            return fileMigrationService.revert(group);
        }).toList();
        return new ServiceDocuments(fileMigrationService.revert(service), groups, versions, documents.resources());
    }

    private ObjectNode revertVersion(ObjectNode version, String protocol, Map<String, String> resources) {
        if (hasSchema(version, API)) {
            WsdlSpecificationParser wsdl = ApiDocumentReader.defaultWsdlParser();
            List<ImportSpecificationSource> sources = new ApiDocumentReader(wsdl).readApi(version, protocol, resources::get);
            ObjectNode body = content(version);
            new LegacyApiOperations(wsdl).restore(body, protocol, sources);
            ArrayNode metadata = body.putArray(SOURCES);
            for (ImportSpecificationSource source : sources) {
                ObjectNode entry = metadata.addObject().put("id", source.getId()).put("name", source.getName())
                        .put("fileName", source.getFileName()).put("mainSource", source.isMainSource());
                if (source.getSourceHash() != null) {
                    entry.put("sourceHash", source.getSourceHash());
                }
            }
            body.remove(List.of(SPECIFICATIONS, SPECIFICATION_TYPE, SPECIFICATION_VERSION));
            version.put(SCHEMA, schema("specification"));
        }
        return fileMigrationService.revert(version);
    }
}
