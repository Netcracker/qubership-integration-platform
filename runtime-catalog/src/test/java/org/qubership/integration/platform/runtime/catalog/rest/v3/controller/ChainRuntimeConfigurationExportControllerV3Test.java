package org.qubership.integration.platform.runtime.catalog.rest.v3.controller;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.qubership.integration.platform.runtime.catalog.service.runtimecfg.ChainRuntimeConfigurationService;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class ChainRuntimeConfigurationExportControllerV3Test {
    private static final String PATH = "/v3/chains/runtime-configuration/export";

    @Mock
    private ChainRuntimeConfigurationService service;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(new ChainRuntimeConfigurationExportControllerV3(service)).build();
    }

    @ParameterizedTest
    @ValueSource(strings = {PATH, "/api/cip" + PATH})
    void downloadsYamlNamedAfterTheRequestedResource(String path) throws Exception {
        String yaml = "kind: ConsulKV\nmetadata:\n  name: orders-logs\n";
        when(service.exportAsCustomResource("orders-logs")).thenReturn(yaml);

        mockMvc.perform(post(path).param("resourceName", "orders-logs"))
            .andExpect(status().isOk())
            .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=orders-logs.yaml"))
            .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_EXPOSE_HEADERS, HttpHeaders.CONTENT_DISPOSITION))
            .andExpect(header().longValue(HttpHeaders.CONTENT_LENGTH, yaml.getBytes(UTF_8).length))
            .andExpect(content().bytes(yaml.getBytes(UTF_8)));
    }

    @Test
    void rejectsRequestsWithoutAResourceName() throws Exception {
        mockMvc.perform(post(PATH)).andExpect(status().isBadRequest());

        verifyNoInteractions(service);
    }
}
