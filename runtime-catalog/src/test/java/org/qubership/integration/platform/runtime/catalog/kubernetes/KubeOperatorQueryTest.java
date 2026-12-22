package org.qubership.integration.platform.runtime.catalog.kubernetes;

import com.coreos.monitoring.models.V1ServiceMonitor;
import io.kubernetes.client.openapi.ApiException;
import io.kubernetes.client.openapi.JSON;
import io.kubernetes.client.openapi.apis.AppsV1Api;
import io.kubernetes.client.openapi.apis.CoreV1Api;
import io.kubernetes.client.openapi.apis.CustomObjectsApi;
import io.kubernetes.client.openapi.models.V1ConfigMap;
import io.kubernetes.client.openapi.models.V1ConfigMapList;
import io.kubernetes.client.openapi.models.V1ContainerStatus;
import io.kubernetes.client.openapi.models.V1Deployment;
import io.kubernetes.client.openapi.models.V1DeploymentList;
import io.kubernetes.client.openapi.models.V1DeploymentSpec;
import io.kubernetes.client.openapi.models.V1ObjectMeta;
import io.kubernetes.client.openapi.models.V1Pod;
import io.kubernetes.client.openapi.models.V1PodList;
import io.kubernetes.client.openapi.models.V1PodStatus;
import io.kubernetes.client.openapi.models.V1Secret;
import io.kubernetes.client.openapi.models.V1SecretList;
import io.kubernetes.client.openapi.models.V1Service;
import io.kubernetes.client.openapi.models.V1ServiceList;
import io.kubernetes.client.openapi.models.V1ServicePort;
import io.kubernetes.client.openapi.models.V1ServiceSpec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.qubership.integration.platform.runtime.catalog.cr.k8s.CamelKIntegration;
import org.qubership.integration.platform.runtime.catalog.cr.k8s.GenericCustomResources;
import org.qubership.integration.platform.runtime.catalog.cr.k8s.KubeCustomObject;
import org.qubership.integration.platform.runtime.catalog.exception.exceptions.kubernetes.KubeApiException;
import org.qubership.integration.platform.runtime.catalog.model.kubernetes.operator.KubeDeployment;
import org.qubership.integration.platform.runtime.catalog.model.kubernetes.operator.KubePod;
import org.qubership.integration.platform.runtime.catalog.model.kubernetes.operator.PodRunningStatus;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Covers the read paths of {@link KubeOperator}: how a label selector is built from its arguments,
 * how Kubernetes models are mapped onto the catalog models, and the two failure conventions. A 404
 * on a whole-kind listing means the CRD is not installed and yields an empty result; every other
 * API error becomes a {@link KubeApiException} carrying the original as its
 * {@code originalException}.
 */
class KubeOperatorQueryTest {

    private static final String NAMESPACE = "cip";
    private static final String ISTIO_GROUP = "networking.istio.io";
    private static final String ISTIO_VERSION = "v1";
    private static final String SERVICE_ENTRIES_PLURAL = "serviceentries";
    private static final String DESTINATION_RULES_PLURAL = "destinationrules";
    private static final String CAMEL_K_GROUP = "camel.apache.org";
    private static final String CAMEL_K_VERSION = "v1";
    private static final String INTEGRATIONS_PLURAL = "integrations";
    private static final String MONITORING_GROUP = "monitoring.coreos.com";
    private static final String MONITORING_VERSION = "v1";
    private static final String SERVICE_MONITORS_PLURAL = "servicemonitors";
    private static final String MESH_GROUP = "core.netcracker.com";
    private static final String MESH_VERSION = "v1";
    private static final String MESHES_PLURAL = "meshes";

    private CoreV1Api coreApi;
    private AppsV1Api appsApi;
    private CustomObjectsApi customObjectsApi;
    private KubeOperator kubeOperator;

    @BeforeEach
    void setUp() {
        kubeOperator = new KubeOperator();
        coreApi = mock(CoreV1Api.class);
        appsApi = mock(AppsV1Api.class);
        customObjectsApi = mock(CustomObjectsApi.class);
        ReflectionTestUtils.setField(kubeOperator, "coreApi", coreApi);
        ReflectionTestUtils.setField(kubeOperator, "appsApi", appsApi);
        ReflectionTestUtils.setField(kubeOperator, "customObjectsApi", customObjectsApi);
        ReflectionTestUtils.setField(kubeOperator, "namespace", NAMESPACE);
    }

    @Test
    void getDeploymentsByLabelSelectsOnTheBareKeyWhenNoValueIsGiven() throws ApiException {
        AppsV1Api.APIlistNamespacedDeploymentRequest request = stubDeploymentList();
        when(request.execute()).thenReturn(new V1DeploymentList().items(List.of()));

        kubeOperator.getDeploymentsByLabel("app.kubernetes.io/part-of");

        verify(request).labelSelector("app.kubernetes.io/part-of");
    }

    @Test
    void getDeploymentsByLabelMapsDeploymentsOntoTheCatalogModel() throws ApiException {
        AppsV1Api.APIlistNamespacedDeploymentRequest request = stubDeploymentList();
        V1Deployment deployment = new V1Deployment()
                .metadata(new V1ObjectMeta()
                        .uid("2f1c4a90-0a1e-4a1f-9f2b-0d5a8c7e1234")
                        .name("engine-service")
                        .labels(Map.of("app", "engine-service", "app.kubernetes.io/version", "1.7.0")))
                .spec(new V1DeploymentSpec().replicas(3));
        when(request.execute()).thenReturn(new V1DeploymentList().items(List.of(deployment)));

        List<KubeDeployment> deployments = kubeOperator.getDeploymentsByLabel("app", "engine-service");

        verify(request).labelSelector("app=engine-service");
        assertEquals(1, deployments.size());
        KubeDeployment mapped = deployments.get(0);
        assertEquals("2f1c4a90-0a1e-4a1f-9f2b-0d5a8c7e1234", mapped.getId());
        assertEquals("engine-service", mapped.getName());
        assertEquals(NAMESPACE, mapped.getNamespace());
        assertEquals(3, mapped.getReplicas());
        assertEquals("1.7.0", mapped.getVersion());
        assertEquals("engine-service", mapped.getLabels().get("app"));
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void getDeploymentsByLabelWrapsApiFailures(CapturedOutput output) throws ApiException {
        AppsV1Api.APIlistNamespacedDeploymentRequest request = stubDeploymentList();
        ApiException apiException = new ApiException(403, "Forbidden", Map.of("Audit-Id", List.of("internal-id")), """
                {"kind":"Status","message":"Cannot list deployments for app=engine-service in namespace cip."}
                """);
        when(request.execute()).thenThrow(apiException);

        KubeApiException exception = assertThrows(KubeApiException.class,
                () -> kubeOperator.getDeploymentsByLabel("app", "engine-service"));

        assertTrue(output.getAll().contains("apps/v1/deployments. namespace=cip labelSelector=app=engine-service"));
        assertTrue(output.getAll().contains("internal-id"));
        assertEquals("Cannot list deployments for [redacted] in namespace [redacted].", exception.getMessage());
        assertSame(apiException, exception.getOriginalException());
    }

    @Test
    void getPodsByLabelMapsPhaseAddressAndFirstContainerReadiness() throws ApiException {
        CoreV1Api.APIlistNamespacedPodRequest request = stubPodList();
        V1Pod pod = new V1Pod()
                .metadata(new V1ObjectMeta().name("engine-service-6d4f8b7c9d-abcde"))
                .status(new V1PodStatus()
                        .phase("Running")
                        .podIP("10.128.4.17")
                        .containerStatuses(List.of(new V1ContainerStatus().ready(true))));
        when(request.execute()).thenReturn(new V1PodList().items(List.of(pod)));

        List<KubePod> pods = kubeOperator.getPodsByLabel("app", "engine-service");

        verify(request).labelSelector("app=engine-service");
        assertEquals(1, pods.size());
        KubePod mapped = pods.get(0);
        assertEquals("engine-service-6d4f8b7c9d-abcde", mapped.getName());
        assertEquals(PodRunningStatus.RUNNING, mapped.getRunningStatus());
        assertEquals("10.128.4.17", mapped.getIp());
        assertEquals(NAMESPACE, mapped.getNamespace());
        assertTrue(mapped.isReady());
    }

    @Test
    void getPodsByLabelReportsNotReadyWhenTheStatusCarriesNoContainers() throws ApiException {
        CoreV1Api.APIlistNamespacedPodRequest request = stubPodList();
        V1Pod pod = new V1Pod()
                .metadata(new V1ObjectMeta().name("engine-service-6d4f8b7c9d-fghij"))
                .status(new V1PodStatus().phase("Pending"));
        when(request.execute()).thenReturn(new V1PodList().items(List.of(pod)));

        List<KubePod> pods = kubeOperator.getPodsByLabel("app", "engine-service");

        assertEquals(1, pods.size());
        assertEquals(PodRunningStatus.PENDING, pods.get(0).getRunningStatus());
        assertFalse(pods.get(0).isReady());
        assertNull(pods.get(0).getIp());
    }

    @Test
    void getPodsByLabelWrapsApiFailures() throws ApiException {
        CoreV1Api.APIlistNamespacedPodRequest request = stubPodList();
        ApiException apiException = new ApiException(403, "Forbidden", Map.of("Audit-Id", List.of("internal-id")), """
                {"kind":"Status","message":"Cannot list pods for app=engine-service in namespace cip."}
                """);
        when(request.execute()).thenThrow(apiException);

        KubeApiException exception = assertThrows(KubeApiException.class,
                () -> kubeOperator.getPodsByLabel("app", "engine-service"));

        assertEquals("Cannot list pods for [redacted] in namespace [redacted].", exception.getMessage());
        assertSame(apiException, exception.getOriginalException());
    }

    @Test
    void getServicesSkipsBlueGreenVersionedServices() throws ApiException {
        CoreV1Api.APIlistNamespacedServiceRequest request = stubServiceList();
        V1Service service = new V1Service()
                .metadata(new V1ObjectMeta().uid("6b0f2a13-7c88-4a5e-9b31-2c9f7a1d5e42").name("engine-service"))
                .spec(new V1ServiceSpec().ports(List.of(
                        new V1ServicePort().port(8080),
                        new V1ServicePort().port(8443))));
        V1Service blueGreenService = new V1Service()
                .metadata(new V1ObjectMeta().uid("9d1a5c77-2e64-4f0b-8a19-3f7c6b2e8a90").name("engine-service-v2"))
                .spec(new V1ServiceSpec().ports(List.of(new V1ServicePort().port(8080))));
        when(request.execute()).thenReturn(new V1ServiceList().items(List.of(service, blueGreenService)));

        List<KubeService> services = kubeOperator.getServices();

        assertEquals(1, services.size());
        KubeService mapped = services.get(0);
        assertEquals("engine-service", mapped.getName());
        assertEquals("6b0f2a13-7c88-4a5e-9b31-2c9f7a1d5e42", mapped.getId());
        assertEquals(NAMESPACE, mapped.getNamespace());
        assertEquals(List.of(8080, 8443), mapped.getPorts());
    }

    @Test
    void getServicesWrapsApiFailures() throws ApiException {
        CoreV1Api.APIlistNamespacedServiceRequest request = stubServiceList();
        ApiException apiException = new ApiException(403, "Forbidden", Map.of("Audit-Id", List.of("internal-id")), """
                {"kind":"Status","message":"Cannot list services in namespace cip."}
                """);
        when(request.execute()).thenThrow(apiException);

        KubeApiException exception = assertThrows(KubeApiException.class, () -> kubeOperator.getServices());

        assertEquals("Cannot list services in namespace [redacted].", exception.getMessage());
        assertSame(apiException, exception.getOriginalException());
    }

    @Test
    void getIntegrationsByLabelsJoinsEveryLabelIntoOneSelector() throws ApiException {
        CustomObjectsApi.APIlistNamespacedCustomObjectRequest request =
                stubCustomObjectList(CAMEL_K_GROUP, CAMEL_K_VERSION, INTEGRATIONS_PLURAL);
        when(request.execute()).thenReturn(rawList(List.of(rawObject("Integration", "order-chain"))));
        Map<String, String> labels = new LinkedHashMap<>();
        labels.put("app.kubernetes.io/part-of", "cip");
        labels.put("cip.microdomain", "default");

        List<CamelKIntegration> integrations = kubeOperator.getIntegrationsByLabels(labels);

        verify(request).labelSelector("app.kubernetes.io/part-of=cip,cip.microdomain=default");
        assertEquals(1, integrations.size());
        assertEquals("order-chain", integrations.get(0).getMetadata().getName());
    }

    @Test
    void getIntegrationsByLabelsWrapsApiFailures() throws ApiException {
        CustomObjectsApi.APIlistNamespacedCustomObjectRequest request =
                stubCustomObjectList(CAMEL_K_GROUP, CAMEL_K_VERSION, INTEGRATIONS_PLURAL);
        ApiException apiException = forbiddenList();
        when(request.execute()).thenThrow(apiException);
        Map<String, String> labels = Map.of("app", "cip");

        KubeApiException exception = assertThrows(KubeApiException.class,
                () -> kubeOperator.getIntegrationsByLabels(labels));

        assertEquals("User cannot list resources.", exception.getMessage());
        assertSame(apiException, exception.getOriginalException());
    }

    @Test
    void getCamelKIntegrationReadsTheCamelKCoordinates() throws ApiException {
        CustomObjectsApi.APIgetNamespacedCustomObjectRequest request =
                mock(CustomObjectsApi.APIgetNamespacedCustomObjectRequest.class);
        when(customObjectsApi.getNamespacedCustomObject(
                CAMEL_K_GROUP, CAMEL_K_VERSION, NAMESPACE, INTEGRATIONS_PLURAL, "order-chain")).thenReturn(request);
        when(request.execute()).thenReturn(rawObject("Integration", "order-chain"));

        Optional<KubeCustomObject> integration = kubeOperator.getCamelKIntegration("order-chain");

        assertEquals("order-chain", integration.orElseThrow().getMetadata().getName());
    }

    @Test
    void getServiceMonitorsByLabelReturnsTheListedItems() throws ApiException {
        CustomObjectsApi.APIlistNamespacedCustomObjectRequest request =
                stubCustomObjectList(MONITORING_GROUP, MONITORING_VERSION, SERVICE_MONITORS_PLURAL);
        when(request.execute()).thenReturn(rawList(List.of(rawObject("ServiceMonitor", "order-chain-monitor"))));

        List<V1ServiceMonitor> serviceMonitors = kubeOperator.getServiceMonitorsByLabel("app", "cip");

        verify(request).labelSelector("app=cip");
        assertEquals(1, serviceMonitors.size());
        assertEquals("order-chain-monitor", serviceMonitors.get(0).getMetadata().getName());
    }

    @Test
    void getServiceMonitorsByLabelWrapsApiFailures() throws ApiException {
        CustomObjectsApi.APIlistNamespacedCustomObjectRequest request =
                stubCustomObjectList(MONITORING_GROUP, MONITORING_VERSION, SERVICE_MONITORS_PLURAL);
        ApiException apiException = forbiddenList();
        when(request.execute()).thenThrow(apiException);

        KubeApiException exception = assertThrows(KubeApiException.class,
                () -> kubeOperator.getServiceMonitorsByLabel("app", "cip"));

        assertEquals("User cannot list resources.", exception.getMessage());
        assertSame(apiException, exception.getOriginalException());
    }

    @Test
    void getCustomObjectsByLabelAndDefinitionQueriesTheCoordinatesOfTheDefinition() throws ApiException {
        CustomObjectsApi.APIlistNamespacedCustomObjectRequest request =
                stubCustomObjectList(MESH_GROUP, MESH_VERSION, MESHES_PLURAL);
        when(request.execute()).thenReturn(rawList(List.of(rawObject("Mesh", "cip-mesh"))));

        List<KubeCustomObject> customObjects =
                kubeOperator.getCustomObjectsByLabelAndDefinition("app", "cip", meshDefinition());

        verify(request).labelSelector("app=cip");
        assertEquals(1, customObjects.size());
        assertEquals("cip-mesh", customObjects.get(0).getMetadata().getName());
    }

    @Test
    void getCustomObjectsByLabelsReturnsOnlyTheKubernetesStatusMessageOnFailure() throws ApiException {
        CustomObjectsApi.APIlistNamespacedCustomObjectRequest request =
                stubCustomObjectList(MESH_GROUP, MESH_VERSION, MESHES_PLURAL);
        ApiException apiException = forbiddenList();
        when(request.execute()).thenThrow(apiException);

        KubeApiException exception = assertThrows(KubeApiException.class,
                () -> kubeOperator.getCustomObjectsByLabels(MESH_GROUP, MESH_VERSION, MESHES_PLURAL, Map.of("app", "cip")));

        assertEquals("User cannot list resources.", exception.getMessage());
        assertSame(apiException, exception.getOriginalException());
    }

    @Test
    void getCustomObjectsByLabelAndDefinitionReturnsOnlyTheKubernetesStatusMessageOnFailure() throws ApiException {
        CustomObjectsApi.APIlistNamespacedCustomObjectRequest request =
                stubCustomObjectList(MESH_GROUP, MESH_VERSION, MESHES_PLURAL);
        ApiException apiException = forbiddenList();
        when(request.execute()).thenThrow(apiException);
        GenericCustomResources.CustomResourceDefinition definition = meshDefinition();

        KubeApiException exception = assertThrows(KubeApiException.class,
                () -> kubeOperator.getCustomObjectsByLabelAndDefinition("app", "cip", definition));

        assertEquals("User cannot list resources.", exception.getMessage());
        assertSame(apiException, exception.getOriginalException());
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void getCustomObjectsByLabelsKeepsTheNamespaceAndSelectorInTheLog(CapturedOutput output) throws ApiException {
        CustomObjectsApi.APIlistNamespacedCustomObjectRequest request =
                stubCustomObjectList(MESH_GROUP, MESH_VERSION, MESHES_PLURAL);
        when(request.execute()).thenThrow(new ApiException(403, "Forbidden", Map.of(), """
                {"kind":"Status","message":"Cannot list meshes for app=orders,active in namespace cip."}
                """));
        Map<String, String> labels = new LinkedHashMap<>();
        labels.put("app", "orders");
        labels.put("active", null);

        KubeApiException exception = assertThrows(KubeApiException.class,
                () -> kubeOperator.getCustomObjectsByLabels(MESH_GROUP, MESH_VERSION, MESHES_PLURAL, labels));

        assertEquals("Cannot list meshes for [redacted] in namespace [redacted].", exception.getMessage());
        assertTrue(output.getAll().contains("Failed to list core.netcracker.com/v1/meshes. namespace=cip labelSelector=app=orders,active"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "bg-version=v1,cip-domain=orders",
            "cip-domain=orders, bg-version=v1",
            "cip-domain=orders",
            "bg-version = 'v1'",
            "cip-domain=\"orders\"",
            "cip-domain%3Dorders%2Cbg-version%3Dv1",
            "bg-version%3dv1%2ccip-domain%3dorders",
            "org.qubership.integration.platform%2FsnapshotId",
            "orders",
            "cip-domain"
    })
    void redactsSelectorRequirementsEvenWhenKubernetesEchoesOnlyPartOfTheSelector(String echo) throws ApiException {
        Map<String, String> labels = new LinkedHashMap<>();
        labels.put("cip-domain", "orders");
        labels.put("bg-version", "v1");
        labels.put("org.qubership.integration.platform/snapshotId", null);

        assertEquals("Invalid selector [redacted].", meshListError(labels, "Invalid selector " + echo + "."));
    }

    @Test
    void redactsTheNamespaceInServiceAccountsAndDelimitedNamesWithoutChangingResourceNames() throws ApiException {
        String message = "system:serviceaccount:cip:cip-runtime-catalog cannot read namespace_cip or label cip-domain.";

        assertEquals("system:serviceaccount:[redacted]:cip-runtime-catalog cannot read namespace_[redacted] or label cip-domain.",
                meshListError(Map.of("app", "orders"), message));
    }

    @Test
    void redactsTheNamespaceInAnEncodedServiceAccount() throws ApiException {
        assertEquals("Denied system:serviceaccount:[redacted]:catalog.",
                meshListError(Map.of("app", "orders"), "Denied system%3Aserviceaccount%3Acip%3Acatalog."));
    }

    @Test
    void redactsTheWholeQualifiedKeyWhenAnotherLabelIsItsPrefix() throws ApiException {
        Map<String, String> labels = new LinkedHashMap<>();
        labels.put("app", "orders");
        labels.put("app.kubernetes.io/name", "orders");

        assertEquals("Invalid selector [redacted].", meshListError(labels, "Invalid selector app.kubernetes.io/name=orders."));
    }

    @Test
    void redactsBareSelectorKeysOnlyAsWholeTokens() throws ApiException {
        Map<String, String> labels = new LinkedHashMap<>();
        labels.put("active", null);

        assertEquals("The inactive resource needs [redacted].", meshListError(labels, "The inactive resource needs active."));
    }

    private String meshListError(Map<String, String> labels, String message) throws ApiException {
        CustomObjectsApi.APIlistNamespacedCustomObjectRequest request =
                stubCustomObjectList(MESH_GROUP, MESH_VERSION, MESHES_PLURAL);
        String body = JSON.serialize(Map.of("kind", "Status", "message", message));
        when(request.execute()).thenThrow(new ApiException(403, "Forbidden", Map.of(), body));

        return assertThrows(KubeApiException.class,
                () -> kubeOperator.getCustomObjectsByLabels(MESH_GROUP, MESH_VERSION, MESHES_PLURAL, labels)).getMessage();
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"kind\":\"Status\"}", "{\"kind\":\"Status\",\"message\":\" \"}"})
    void listFallbackOmitsTheNamespaceAndSelectorWhenStatusHasNoMessage(String body) throws ApiException {
        String group = "cip.example.com";
        CustomObjectsApi.APIlistNamespacedCustomObjectRequest request = stubCustomObjectList(group, "v1", "orders");
        when(request.execute()).thenThrow(new ApiException(403, "Forbidden", Map.of(), body));

        KubeApiException exception = assertThrows(KubeApiException.class,
                () -> kubeOperator.getCustomObjectsByLabels(group, "v1", "orders", Map.of("app", "orders")));

        assertEquals("Failed to list Kubernetes resources.", exception.getMessage());
    }

    @Test
    void getCustomObjectsByLabelsOmitsSelectorValuesThatMatchTheResourcePath() throws ApiException {
        CustomObjectsApi.APIlistNamespacedCustomObjectRequest request =
                stubCustomObjectList(MESH_GROUP, MESH_VERSION, MESHES_PLURAL);
        when(request.execute()).thenThrow(new ApiException("Connection refused by internal host"));

        KubeApiException exception = assertThrows(KubeApiException.class,
                () -> kubeOperator.getCustomObjectsByLabels(MESH_GROUP, MESH_VERSION, MESHES_PLURAL, Map.of("bg-version", "v1")));

        assertEquals("Failed to list Kubernetes resources.", exception.getMessage());
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void getCustomObjectsByLabelAndDefinitionOmitsTheProxyErrorPage(CapturedOutput output) throws ApiException {
        CustomObjectsApi.APIlistNamespacedCustomObjectRequest request =
                stubCustomObjectList(MESH_GROUP, MESH_VERSION, MESHES_PLURAL);
        when(request.execute()).thenThrow(new ApiException(502, "Bad Gateway", Map.of(), "<html>Proxy error</html>"));

        KubeApiException exception = assertThrows(KubeApiException.class,
                () -> kubeOperator.getCustomObjectsByLabelAndDefinition("app", "cip", meshDefinition()));

        assertEquals("Failed to list Kubernetes resources.", exception.getMessage());
        assertTrue(output.getAll().contains("Failed to list core.netcracker.com/v1/meshes. namespace=cip labelSelector=app=cip"));
    }

    @Test
    void getServiceEntriesListsEveryIstioServiceEntryInTheNamespace() throws ApiException {
        CustomObjectsApi.APIlistNamespacedCustomObjectRequest request =
                stubCustomObjectList(ISTIO_GROUP, ISTIO_VERSION, SERVICE_ENTRIES_PLURAL);
        when(request.execute()).thenReturn(rawList(List.of(rawObject("ServiceEntry", "api-example-com"))));

        List<KubeCustomObject> serviceEntries = kubeOperator.getServiceEntries();

        assertEquals(1, serviceEntries.size());
        assertEquals("api-example-com", serviceEntries.get(0).getMetadata().getName());
    }

    @Test
    void getDestinationRulesListsEveryIstioDestinationRuleInTheNamespace() throws ApiException {
        CustomObjectsApi.APIlistNamespacedCustomObjectRequest request =
                stubCustomObjectList(ISTIO_GROUP, ISTIO_VERSION, DESTINATION_RULES_PLURAL);
        when(request.execute()).thenReturn(rawList(List.of(rawObject("DestinationRule", "api-example-com"))));

        List<KubeCustomObject> destinationRules = kubeOperator.getDestinationRules();

        assertEquals(1, destinationRules.size());
        assertEquals("api-example-com", destinationRules.get(0).getMetadata().getName());
    }

    @Test
    void getServiceEntriesReturnsNoneWhenTheIstioCrdIsNotInstalled() throws ApiException {
        CustomObjectsApi.APIlistNamespacedCustomObjectRequest request =
                stubCustomObjectList(ISTIO_GROUP, ISTIO_VERSION, SERVICE_ENTRIES_PLURAL);
        when(request.execute()).thenThrow(new ApiException(404, "Not Found"));

        assertTrue(kubeOperator.getServiceEntries().isEmpty());
    }

    @Test
    void getDestinationRulesReturnsNoneWhenTheIstioCrdIsNotInstalled() throws ApiException {
        CustomObjectsApi.APIlistNamespacedCustomObjectRequest request =
                stubCustomObjectList(ISTIO_GROUP, ISTIO_VERSION, DESTINATION_RULES_PLURAL);
        when(request.execute()).thenThrow(new ApiException(404, "Not Found"));

        assertTrue(kubeOperator.getDestinationRules().isEmpty());
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void getServiceEntriesLogsTheApiFailureAndRedactsTheNamespace(CapturedOutput output) throws ApiException {
        CustomObjectsApi.APIlistNamespacedCustomObjectRequest request =
                stubCustomObjectList(ISTIO_GROUP, ISTIO_VERSION, SERVICE_ENTRIES_PLURAL);
        when(request.execute()).thenThrow(new ApiException(403, "Forbidden", Map.of(), """
                {"kind":"Status","message":"Cannot list service entries in namespace cip."}
                """));

        KubeApiException exception = assertThrows(KubeApiException.class, kubeOperator::getServiceEntries);

        assertEquals("Cannot list service entries in namespace [redacted].", exception.getMessage());
        assertTrue(output.getAll().contains("Failed to list networking.istio.io/v1/serviceentries. namespace=cip"));
        assertTrue(output.getAll().contains("HTTP response code: 403"));
    }

    @Test
    void getDestinationRulesWrapsApiFailuresOtherThanNotFound() throws ApiException {
        CustomObjectsApi.APIlistNamespacedCustomObjectRequest request =
                stubCustomObjectList(ISTIO_GROUP, ISTIO_VERSION, DESTINATION_RULES_PLURAL);
        ApiException apiException = new ApiException(500, "Internal Server Error");
        when(request.execute()).thenThrow(apiException);

        KubeApiException exception = assertThrows(KubeApiException.class, () -> kubeOperator.getDestinationRules());

        assertEquals("Failed to list Kubernetes resources.", exception.getMessage());
        assertSame(apiException, exception.getOriginalException());
    }

    @Test
    void getServicesByLabelReturnsTheKubernetesServicesUnchanged() throws ApiException {
        CoreV1Api.APIlistNamespacedServiceRequest request = stubServiceList();
        V1Service service = new V1Service().metadata(new V1ObjectMeta().name("engine-service"));
        when(request.execute()).thenReturn(new V1ServiceList().items(List.of(service)));

        List<V1Service> services = kubeOperator.getServicesByLabel("app", "cip");

        verify(request).labelSelector("app=cip");
        assertEquals(List.of(service), services);
    }

    @Test
    void getServicesByLabelWrapsApiFailures() throws ApiException {
        CoreV1Api.APIlistNamespacedServiceRequest request = stubServiceList();
        ApiException apiException = forbiddenList();
        when(request.execute()).thenThrow(apiException);

        KubeApiException exception = assertThrows(KubeApiException.class,
                () -> kubeOperator.getServicesByLabel("app", "cip"));

        assertEquals("User cannot list resources.", exception.getMessage());
        assertSame(apiException, exception.getOriginalException());
    }

    @Test
    void getConfigMapsByLabelReturnsTheKubernetesConfigMapsUnchanged() throws ApiException {
        CoreV1Api.APIlistNamespacedConfigMapRequest request = stubConfigMapList();
        V1ConfigMap configMap = new V1ConfigMap().metadata(new V1ObjectMeta().name("order-chain-sources"));
        when(request.execute()).thenReturn(new V1ConfigMapList().items(List.of(configMap)));

        List<V1ConfigMap> configMaps = kubeOperator.getConfigMapsByLabel("app", "cip");

        verify(request).labelSelector("app=cip");
        assertEquals(List.of(configMap), configMaps);
    }

    @Test
    void getConfigMapsByLabelWrapsApiFailures() throws ApiException {
        CoreV1Api.APIlistNamespacedConfigMapRequest request = stubConfigMapList();
        ApiException apiException = forbiddenList();
        when(request.execute()).thenThrow(apiException);

        KubeApiException exception = assertThrows(KubeApiException.class,
                () -> kubeOperator.getConfigMapsByLabel("app", "cip"));

        assertEquals("User cannot list resources.", exception.getMessage());
        assertSame(apiException, exception.getOriginalException());
    }

    @Test
    void getSecretsByLabelReturnsTheKubernetesSecretsUnchanged() throws ApiException {
        CoreV1Api.APIlistNamespacedSecretRequest request = stubSecretList();
        V1Secret secret = new V1Secret().metadata(new V1ObjectMeta().name("order-chain-credentials"));
        when(request.execute()).thenReturn(new V1SecretList().items(List.of(secret)));

        List<V1Secret> secrets = kubeOperator.getSecretsByLabel("app", "cip");

        verify(request).labelSelector("app=cip");
        assertEquals(List.of(secret), secrets);
    }

    @Test
    void getSecretsByLabelWrapsApiFailures() throws ApiException {
        CoreV1Api.APIlistNamespacedSecretRequest request = stubSecretList();
        ApiException apiException = forbiddenList();
        when(request.execute()).thenThrow(apiException);

        KubeApiException exception = assertThrows(KubeApiException.class,
                () -> kubeOperator.getSecretsByLabel("app", "cip"));

        assertEquals("User cannot list resources.", exception.getMessage());
        assertSame(apiException, exception.getOriginalException());
    }

    private static ApiException forbiddenList() {
        return new ApiException(403, "Forbidden", Map.of("Audit-Id", List.of("internal-id")), """
                {"kind":"Status","status":"Failure","message":"User cannot list resources.",
                 "reason":"Forbidden","code":403}
                """);
    }

    private static GenericCustomResources.CustomResourceDefinition meshDefinition() {
        return new GenericCustomResources.CustomResourceDefinition(
                MESH_GROUP, MESH_VERSION, "Mesh", MESHES_PLURAL, true);
    }

    private AppsV1Api.APIlistNamespacedDeploymentRequest stubDeploymentList() {
        AppsV1Api.APIlistNamespacedDeploymentRequest request =
                mock(AppsV1Api.APIlistNamespacedDeploymentRequest.class);
        when(appsApi.listNamespacedDeployment(NAMESPACE)).thenReturn(request);
        when(request.labelSelector(anyString())).thenReturn(request);
        return request;
    }

    private CoreV1Api.APIlistNamespacedPodRequest stubPodList() {
        CoreV1Api.APIlistNamespacedPodRequest request = mock(CoreV1Api.APIlistNamespacedPodRequest.class);
        when(coreApi.listNamespacedPod(NAMESPACE)).thenReturn(request);
        when(request.labelSelector(anyString())).thenReturn(request);
        return request;
    }

    private CoreV1Api.APIlistNamespacedServiceRequest stubServiceList() {
        CoreV1Api.APIlistNamespacedServiceRequest request = mock(CoreV1Api.APIlistNamespacedServiceRequest.class);
        when(coreApi.listNamespacedService(NAMESPACE)).thenReturn(request);
        when(request.labelSelector(anyString())).thenReturn(request);
        return request;
    }

    private CoreV1Api.APIlistNamespacedConfigMapRequest stubConfigMapList() {
        CoreV1Api.APIlistNamespacedConfigMapRequest request = mock(CoreV1Api.APIlistNamespacedConfigMapRequest.class);
        when(coreApi.listNamespacedConfigMap(NAMESPACE)).thenReturn(request);
        when(request.labelSelector(anyString())).thenReturn(request);
        return request;
    }

    private CoreV1Api.APIlistNamespacedSecretRequest stubSecretList() {
        CoreV1Api.APIlistNamespacedSecretRequest request = mock(CoreV1Api.APIlistNamespacedSecretRequest.class);
        when(coreApi.listNamespacedSecret(NAMESPACE)).thenReturn(request);
        when(request.labelSelector(anyString())).thenReturn(request);
        return request;
    }

    private CustomObjectsApi.APIlistNamespacedCustomObjectRequest stubCustomObjectList(
            String group, String version, String plural) {
        CustomObjectsApi.APIlistNamespacedCustomObjectRequest request =
                mock(CustomObjectsApi.APIlistNamespacedCustomObjectRequest.class);
        when(customObjectsApi.listNamespacedCustomObject(group, version, NAMESPACE, plural)).thenReturn(request);
        when(request.labelSelector(anyString())).thenReturn(request);
        return request;
    }

    private static Map<String, Object> rawList(List<Map<String, Object>> items) {
        Map<String, Object> list = new LinkedHashMap<>();
        list.put("items", items);
        return list;
    }

    private static Map<String, Object> rawObject(String kind, String name) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("name", name);
        Map<String, Object> object = new LinkedHashMap<>();
        object.put("kind", kind);
        object.put("metadata", metadata);
        return object;
    }
}
