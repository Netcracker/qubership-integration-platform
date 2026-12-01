/*
 * Copyright 2024-2025 NetCracker Technology Corporation
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.qubership.integration.platform.runtime.catalog.service.exportimport.serializer;

import com.fasterxml.jackson.dataformat.yaml.YAMLMapper;
import lombok.extern.slf4j.Slf4j;
import org.qubership.integration.platform.io.model.exportimport.system.ServiceDocument;
import org.qubership.integration.platform.runtime.catalog.model.system.exportimport.*;
import org.qubership.integration.platform.runtime.catalog.util.ExportImportUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.qubership.integration.platform.io.model.exportimport.ExportImportConstants.RESOURCES_FOLDER_PREFIX;

@Slf4j
@Component
public class ExportableObjectWriterVisitor {

    private final YAMLMapper yamlMapper;

    @Value("${cip.export.legacy-format}")
    private boolean isLegacyExport;

    @Autowired
    public ExportableObjectWriterVisitor(YAMLMapper yamlExportImportMapper) {
        this.yamlMapper = yamlExportImportMapper;
    }

    public void visit(ExportedIntegrationSystem exportedIntegrationSystem, ZipOutputStream zipOut, String entryPath) throws IOException {
        ExportImportUtils.writeSystemObject(zipOut,
                entryPath + ExportImportUtils.generateMainSystemFileExportName(exportedIntegrationSystem.getId(), isLegacyExport),
                yamlMapper.writeValueAsString(exportedIntegrationSystem.getObjectNode()));
    }

    public void visit(ExportedSpecificationGroup exportedSpecificationGroup, ZipOutputStream zipOut, String entryPath) throws IOException {
        String id = exportedSpecificationGroup.getId();
        String fileName = ServiceDocument.hasSchema(exportedSpecificationGroup.getObjectNode(), ServiceDocument.API_GROUP)
                ? ExportImportUtils.generateApiGroupFileExportName(id)
                : ExportImportUtils.generateSpecificationGroupFileExportName(id, isLegacyExport);
        ExportImportUtils.writeSystemObject(zipOut, entryPath + fileName,
                yamlMapper.writeValueAsString(exportedSpecificationGroup.getObjectNode()));
    }

    public void visit(ExportedSpecification exportedSpecification, ZipOutputStream zipOut, String entryPath) throws IOException {
        String id = exportedSpecification.getId();
        String fileName = ServiceDocument.hasSchema(exportedSpecification.getObjectNode(), ServiceDocument.API)
                ? ExportImportUtils.generateApiFileExportName(id)
                : ExportImportUtils.generateSpecificationFileExportName(id, isLegacyExport);
        ExportImportUtils.writeSystemObject(zipOut, entryPath + fileName,
                yamlMapper.writeValueAsString(exportedSpecification.getObjectNode()));
    }

    public void visit(ExportedSpecificationSource exportedSpecificationSource, ZipOutputStream zipOut, String entryPath) throws IOException {
        if (exportedSpecificationSource.getSource() == null) {
            log.warn("Can't find source for specification {}", exportedSpecificationSource.getId());
            return;
        }

        String sourceDirectory = isLegacyExport ? entryPath : entryPath + RESOURCES_FOLDER_PREFIX;
        String fileName = sourceEntryPath(sourceDirectory, exportedSpecificationSource.getName());
        ExportImportUtils.writeSourceEntry(zipOut, new ZipEntry(fileName), exportedSpecificationSource.getSource());
    }

    public void visit(ExportedContextService exportedContextService, ZipOutputStream zipOut, String entryPath) throws IOException {
        ExportImportUtils.writeSystemObject(zipOut,
                entryPath + ExportImportUtils.generateMainContextServiceFileExportName(exportedContextService.getId(), isLegacyExport),
                yamlMapper.writeValueAsString(exportedContextService.getObjectNode()));
    }

    public void visit(ExportedMCPSystemObject exportedMCPSystemObject, ZipOutputStream zipOut, String entryPath) throws IOException {
        ExportImportUtils.writeSystemObject(zipOut,
                entryPath + ExportImportUtils.generateMCPServiceFileExportName(exportedMCPSystemObject.getId(), isLegacyExport),
                yamlMapper.writeValueAsString(exportedMCPSystemObject.getObjectNode()));
    }

    private static String sourceEntryPath(String directory, String name) {
        Path base = Path.of(directory).toAbsolutePath().normalize();
        Path source = ExportImportUtils.resolveServiceArchivePath(base, name);
        return directory + base.relativize(source).toString().replace('\\', '/');
    }
}
