package org.qubership.integration.platform.runtime.catalog.rest.v1.controller;

import io.kubernetes.client.openapi.ApiClient;
import okhttp3.MediaType;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.qubership.integration.platform.camelk.naming.validation.K8sNameValidator;
import org.qubership.integration.platform.runtime.catalog.configuration.DomainProperties;
import org.qubership.integration.platform.runtime.catalog.cr.MicroDomainService;
import org.qubership.integration.platform.runtime.catalog.cr.k8s.GenericCustomResources;
import org.qubership.integration.platform.runtime.catalog.exception.GlobalExceptionHandler;
import org.qubership.integration.platform.runtime.catalog.exception.exceptions.DomainTypeDisabledException;
import org.qubership.integration.platform.runtime.catalog.kubernetes.KubeOperator;
import org.qubership.integration.platform.runtime.catalog.model.domains.DomainType;
import org.qubership.integration.platform.runtime.catalog.rest.v1.mapper.DeploymentMapper;
import org.qubership.integration.platform.runtime.catalog.rest.v1.mapper.EngineMapper;
import org.qubership.integration.platform.runtime.catalog.service.DeploymentService;
import org.qubership.integration.platform.runtime.catalog.service.EngineService;
import org.qubership.integration.platform.runtime.catalog.service.RuntimeDeploymentService;
import org.qubership.integration.platform.runtime.catalog.service.domains.MicroDomainSource;
import org.qubership.integration.platform.runtime.catalog.util.EngineDomainUtils;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class EngineControllerTest {

    @Mock
    private EngineService engineService;
    @Mock
    private EngineMapper engineMapper;
    @Mock
    private DeploymentMapper deploymentMapper;
    @Mock
    private DeploymentService deploymentService;
    @Mock
    private RuntimeDeploymentService runtimeDeploymentService;
    @Mock
    private DomainProperties domainProperties;
    @Mock
    private MicroDomainService microDomainService;

    private EngineController controller;

    @BeforeEach
    void setUp() {
        controller = new EngineController(
                engineService,
                engineMapper,
                deploymentMapper,
                deploymentService,
                runtimeDeploymentService,
                domainProperties,
                microDomainService);
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void getEnginesKeepsTheOriginalKubernetesFailureInTheLogAndOmitsItFromTheResponse(CapturedOutput output) throws Exception {
        String body = """
                {"kind":"Status","code":403,"reason":"Forbidden","message":"Cannot list pods for cip-domain=orders in namespace team-blue."}
                """.strip();
        MockMvc mvc = withKubernetesFailure(body);

        String response = mvc.perform(get("/api/v1/cip/catalog/domains/orders/engines").accept("application/json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorMessage").value("Failed to list engine pods for micro-domain 'orders'."))
                .andReturn().getResponse().getContentAsString();

        assertThat(response).doesNotContain("Cannot list pods", "team-blue", "cip-domain", "audit-123", "Forbidden", "ApiException");
        assertThat(unescapedLog(output)).contains(
                "Failed to list v1/pods. namespace=team-blue labelSelector=cip-domain=orders",
                "io.kubernetes.client.openapi.ApiException", "HTTP response code: 403",
                "HTTP response body: " + body, "HTTP response headers:", "audit-123",
                "at org.qubership.integration.platform.runtime.catalog.kubernetes.KubeOperator.getPodsByLabel(");
    }

    @Test
    void getEnginesOmitsTheProxyResponseAndRequestDetailsWhenKubernetesReturnsNoStatus() throws Exception {
        MockMvc mvc = withKubernetesFailure("<html>Proxy denied cip-domain=orders in team-blue</html>");

        String response = mvc.perform(get("/api/v1/cip/catalog/domains/orders/engines").accept("application/json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorMessage").value("Failed to list engine pods for micro-domain 'orders'."))
                .andReturn().getResponse().getContentAsString();

        assertThat(response).doesNotContain("Proxy", "team-blue", "cip-domain", "audit-123", "ApiException");
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void deleteDomainReturnsOnlyTheFailedOperationAndDomain(CapturedOutput output) throws Exception {
        String body = """
                {"kind":"Status","message":"Denied cip-domain=orders,bg-version=blue in namespace team-blue."}
                """.strip();
        DomainProperties.DeployMethodConfiguration micro = mock(DomainProperties.DeployMethodConfiguration.class);
        when(domainProperties.getMicro()).thenReturn(micro);
        when(micro.isEnabled()).thenReturn(true);
        MicroDomainService domains = new MicroDomainService(failingOperator(body), mock(), mock(), mock(), mock(),
                mock(), false, mock(), new K8sNameValidator(), domainProperties);
        ReflectionTestUtils.setField(domains, "domainLabel", "cip-domain");
        ReflectionTestUtils.setField(domains, "bgVersionLabel", "bg-version");
        ReflectionTestUtils.setField(domains, "bgVersion", "blue");
        EngineController endpoint = new EngineController(engineService, engineMapper, deploymentMapper,
                deploymentService, runtimeDeploymentService, domainProperties, domains);
        MockMvc mvc = MockMvcBuilders.standaloneSetup(endpoint).setControllerAdvice(new GlobalExceptionHandler()).build();

        String response = mvc.perform(delete("/api/v1/cip/catalog/domains/orders").accept("application/json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorMessage").value("Failed to list HTTP routes for domain 'orders'."))
                .andReturn().getResponse().getContentAsString();

        assertThat(response).doesNotContain("Denied", "blue", "cip-domain", "bg-version", "audit-123", "Forbidden", "ApiException");
        assertThat(unescapedLog(output)).contains("gateway.networking.k8s.io/v1/httproutes", "namespace=team-blue",
                "labelSelector=", "cip-domain=orders", "bg-version=blue", "HTTP response code: 403",
                "HTTP response body: " + body, "HTTP response headers:", "audit-123",
                "at org.qubership.integration.platform.runtime.catalog.kubernetes.KubeOperator.getCustomObjectsByLabels(");
    }

    private KubeOperator failingOperator(String body) {
        ApiClient client = new ApiClient().setBasePath("https://kubernetes.test");
        client.setHttpClient(client.getHttpClient().newBuilder()
                .addInterceptor(chain -> new Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(403)
                        .message("Forbidden")
                        .header("Audit-Id", "audit-123")
                        .body(ResponseBody.create(body, MediaType.get("application/json")))
                        .build())
                .build());
        return new KubeOperator(client, "team-blue", mock(GenericCustomResources.class));
    }

    // A Spring context started by an earlier test reconfigures logback to the service's default
    // JSON format, which escapes the quotes in the captured stack trace.
    private static String unescapedLog(CapturedOutput output) {
        return output.getAll().replace("\\\"", "\"");
    }

    @Test
    void getDomainsIdentifiesMicroDomainDiscoveryWithoutRequestDetails() throws Exception {
        MockMvc mvc = withMicroDomainSource(failingOperator("Forbidden in team-blue"), mock(EngineDomainUtils.class));

        String response = mvc.perform(get("/api/v1/cip/catalog/domains").accept("application/json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorMessage").value("Failed to discover micro-domains."))
                .andReturn().getResponse().getContentAsString();

        assertThat(response).doesNotContain("team-blue", "camel.apache.org", "audit-123", "Forbidden", "ApiException");
    }

    private MockMvc withKubernetesFailure(String body) {
        KubeOperator operator = failingOperator(body);
        EngineDomainUtils domainUtils = mock(EngineDomainUtils.class);
        when(domainUtils.getDomainLabel()).thenReturn("cip-domain");
        return withMicroDomainSource(operator, domainUtils);
    }

    private MockMvc withMicroDomainSource(KubeOperator operator, EngineDomainUtils domainUtils) {
        EngineService service = new EngineService(deploymentService, domainProperties,
                List.of(new MicroDomainSource(operator, domainUtils)));
        EngineController endpoint = new EngineController(service, engineMapper, deploymentMapper,
                deploymentService, runtimeDeploymentService, domainProperties, microDomainService);
        return MockMvcBuilders.standaloneSetup(endpoint).setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    private void microDomainEnabled(boolean enabled) {
        when(microDomainService.verifyMicroDomainEnabled(any())).thenAnswer(invocation -> {
            Supplier<?> supplier = invocation.getArgument(0);
            if (enabled) {
                return supplier.get();
            }
            throw new DomainTypeDisabledException(DomainType.MICRO);
        });
    }

    @Test
    void deleteDomainDeletesTheNamedDomainWhenMicroDomainEnabled() {
        microDomainEnabled(true);

        ResponseEntity<Void> response = controller.deleteDomain("orders");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        verify(microDomainService).delete("orders");
    }

    @Test
    void deleteDomainIsRejectedWhenMicroDomainDisabled() {
        microDomainEnabled(false);

        assertThatThrownBy(() -> controller.deleteDomain("orders"))
                .isInstanceOf(DomainTypeDisabledException.class);
        verify(microDomainService, never()).delete(any());
    }
}
