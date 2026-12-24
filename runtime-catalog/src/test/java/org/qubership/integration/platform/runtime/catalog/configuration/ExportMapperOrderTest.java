package org.qubership.integration.platform.runtime.catalog.configuration;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExportMapperOrderTest {
    @Test
    void preservesPropertyDeclarationOrder() {
        String yaml = new MapperAutoConfiguration().yamlExportImportMapper(true).writeValueAsString(new Fields());
        int zPosition = yaml.indexOf("z:");
        int aPosition = yaml.indexOf("a:");
        assertNotEquals(-1, zPosition);
        assertNotEquals(-1, aPosition);
        assertTrue(zPosition < aPosition);
    }

    static class Fields {
        public int z = 1;
        public int a = 2;
    }
}
