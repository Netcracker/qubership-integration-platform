package org.qubership.integration.platform.runtime.catalog.service.variables;

import org.junit.jupiter.api.Test;
import org.qubership.integration.platform.runtime.catalog.util.ExportImportUtils;
import org.springframework.mock.web.MockMultipartFile;
import tools.jackson.dataformat.yaml.YAMLMapper;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

class CommonVariablesArchiveImportTest {
    @Test
    void malformedYamlInUploadedZipIsWrappedAndCleanedUp() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("variables/common-variables.yaml"));
            zip.write("variables: [".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        CommonVariablesService service = new CommonVariablesService(null, new YAMLMapper(), null, null, null, null);
        File temp = new File(ExportImportUtils.IMPORT_TMP_DIR_PATH);
        Set<String> before = importDirectories(temp);

        RuntimeException exception = assertThrows(RuntimeException.class, () -> service.importVariables(
                new MockMultipartFile("file", "variables.zip", "application/zip", bytes.toByteArray()), Set.of()));

        assertEquals("Unable to convert file to variables", exception.getMessage());
        assertInstanceOf(tools.jackson.core.JacksonException.class, exception.getCause());
        assertEquals(before, importDirectories(temp));
    }

    private Set<String> importDirectories(File temp) {
        return Arrays.stream(temp.listFiles()).map(File::getName)
                .filter(name -> name.matches("[0-9a-f-]{36}"))
                .collect(Collectors.toSet());
    }
}
