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

package org.qubership.integration.platform.io.readers.system;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.qubership.integration.platform.chain.model.ImportEnvironment;
import org.qubership.integration.platform.chain.model.ImportSpecificationGroup;
import org.qubership.integration.platform.chain.model.ImportSystem;
import org.qubership.integration.platform.io.model.exportimport.system.IntegrationSystemDto;
import org.qubership.integration.platform.io.model.exportimport.system.IntegrationSystemType;
import org.qubership.integration.platform.io.model.exportimport.system.OperationProtocol;
import org.qubership.integration.platform.io.readers.migrations.FileMigrationService;
import org.qubership.integration.platform.io.readers.migrations.versions.VersionsGetterService;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.dataformat.yaml.YAMLMapper;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class IntegrationSystemReaderTest {

    @TempDir
    Path serviceDir;

    private FileMigrationService fileMigrationService;
    private IntegrationSystemReader reader;

    @BeforeEach
    void setUp() throws Exception {
        // Migration is exercised by its own tests; here it passes the document through unchanged.
        fileMigrationService = mock(FileMigrationService.class);
        when(fileMigrationService.migrate(anyString(), any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(fileMigrationService.migrate(any(ObjectNode.class), any())).thenAnswer(invocation -> invocation.getArgument(0));
        VersionsGetterService versionsGetterService = mock(VersionsGetterService.class);

        reader = new IntegrationSystemReader(
                new YAMLMapper(), fileMigrationService, versionsGetterService, List.of());
    }

    @DisplayName("read migrates the file, deserializes it, and maps the enum, audit-user, and environment fields")
    @Test
    void readsSystemFileIntoModel() throws IOException {
        String systemYaml = """
                id: sys-1
                name: Payment System
                content:
                  description: A description
                  integrationSystemType: EXTERNAL
                  protocol: HTTP
                  createdBy:
                    id: u-1
                    username: alice
                  environments:
                    - id: env-1
                      name: Prod
                      address: http://example.org
                      sourceType: MANUAL
                  labels:
                    - prod
                """;
        Path systemFile = serviceDir.resolve("sys-1.service.qip.yaml");
        Files.writeString(systemFile, systemYaml);

        ImportSystem result = reader.read(systemFile.toFile());

        assertEquals("sys-1", result.getId());
        assertEquals("Payment System", result.getName());
        assertEquals("A description", result.getDescription());
        assertEquals(IntegrationSystemType.EXTERNAL, result.getIntegrationSystemType());
        assertEquals(OperationProtocol.HTTP, result.getProtocol());
        assertEquals("u-1", result.getCreatedBy().getId());
        assertEquals("alice", result.getCreatedBy().getUsername());
        assertEquals(1, result.getEnvironments().size());
        ImportEnvironment environment = result.getEnvironments().get(0);
        assertEquals("env-1", environment.getId());
        assertEquals("http://example.org", environment.getAddress());
        assertEquals(List.of("prod"), result.getLabels());
    }

    @DisplayName("read leaves a separate group file unversioned when the system file has no migration metadata")
    @Test
    void leavesSeparateFileUnversionedWithoutSystemMetadata() throws Exception {
        Path systemFile = serviceDir.resolve("sys-3.service.qip.yaml");
        Files.writeString(systemFile, """
                id: sys-3
                name: Created System
                content:
                  integrationSystemType: EXTERNAL
                """);
        Files.writeString(serviceDir.resolve("group-1.specification-group.qip.yaml"), """
                id: group-1
                name: Group
                parentId: sys-3
                """);

        reader.read(systemFile.toFile());

        ArgumentCaptor<ObjectNode> migrated = ArgumentCaptor.forClass(ObjectNode.class);
        verify(fileMigrationService).migrate(migrated.capture(), any());
        assertFalse(migrated.getValue().has("migrations"));
    }

    @DisplayName("read binds current-format group and specification files from text, keeping unquoted number-like strings")
    @Test
    void keepsNumberLikeStringsInCurrentFormatSpecificationFiles() throws Exception {
        Path systemFile = serviceDir.resolve("sys-4.service.cip.yaml");
        Files.writeString(systemFile, """
                id: sys-4
                name: System
                content:
                  integrationSystemType: EXTERNAL
                """);
        Files.writeString(serviceDir.resolve("group-1.specification-group.cip.yaml"), """
                id: group-1
                name: 1.10
                content:
                  parentId: sys-4
                """);
        Files.writeString(serviceDir.resolve("model-1.specification.cip.yaml"), """
                id: model-1
                name: Model
                content:
                  parentId: group-1
                  version: 1.10
                """);

        ImportSystem result = reader.read(systemFile.toFile());

        ImportSpecificationGroup group = result.getSpecificationGroups().get(0);
        assertEquals("1.10", group.getName());
        assertEquals("1.10", group.getSystemModels().get(0).getVersion());
    }

    @DisplayName("toModel flattens the export content block onto the model")
    @Test
    void toModelFlattensContent() {
        IntegrationSystemDto dto = IntegrationSystemDto.builder()
                .id("sys-2")
                .name("Order System")
                .build();

        ImportSystem result = reader.toModel(dto);

        assertEquals("sys-2", result.getId());
        assertEquals("Order System", result.getName());
    }

    @DisplayName("malformed group YAML keeps its contextual error and Jackson cause")
    @Test
    void malformedGroupYamlKeepsContextAndCause() throws Exception {
        assertContextualFailure("buildGroup", "group.yaml", "Failed to construct specification group from YAML");
    }

    @DisplayName("malformed model YAML keeps its contextual error and Jackson cause")
    @Test
    void malformedModelYamlKeepsContextAndCause() throws Exception {
        assertContextualFailure("buildModel", "model.yaml", "Failed to construct specification from YAML");
    }

    private void assertContextualFailure(String methodName, String name, String message) throws Exception {
        Path file = Files.createTempFile(serviceDir, name, ".yaml");
        Files.writeString(file, "[");
        Method method = methodName.equals("buildGroup")
                ? reader.getClass().getDeclaredMethod(methodName, java.io.File.class, String.class)
                : reader.getClass().getDeclaredMethod(methodName, java.io.File.class, String.class, java.io.File.class);
        method.setAccessible(true);
        InvocationTargetException invocation = assertThrows(InvocationTargetException.class,
                () -> method.invoke(reader, methodName.equals("buildGroup")
                        ? new Object[]{file.toFile(), null}
                        : new Object[]{file.toFile(), null, serviceDir.toFile()}));
        RuntimeException exception = assertInstanceOf(RuntimeException.class, invocation.getCause());
        assertEquals(message, exception.getMessage());
        assertInstanceOf(tools.jackson.core.JacksonException.class, exception.getCause());
    }
}
