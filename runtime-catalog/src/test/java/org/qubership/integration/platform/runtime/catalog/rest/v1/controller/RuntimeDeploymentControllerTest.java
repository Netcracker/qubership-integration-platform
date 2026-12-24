package org.qubership.integration.platform.runtime.catalog.rest.v1.controller;

import org.junit.jupiter.api.Test;
import org.qubership.integration.platform.runtime.catalog.configuration.MapperAutoConfiguration;
import org.qubership.integration.platform.runtime.catalog.model.deployment.engine.ChainRuntimeDeployment;
import org.qubership.integration.platform.runtime.catalog.model.deployment.engine.DeploymentStatus;
import org.qubership.integration.platform.runtime.catalog.model.deployment.update.DeploymentInfo;
import org.qubership.integration.platform.runtime.catalog.service.RuntimeDeploymentService;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RuntimeDeploymentControllerTest {

    @Test
    void returnsRawJsonBytesForRuntimeDeploymentResponse() {
        RuntimeDeploymentService runtimeDeploymentService = mock(RuntimeDeploymentService.class);
        when(runtimeDeploymentService.getChainRuntimeDeployments()).thenReturn(Map.of("chain-1", List.of(deployment())));
        JsonMapper mapper = new MapperAutoConfiguration().primaryObjectMapper();
        RuntimeDeploymentController controller = new RuntimeDeploymentController(
                runtimeDeploymentService, mapper);

        ResponseEntity<?> response = controller.findChainRuntimeDeployments(null);

        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_JSON);
        assertThat(response.getBody()).isInstanceOf(byte[].class);
        assertThat(mapper.readTree((byte[]) response.getBody())).isEqualTo(mapper.readTree("""
                {"chain-1":[{"host":"engine-1","status":"DEPLOYED","suspended":false,
                "errorMessage":"example","deploymentInfo":{"deploymentId":"deployment-1","chainName":"chain"}}]}
                """));
    }

    @Test
    void appliesJacksonFiltersToRuntimeDeploymentJsonBytes() {
        RuntimeDeploymentService runtimeDeploymentService = mock(RuntimeDeploymentService.class);
        when(runtimeDeploymentService.getChainRuntimeDeployments()).thenReturn(Map.of("chain-1", List.of(deployment())));
        JsonMapper mapper = new MapperAutoConfiguration().primaryObjectMapper();
        RuntimeDeploymentController controller = new RuntimeDeploymentController(
                runtimeDeploymentService, mapper);

        ResponseEntity<?> response = controller.findChainRuntimeDeployments(new String[] {"host", "deploymentInfo.deploymentId"});

        assertThat(response.getBody()).isInstanceOf(byte[].class);
        assertThat(mapper.readTree((byte[]) response.getBody())).isEqualTo(mapper.readTree("""
                {"chain-1":[{"host":"engine-1","deploymentInfo":{"deploymentId":"deployment-1"}}]}
                """));
    }

    private static ChainRuntimeDeployment deployment() {
        return ChainRuntimeDeployment.builder()
                .host("engine-1")
                .status(DeploymentStatus.DEPLOYED)
                .errorMessage("example")
                .deploymentInfo(DeploymentInfo.builder().deploymentId("deployment-1").chainName("chain").build())
                .build();
    }
}
