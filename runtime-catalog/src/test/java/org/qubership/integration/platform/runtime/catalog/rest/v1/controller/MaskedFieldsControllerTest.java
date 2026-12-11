package org.qubership.integration.platform.runtime.catalog.rest.v1.controller;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.qubership.integration.platform.chain.impl.runtimecfg.MaskedFieldImpl;
import org.qubership.integration.platform.runtime.catalog.rest.v1.mapper.MaskedFieldsMapperImpl;
import org.qubership.integration.platform.runtime.catalog.service.MaskedFieldsService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;

import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringJUnitConfig({MaskedFieldsController.class, MaskedFieldsMapperImpl.class})
class MaskedFieldsControllerTest {
    private static final String PATH = "/v1/chains/{chainId}/masking";
    private static final String CHAIN_ID = "orders";

    @MockitoBean
    private MaskedFieldsService service;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp(@Autowired MaskedFieldsController controller) {
        mockMvc = MockMvcBuilders.standaloneSetup(controller).build();
    }

    @Test
    void listsFieldNamesAsLegacyIds() throws Exception {
        when(service.getByChainId(CHAIN_ID)).thenReturn(List.of(new MaskedFieldImpl("token"), new MaskedFieldImpl("pin")));

        mockMvc.perform(get(PATH, CHAIN_ID).accept(MediaType.APPLICATION_JSON))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.fields[*].id", containsInAnyOrder("token", "pin")))
            .andExpect(jsonPath("$.fields[*].name", containsInAnyOrder("token", "pin")));
    }

    @Test
    void createsAFieldByNameThroughTheCatalogAlias() throws Exception {
        when(service.create(CHAIN_ID, "token")).thenReturn(new MaskedFieldImpl("token"));

        mockMvc.perform(post("/api/v1/cip/catalog/chains/{chainId}/masking", CHAIN_ID)
                .accept(MediaType.APPLICATION_JSON).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"token\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.id").value("token"))
            .andExpect(jsonPath("$.name").value("token"));
    }

    @ParameterizedTest
    @CsvSource({"/field/old-name, old-name", "/field, ''"})
    void renamesNamedAndUnnamedFields(String path, String previousName) throws Exception {
        when(service.update(CHAIN_ID, previousName, "token")).thenReturn(new MaskedFieldImpl("token"));

        mockMvc.perform(put(PATH + path, CHAIN_ID)
                .accept(MediaType.APPLICATION_JSON).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"token\"}"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.id").value("token"))
            .andExpect(jsonPath("$.name").value("token"));
    }

    @Test
    void deletesTheFieldNamedInThePath() throws Exception {
        mockMvc.perform(delete(PATH + "/field/{fieldId}", CHAIN_ID, "token"))
            .andExpect(status().isNoContent())
            .andExpect(content().string(""));

        verify(service).delete(CHAIN_ID, "token");
    }

    @Test
    void deletesTheFieldsListedInTheRequestBody() throws Exception {
        mockMvc.perform(post(PATH + "/field", CHAIN_ID).contentType(MediaType.APPLICATION_JSON)
                .content("[\"token\",\"pin\"]"))
            .andExpect(status().isNoContent())
            .andExpect(content().string(""));

        verify(service).delete(CHAIN_ID, List.of("token", "pin"));
    }
}
