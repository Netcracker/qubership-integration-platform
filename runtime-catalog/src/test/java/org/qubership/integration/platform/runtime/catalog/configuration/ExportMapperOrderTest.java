package org.qubership.integration.platform.runtime.catalog.configuration;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

class ExportMapperOrderTest {
    @Test
    void preservesPropertyDeclarationOrder() {
        String yaml = new MapperAutoConfiguration().yamlExportImportMapper(true).writeValueAsString(new Fields());
        assertTrue(yaml.indexOf("z:") < yaml.indexOf("a:"));
    }

    static class Fields {
        public int z = 1;
        public int a = 2;
    }
}
