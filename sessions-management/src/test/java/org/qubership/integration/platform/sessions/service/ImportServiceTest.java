package org.qubership.integration.platform.sessions.service;

import org.junit.jupiter.api.Test;
import org.qubership.integration.platform.sessions.controller.ImportController;
import org.qubership.integration.platform.sessions.exception.GlobalExceptionHandler;
import org.qubership.integration.platform.sessions.exception.ImportException;
import org.qubership.integration.platform.sessions.properties.opensearch.*;
import org.qubership.integration.platform.sessions.properties.sessions.*;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ImportServiceTest {
    private ImportService service() {
        OpenSearchProperties openSearch = new OpenSearchProperties(null, null,
                new IndexProperties(null, new ElementsIndexProperties("elements")));
        return new ImportService(new ObjectMapper(), null,
                new SessionsProperties(new BulkRequestProperties(4096, 4096, 5)),
                null, openSearch, null);
    }

    @Test
    void malformedJsonIsWrappedAsImportException() {
        ImportException exception = assertThrows(ImportException.class,
                () -> service().importSessions(new MockMultipartFile[]{file("{", "sessions.json")}));
        assertEquals("Error while reading file sessions.json", exception.getMessage());
        assertNotNull(exception.getCause());
    }

    @Test
    void incompatibleJsonValueIsWrappedAsImportException() {
        ImportException exception = assertThrows(ImportException.class,
                () -> service().importSessions(new MockMultipartFile[]{file("[1]", "sessions.json")}));
        assertEquals("Error while reading file sessions.json", exception.getMessage());
        assertNotNull(exception.getCause());
    }

    @Test
    void malformedUploadAnswersBadRequestWithJacksonCause() throws Exception {
        MockMvc mockMvc = MockMvcBuilders.standaloneSetup(new ImportController(service()))
                .setControllerAdvice(new GlobalExceptionHandler()).build();

        mockMvc.perform(multipart("/v1/sessions/import")
                        .file(file("{", "sessions.json"))
                        .contentType(MediaType.MULTIPART_FORM_DATA))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorMessage").value("Error while reading file sessions.json"))
                .andExpect(jsonPath("$.stacktrace").value(org.hamcrest.Matchers.containsString("MismatchedInputException")));
    }

    @Test
    void fileReadFailureKeepsExistingImportExceptionPath() {
        MockMultipartFile unreadable = new MockMultipartFile("files", "sessions.json", "application/json", new byte[0]) {
            @Override
            public byte[] getBytes() throws IOException {
                throw new IOException("read failed");
            }
        };
        ImportException exception = assertThrows(ImportException.class,
                () -> service().importSessions(new MockMultipartFile[]{unreadable}));
        assertEquals("Error while reading file sessions.json", exception.getMessage());
        assertEquals("read failed", exception.getCause().getMessage());
    }

    private MockMultipartFile file(String body, String name) {
        return new MockMultipartFile("files", name, "application/json", body.getBytes());
    }
}
