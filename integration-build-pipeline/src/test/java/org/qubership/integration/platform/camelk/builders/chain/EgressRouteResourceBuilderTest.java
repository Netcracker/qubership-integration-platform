package org.qubership.integration.platform.camelk.builders.chain;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import com.fasterxml.jackson.dataformat.yaml.YAMLGenerator;
import com.fasterxml.jackson.dataformat.yaml.YAMLMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.qubership.integration.platform.camelk.model.BuildInfo;
import org.qubership.integration.platform.camelk.model.ResourceBuildContext;
import org.qubership.integration.platform.camelk.model.ResourceBuildError;
import org.qubership.integration.platform.camelk.model.options.ResourceBuildOptions;
import org.qubership.integration.platform.camelk.model.routes.Route;
import org.qubership.integration.platform.camelk.model.routes.RouteType;
import org.qubership.integration.platform.camelk.naming.NamingStrategy;
import org.qubership.integration.platform.camelk.naming.validation.K8sNameValidator;
import org.qubership.integration.platform.camelk.services.ResourceBuildService;
import org.qubership.integration.platform.camelk.services.RoutesGetterService;
import org.qubership.integration.platform.camelk.sources.IntegrationServiceCatalog;
import org.qubership.integration.platform.camelk.util.paths.EgressTarget;
import org.qubership.integration.platform.chain.model.Chain;
import org.qubership.integration.platform.chain.model.Element;
import org.qubership.integration.platform.chain.model.Snapshot;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class EgressRouteResourceBuilderTest {

    private RoutesGetterService routesGetterService;
    private EgressRouteResourceBuilder builder;

    @BeforeEach
    void setUp() {
        routesGetterService = mock(RoutesGetterService.class);
        NamingStrategy<ResourceBuildContext<Snapshot>> egressNamingStrategy =
                context -> "my-domain-v1-" + context.getData().getId() + "-egress-routes";

        // Mirrors the MINIMIZE_QUOTES setting of the production "customResourceYamlMapper" bean
        // (see YamlMapperConfiguration), so assertions here can match unquoted YAML scalars the
        // same way the real generated CRs render them.
        YAMLFactory yamlFactory = YAMLFactory.builder()
                .enable(YAMLGenerator.Feature.MINIMIZE_QUOTES)
                .build();
        builder = new EgressRouteResourceBuilder(
                new YAMLMapper(yamlFactory),
                routesGetterService,
                egressNamingStrategy,
                new K8sNameValidator());
        org.springframework.test.util.ReflectionTestUtils.setField(builder, "egressGatewayName", "egress-gateway");
        org.springframework.test.util.ReflectionTestUtils.setField(builder, "domainLabel", "cip.domain");
        org.springframework.test.util.ReflectionTestUtils.setField(builder, "bgVersionLabel", "cip.bg-version");
        org.springframework.test.util.ReflectionTestUtils.setField(builder, "bgVersion", "v1");
        org.springframework.test.util.ReflectionTestUtils.setField(builder, "hostResourcesEnabled", true);
    }

    private ResourceBuildContext<List<Snapshot>> contextWithSnapshot(String snapshotId) {
        return contextWithSnapshots(snapshot(snapshotId));
    }

    private ResourceBuildContext<List<Snapshot>> contextWithSnapshots(Snapshot... snapshots) {
        return contextWithSnapshots(null, snapshots);
    }

    private ResourceBuildContext<List<Snapshot>> contextWithSnapshots(
            Function<String, String> variableLookup,
            Snapshot... snapshots
    ) {
        return ResourceBuildContext.create(BuildInfo.builder()
                        .options(ResourceBuildOptions.builder().name("my-domain").build())
                        .build(),
                        mock(IntegrationServiceCatalog.class),
                        variableLookup)
                .updateTo(List.of(snapshots));
    }

    private Snapshot snapshot(String snapshotId) {
        Snapshot snapshot = mock(Snapshot.class);
        when(snapshot.getId()).thenReturn(snapshotId);
        return snapshot;
    }

    @Test
    void buildEmitsOneHttpRoutePerSnapshotAndOneServiceEntryPerHost() throws Exception {
        Snapshot first = snapshot("snap-1");
        Snapshot second = snapshot("snap-2");
        when(routesGetterService.getRoutes(eq(first), any())).thenReturn(List.of(
                Route.builder().path("https://api.example.com/a").gatewayPrefix("/http-sender/elem-a/hash")
                        .type(RouteType.EXTERNAL_SENDER).build()));
        when(routesGetterService.getRoutes(eq(second), any())).thenReturn(List.of(
                Route.builder().path("https://api.example.com/b").gatewayPrefix("/http-sender/elem-b/hash")
                        .type(RouteType.EXTERNAL_SENDER).build()));

        String result = builder.build(contextWithSnapshots(first, second));

        List<JsonNode> httpRoutes = new YAMLMapper().readValues(new YAMLFactory().createParser(result), JsonNode.class)
                .readAll().stream()
                .filter(document -> "HTTPRoute".equals(document.path("kind").asText()))
                .toList();
        assertEquals(2, httpRoutes.size());
        assertEquals("my-domain-v1-snap-1-egress-routes", httpRoutes.get(0).at("/metadata/name").asText());
        assertEquals("snap-1", httpRoutes.get(0).at("/metadata/labels").path(SourceConfigMapBuilder.SNAPSHOT_ID_LABEL).asText());
        assertEquals("/http-sender/elem-a/hash", httpRoutes.get(0).at("/spec/rules/0/matches/0/path/value").asText());
        assertEquals(1, httpRoutes.get(0).at("/spec/rules").size());
        assertEquals("my-domain-v1-snap-2-egress-routes", httpRoutes.get(1).at("/metadata/name").asText());
        assertEquals("/http-sender/elem-b/hash", httpRoutes.get(1).at("/spec/rules/0/matches/0/path/value").asText());
        assertEquals(1, httpRoutes.get(1).at("/spec/rules").size());
        assertEqualsOccurrences(1, "kind: ServiceEntry", result);
    }

    @Test
    void disabledWhenThereAreNoEgressRoutes() {
        when(routesGetterService.getRoutes(any(), any())).thenReturn(List.of(
                Route.builder().path("/#{chain-a}").type(RouteType.EXTERNAL_TRIGGER).build()));
        ResourceBuildContext<List<Snapshot>> context = contextWithSnapshots(name -> {
            throw new AssertionError("Unexpected variable lookup for " + name);
        }, snapshot("snap-1"));

        assertFalse(builder.enabled(context));
    }

    @Test
    void enabledWhenThereIsAtLeastOneEgressRoute() {
        when(routesGetterService.getRoutes(any(), any())).thenReturn(List.of(
                Route.builder().path("https://api.example.com").gatewayPrefix("/system/elem-a")
                        .type(RouteType.EXTERNAL_SERVICE).build()));

        assertTrue(builder.enabled(contextWithSnapshot("snap-1")));
    }

    @Test
    void buildEmitsHttpRouteServiceEntryAndDestinationRuleForAnHttpsRoute() throws Exception {
        when(routesGetterService.getRoutes(any(), any())).thenReturn(List.of(
                Route.builder().path("https://api.example.com/v2").gatewayPrefix("/system/elem-a")
                        .type(RouteType.EXTERNAL_SERVICE).build()));

        String result = builder.build(contextWithSnapshot("snap-1"));

        assertTrue(result.contains("kind: HTTPRoute"));
        assertTrue(result.contains("name: my-domain-v1-snap-1-egress-routes"));
        assertTrue(result.contains("name: egress-gateway"));
        assertTrue(result.contains("value: /system/elem-a"));
        assertTrue(result.contains("kind: ServiceEntry"));
        assertTrue(result.contains("api.example.com"));
        assertTrue(result.contains("kind: DestinationRule"));
        assertTrue(result.contains("mode: SIMPLE"));
    }

    @Test
    void buildLowercasesOnlyTheSenderHostname() throws Exception {
        when(routesGetterService.getRoutes(any(), any())).thenReturn(List.of(
                Route.builder().path("https://ORDERS-API:8080/Orders").gatewayPrefix("/http-sender/elem-a/hash")
                        .type(RouteType.EXTERNAL_SENDER).build()));

        JsonNode rules = httpRouteRules(builder.build(contextWithSnapshot("snap-1")));

        assertEgressRule(rules.get(0), "/http-sender/elem-a/hash", "orders-api", 8080, "/Orders");
    }

    @Test
    void buildResolvesVariablesForSenderAndExternalServiceTargets() throws Exception {
        when(routesGetterService.getRoutes(any(), any())).thenReturn(List.of(
                Route.builder().path("#{ordersBase}").gatewayPrefix("/http-sender/elem-a/hash")
                        .variableName("sender-a").type(RouteType.EXTERNAL_SENDER).build(),
                Route.builder().path("#{serviceBase}/api").gatewayPrefix("/system/elem-b")
                        .connectTimeout(120000L).variableName("service-b").type(RouteType.EXTERNAL_SERVICE).build()));
        Map<String, String> variables = Map.of(
                "ordersBase", "https://orders.example.com:9443",
                "serviceBase", "http://service.example.com:8080");
        ResourceBuildContext<List<Snapshot>> context = contextWithSnapshots(variables::get, snapshot("snap-1"));

        JsonNode rules = httpRouteRules(builder.build(context));

        assertEquals(2, rules.size());
        assertEgressRule(rules.get(0), "/http-sender/elem-a/hash", "orders.example.com", 9443, "/");
        assertEgressRule(rules.get(1), "/system/elem-b/404fcd7c3c5901a81d4c2299f89f97d4d4ee65fa",
                "service.example.com", 8080, "/api");
    }

    @ParameterizedTest
    @CsvSource({
        "#{e2e-secret-fixture:ordersBase}/v3/orders?expand=items, /prefix/v3/orders",
        "#{e2e-secret-fixture:ordersBase}, /prefix"
    })
    void buildKeepsThePathFromTheSecuredBaseUrl(String destination, String rewritePath) throws Exception {
        when(routesGetterService.getRoutes(any(), any())).thenReturn(List.of(
                Route.builder().path(destination)
                        .gatewayPrefix("/http-sender/secured/hash")
                        .variableName("secured-sender").type(RouteType.EXTERNAL_SENDER).build()));
        Map<String, String> variables = Map.of(
                "e2e-secret-fixture:ordersBase", "https://e2e-secured-orders.invalid:9443/prefix");
        ResourceBuildContext<List<Snapshot>> context = contextWithSnapshots(variables::get, snapshot("snap-1"));

        JsonNode rules = httpRouteRules(builder.build(context));

        assertEquals(1, rules.size());
        assertEgressRule(rules.get(0), "/http-sender/secured/hash", "e2e-secured-orders.invalid", 9443, rewritePath);
    }

    @Test
    void buildResolvesAHostVariableAfterTheScheme() throws Exception {
        when(routesGetterService.getRoutes(any(), any())).thenReturn(List.of(
                Route.builder().path("https://#{ordersHost}/v3/orders?expand=items")
                        .gatewayPrefix("/http-sender/literal-scheme/hash")
                        .variableName("common-host-sender").type(RouteType.EXTERNAL_SENDER).build()));
        Map<String, String> variables = Map.of("ordersHost", "e2e-literal-orders.invalid");
        ResourceBuildContext<List<Snapshot>> context = contextWithSnapshots(variables::get, snapshot("snap-1"));

        JsonNode rules = httpRouteRules(builder.build(context));

        assertEquals(1, rules.size());
        assertEgressRule(rules.get(0), "/http-sender/literal-scheme/hash",
                "e2e-literal-orders.invalid", 443, "/v3/orders");
    }

    @Test
    void buildHandlesContextsWithoutRouteVariableLookup() throws Exception {
        when(routesGetterService.getRoutes(any(), any())).thenReturn(List.of(
                Route.builder().path("https://api.example.com/v2").gatewayPrefix("/http-sender/elem-a/hash")
                        .variableName("sender-a").type(RouteType.EXTERNAL_SENDER).build()));

        JsonNode rules = httpRouteRules(builder.build(contextWithSnapshot("snap-1")));

        assertEquals(1, rules.size());
        assertEgressRule(rules.get(0), "/http-sender/elem-a/hash", "api.example.com", 443, "/v2");
    }

    @Test
    void buildDoesNotLookUpVariablesForALiteralUrl() throws Exception {
        when(routesGetterService.getRoutes(any(), any())).thenReturn(List.of(
                Route.builder().path("https://api.example.com/v2").gatewayPrefix("/http-sender/elem-a/hash")
                        .type(RouteType.EXTERNAL_SENDER).build()));
        ResourceBuildContext<List<Snapshot>> context = contextWithSnapshots(name -> {
            throw new AssertionError("Unexpected variable lookup for " + name);
        }, snapshot("snap-1"));

        JsonNode rules = httpRouteRules(builder.build(context));

        assertEquals(1, rules.size());
        assertEgressRule(rules.get(0), "/http-sender/elem-a/hash", "api.example.com", 443, "/v2");
    }

    @ParameterizedTest
    @CsvSource({
        "EXTERNAL_SENDER, http-sender, HTTP Sender, URI",
        "EXTERNAL_SERVICE, service-call, Service Call, environment address"
    })
    void missingVariableReportsTheOwningElementAndField(
            RouteType type, String elementType, String component, String field
    ) {
        Snapshot snapshot = snapshotWithEgressDestination(type, elementType, "#{missingBase}/v2");
        ResourceBuildContext<List<Snapshot>> context = contextWithSnapshots(name -> null, snapshot);
        ResourceBuildService buildService = new ResourceBuildService(List.of(), List.of(builder));

        ResourceBuildError error = assertThrows(ResourceBuildError.class, () -> buildService.buildResources(context));

        assertEquals("%s 'Orders' in chain 'Checkout' uses undefined variable 'missingBase' in its %s. "
                .formatted(component, field) + "Define the variable or update the " + field + ".", error.getMessage());
    }

    @ParameterizedTest
    @CsvSource({
        "EXTERNAL_SENDER, http-sender, HTTP Sender, URI, https://synthetic.invalid/invalid space",
        "EXTERNAL_SENDER, http-sender, HTTP Sender, URI, https://synthetic.invalid:bad-port",
        "EXTERNAL_SENDER, http-sender, HTTP Sender, URI, https://synthetic.invalid:65536",
        "EXTERNAL_SERVICE, service-call, Service Call, environment address, https://synthetic.invalid/invalid space",
        "EXTERNAL_SERVICE, service-call, Service Call, environment address, https://synthetic.invalid:bad-port",
        "EXTERNAL_SERVICE, service-call, Service Call, environment address, https://synthetic.invalid:65536"
    })
    void invalidSecuredUrlReportsTheReferenceAndOmitsTheValue(
            RouteType type, String elementType, String component, String field, String securedValue
    ) {
        Snapshot snapshot = snapshotWithEgressDestination(type, elementType, "#{payments:ordersBase}");
        Map<String, String> variables = Map.of("payments:ordersBase", securedValue);
        ResourceBuildContext<List<Snapshot>> context = contextWithSnapshots(variables::get, snapshot);
        ResourceBuildService buildService = new ResourceBuildService(List.of(), List.of(builder));

        ResourceBuildError error = assertThrows(ResourceBuildError.class, () -> buildService.buildResources(context));

        assertAll(
                () -> assertEquals("Invalid HTTP or HTTPS destination for %s 'Orders' in chain 'Checkout' (%s). "
                        .formatted(component, field)
                        + "Check the " + field + " and the values of these variables (payments:ordersBase).",
                        error.getMessage()),
                () -> assertNull(error.getCause()));
    }

    @Test
    void variableStoreFailureReportsTheReferenceAndOmitsTheStoreError() {
        Snapshot snapshot = snapshotWithEgressDestination(RouteType.EXTERNAL_SENDER, "http-sender",
                "#{payments:ordersBase}");
        ResourceBuildContext<List<Snapshot>> context = contextWithSnapshots(name -> {
            throw new IllegalStateException("Synthetic variable-store response");
        }, snapshot);
        ResourceBuildService buildService = new ResourceBuildService(List.of(), List.of(builder));

        ResourceBuildError error = assertThrows(ResourceBuildError.class, () -> buildService.buildResources(context));

        assertAll(
                () -> assertEquals("Could not read variable 'payments:ordersBase' for HTTP Sender 'Orders' "
                        + "in chain 'Checkout' (URI). Check that the variable store is available and the catalog can read it.",
                        error.getMessage()),
                () -> assertNull(error.getCause()));
    }

    private Snapshot snapshotWithEgressDestination(RouteType type, String elementType, String destination) {
        Snapshot snapshot = snapshot("snap-1");
        Chain chain = mock(Chain.class);
        when(chain.getName()).thenReturn("Checkout");
        when(snapshot.getChain()).thenReturn(chain);
        Element element = mock(Element.class);
        when(element.getOriginalId()).thenReturn(Optional.of("elem-a"));
        when(element.getType()).thenReturn(elementType);
        when(element.getName()).thenReturn("Orders");
        when(snapshot.getElements()).thenReturn(List.of(element));
        when(routesGetterService.getRoutes(eq(snapshot), any())).thenReturn(List.of(
                Route.builder().path(destination).gatewayPrefix("/" + elementType + "/elem-a/hash")
                        .variableName("route-elem-a").type(type).build()));
        return snapshot;
    }

    private JsonNode httpRouteRules(String yaml) throws Exception {
        return new YAMLMapper().readValues(new YAMLFactory().createParser(yaml), JsonNode.class)
                .readAll().stream()
                .filter(document -> "HTTPRoute".equals(document.path("kind").asText()))
                .findFirst()
                .orElseThrow()
                .at("/spec/rules");
    }

    private void assertEgressRule(JsonNode rule, String gatewayPrefix, String host, int port, String rewritePath) {
        assertAll(gatewayPrefix,
                () -> assertEquals(1, rule.path("matches").size()),
                () -> assertEquals(gatewayPrefix, rule.at("/matches/0/path/value").asText()),
                () -> assertEquals(1, rule.path("filters").size()),
                () -> assertEquals(host, rule.at("/filters/0/urlRewrite/hostname").asText()),
                () -> assertEquals(rewritePath, rule.at("/filters/0/urlRewrite/path/replacePrefixMatch").asText()),
                () -> assertEquals(1, rule.path("backendRefs").size()),
                () -> assertEquals("Hostname", rule.at("/backendRefs/0/kind").asText()),
                () -> assertEquals(host, rule.at("/backendRefs/0/name").asText()),
                () -> assertEquals(port, rule.at("/backendRefs/0/port").asInt()));
    }

    @Test
    void buildOmitsDestinationRuleForAnHttpRoute() throws Exception {
        when(routesGetterService.getRoutes(any(), any())).thenReturn(List.of(
                Route.builder().path("http://backend:9090").gatewayPrefix("/http-sender/elem-a/hash")
                        .type(RouteType.EXTERNAL_SENDER).build()));

        String result = builder.build(contextWithSnapshot("snap-1"));

        assertTrue(result.contains("kind: ServiceEntry"));
        assertFalse(result.contains("kind: DestinationRule"));
    }

    @Test
    void buildEmitsOneServiceEntryForTwoRoutesSharingAHost() throws Exception {
        when(routesGetterService.getRoutes(any(), any())).thenReturn(List.of(
                Route.builder().path("https://api.example.com/a").gatewayPrefix("/system/elem-a")
                        .type(RouteType.EXTERNAL_SERVICE).build(),
                Route.builder().path("https://api.example.com/b").gatewayPrefix("/system/elem-b")
                        .type(RouteType.EXTERNAL_SERVICE).build()));

        String result = builder.build(contextWithSnapshot("snap-1"));

        assertEqualsOccurrences(1, "kind: ServiceEntry", result);
    }

    // Two ports on one host within a single build. The ServiceEntry is named after the host alone,
    // so both ports have to land in the same document: two documents under one metadata.name would
    // apply in sequence and leave only the last port in the cluster.
    @Test
    void buildFoldsEveryPortOnAHostIntoOneServiceEntry() throws Exception {
        when(routesGetterService.getRoutes(any(), any())).thenReturn(List.of(
                Route.builder().path("https://api.example.com:443/a").gatewayPrefix("/system/elem-a")
                        .type(RouteType.EXTERNAL_SERVICE).build(),
                Route.builder().path("https://api.example.com:9443/b").gatewayPrefix("/system/elem-b")
                        .type(RouteType.EXTERNAL_SERVICE).build()));

        String result = builder.build(contextWithSnapshot("snap-1"));

        assertEqualsOccurrences(1, "kind: ServiceEntry", result);
        assertTrue(result.contains("number: 443"));
        assertTrue(result.contains("number: 9443"));
        assertTrue(result.contains("name: https-443"));
        assertTrue(result.contains("name: https-9443"));
    }

    @Test
    void buildMergesANewPortIntoAnExistingServiceEntryForTheSameHost() throws Exception {
        when(routesGetterService.getRoutes(any(), any())).thenReturn(List.of(
                Route.builder().path("https://api.example.com:9443/v2").gatewayPrefix("/system/elem-b")
                        .type(RouteType.EXTERNAL_SERVICE).build()));

        ResourceBuildContext<List<Snapshot>> context = contextWithSnapshot("snap-1");
        String hostResourceName = EgressTarget.parse("https://api.example.com").hostResourceName();
        context.getBuildCache().put(
                EgressRouteResourceBuilder.serviceEntryCacheKey(hostResourceName),
                existingServiceEntrySpec(port(8443, "https", "HTTPS")));

        String result = builder.build(context);

        assertTrue(result.contains("number: 8443"));
        assertTrue(result.contains("number: 9443"));
    }

    @Test
    void buildGivesEveryPortOnAHostItsOwnNameSoIstioAcceptsTheServiceEntry() throws Exception {
        when(routesGetterService.getRoutes(any(), any())).thenReturn(List.of(
                Route.builder().path("https://api.example.com:9443/v2").gatewayPrefix("/system/elem-b")
                        .type(RouteType.EXTERNAL_SERVICE).build()));

        ResourceBuildContext<List<Snapshot>> context = contextWithSnapshot("snap-1");
        String hostResourceName = EgressTarget.parse("https://api.example.com").hostResourceName();
        context.getBuildCache().put(
                EgressRouteResourceBuilder.serviceEntryCacheKey(hostResourceName),
                existingServiceEntrySpec(port(443, "https-443", "HTTPS")));

        String result = builder.build(context);

        assertTrue(result.contains("name: https-443"));
        assertTrue(result.contains("name: https-9443"));
    }

    @Test
    void buildReplacesAnExistingPortWithTheSameNumberInsteadOfDuplicating() throws Exception {
        when(routesGetterService.getRoutes(any(), any())).thenReturn(List.of(
                Route.builder().path("https://api.example.com/v2").gatewayPrefix("/system/elem-a")
                        .type(RouteType.EXTERNAL_SERVICE).build()));

        ResourceBuildContext<List<Snapshot>> context = contextWithSnapshot("snap-1");
        String hostResourceName = EgressTarget.parse("https://api.example.com").hostResourceName();
        context.getBuildCache().put(
                EgressRouteResourceBuilder.serviceEntryCacheKey(hostResourceName),
                existingServiceEntrySpec(port(443, "https", "HTTPS")));

        String result = builder.build(context);

        // The DestinationRule this https route also gets has its own "number: 443" under
        // portLevelSettings, so scope the count to the ServiceEntry document alone.
        String serviceEntrySection = result.substring(result.indexOf("kind: ServiceEntry"));
        int destinationRuleIndex = serviceEntrySection.indexOf("kind: DestinationRule");
        if (destinationRuleIndex != -1) {
            serviceEntrySection = serviceEntrySection.substring(0, destinationRuleIndex);
        }
        assertEqualsOccurrences(1, "number: 443", serviceEntrySection);
    }

    @Test
    void buildMergesANewPortLevelSettingIntoAnExistingDestinationRuleForTheSameHost() throws Exception {
        when(routesGetterService.getRoutes(any(), any())).thenReturn(List.of(
                Route.builder().path("https://api.example.com:9443/v2").gatewayPrefix("/system/elem-b")
                        .type(RouteType.EXTERNAL_SERVICE).build()));

        ResourceBuildContext<List<Snapshot>> context = contextWithSnapshot("snap-1");
        String hostResourceName = EgressTarget.parse("https://api.example.com").hostResourceName();
        context.getBuildCache().put(
                EgressRouteResourceBuilder.destinationRuleCacheKey(hostResourceName),
                existingDestinationRuleSpec(portLevelSetting(8443)));

        String result = builder.build(context);

        assertTrue(result.contains("number: 8443"));
        assertTrue(result.contains("number: 9443"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void buildPreservesDestinationRuleFieldsItDoesNotManage() throws Exception {
        when(routesGetterService.getRoutes(any(), any())).thenReturn(List.of(
                Route.builder().path("https://api.example.com:9443/v2").gatewayPrefix("/system/elem-b")
                        .type(RouteType.EXTERNAL_SERVICE).build()));

        ResourceBuildContext<List<Snapshot>> context = contextWithSnapshot("snap-1");
        String hostResourceName = EgressTarget.parse("https://api.example.com").hostResourceName();
        Map<String, Object> existingSpec = existingDestinationRuleSpec(portLevelSetting(8443));
        Map<String, Object> trafficPolicy =
                new LinkedHashMap<>((Map<String, Object>) existingSpec.get("trafficPolicy"));
        trafficPolicy.put("tls", Map.of("mode", "MUTUAL", "credentialName", "operator-client-cert"));
        trafficPolicy.put("connectionPool", Map.of("http", Map.of("http2MaxRequests", 200)));
        existingSpec.put("trafficPolicy", trafficPolicy);
        existingSpec.put("exportTo", List.of("."));
        existingSpec.put("subsets", List.of(Map.of("name", "operator-subset")));
        context.getBuildCache().put(
                EgressRouteResourceBuilder.destinationRuleCacheKey(hostResourceName), existingSpec);

        String result = builder.build(context);

        assertTrue(result.contains("credentialName: operator-client-cert"));
        assertTrue(result.contains("http2MaxRequests: 200"));
        assertTrue(result.contains("name: operator-subset"));
        assertTrue(result.contains("exportTo:"));
        // The managed list is replaced, not appended to: merging into a copy that already holds
        // the seeded 8443 setting must not carry it twice.
        assertEqualsOccurrences(1, "number: 8443", result);
        assertTrue(result.contains("number: 9443"));
    }

    @Test
    void buildPreservesServiceEntryFieldsItDoesNotManage() throws Exception {
        when(routesGetterService.getRoutes(any(), any())).thenReturn(List.of(
                Route.builder().path("http://api.example.com:9080/v2").gatewayPrefix("/system/elem-b")
                        .type(RouteType.EXTERNAL_SERVICE).build()));

        ResourceBuildContext<List<Snapshot>> context = contextWithSnapshot("snap-1");
        String hostResourceName = EgressTarget.parse("http://api.example.com").hostResourceName();
        Map<String, Object> existingSpec = existingServiceEntrySpec(port(8080, "http-8080", "HTTP"));
        existingSpec.put("exportTo", List.of("."));
        existingSpec.put("workloadSelector", Map.of("labels", Map.of("app", "operator-owned")));
        context.getBuildCache().put(
                EgressRouteResourceBuilder.serviceEntryCacheKey(hostResourceName), existingSpec);

        String result = builder.build(context);

        assertTrue(result.contains("workloadSelector:"));
        assertTrue(result.contains("app: operator-owned"));
        assertTrue(result.contains("exportTo:"));
        // hosts is replaced, not appended to, so the host is listed once.
        assertEqualsOccurrences(1, "- api.example.com", result);
        assertEqualsOccurrences(1, "number: 8080", result);
        assertTrue(result.contains("number: 9080"));
    }

    // The catalog seeds the spec as Gson read it, so an existing port arrived as 80.0 and was
    // written back that way, and the ServiceEntry CRD refused the whole document.
    @Test
    void buildWritesAnExistingPortSeededAsADoubleBackAsAnInteger() throws Exception {
        when(routesGetterService.getRoutes(any(), any())).thenReturn(List.of(
                Route.builder().path("https://api.example.com/v2").gatewayPrefix("/system/elem-b")
                        .type(RouteType.EXTERNAL_SERVICE).build()));

        ResourceBuildContext<List<Snapshot>> context = contextWithSnapshot("snap-1");
        String hostResourceName = EgressTarget.parse("https://api.example.com").hostResourceName();
        context.getBuildCache().put(EgressRouteResourceBuilder.serviceEntryCacheKey(hostResourceName),
                existingServiceEntrySpec(Map.of("number", 80.0, "name", "http-80", "protocol", "HTTP")));

        String result = builder.build(context);

        assertEqualsOccurrences(1, "number: 80", result);
        assertFalse(result.contains("80.0"));
        assertTrue(result.contains("number: 443"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void buildFoldsANewTlsSettingIntoTheExistingEntryForTheSamePort() throws Exception {
        when(routesGetterService.getRoutes(any(), any())).thenReturn(List.of(
                Route.builder().path("https://api.example.com/v2").gatewayPrefix("/system/elem-a")
                        .type(RouteType.EXTERNAL_SERVICE).build()));

        ResourceBuildContext<List<Snapshot>> context = contextWithSnapshot("snap-1");
        String hostResourceName = EgressTarget.parse("https://api.example.com").hostResourceName();
        // Port 443 is the port the route above targets, so this entry collides with the generated one.
        Map<String, Object> collidingEntry = new LinkedHashMap<>();
        collidingEntry.put("port", Map.of("number", 443));
        collidingEntry.put("tls", new LinkedHashMap<>(Map.of(
                "mode", "MUTUAL",
                "credentialName", "operator-client-cert",
                "subjectAltNames", List.of("spiffe://api.example.com"))));
        collidingEntry.put("connectionPool", Map.of("tcp", Map.of("maxConnections", 50)));
        context.getBuildCache().put(
                EgressRouteResourceBuilder.destinationRuleCacheKey(hostResourceName),
                existingDestinationRuleSpec(collidingEntry));

        String result = builder.build(context);
        String destinationRule = destinationRuleSection(result);

        assertTrue(destinationRule.contains("credentialName: operator-client-cert"));
        assertTrue(destinationRule.contains("spiffe://api.example.com"));
        assertTrue(destinationRule.contains("maxConnections: 50"));
        // tls.mode is seeded on creation and left alone afterwards, so the operator's choice stands.
        assertTrue(destinationRule.contains("mode: MUTUAL"));
        assertFalse(destinationRule.contains("mode: SIMPLE"));
        // sni stays owned by the builder, so it is rewritten on every deploy.
        assertTrue(destinationRule.contains("sni: api.example.com"));
        assertEqualsOccurrences(1, "number: 443", destinationRule);
    }

    @Test
    void buildFoldsANewPortIntoTheExistingServiceEntryPortWithTheSameNumber() throws Exception {
        when(routesGetterService.getRoutes(any(), any())).thenReturn(List.of(
                Route.builder().path("http://api.example.com:9080/v2").gatewayPrefix("/system/elem-b")
                        .type(RouteType.EXTERNAL_SERVICE).build()));

        ResourceBuildContext<List<Snapshot>> context = contextWithSnapshot("snap-1");
        String hostResourceName = EgressTarget.parse("http://api.example.com").hostResourceName();
        Map<String, Object> collidingPort = port(9080, "stale-name", "HTTP");
        collidingPort.put("targetPort", 8443);
        context.getBuildCache().put(
                EgressRouteResourceBuilder.serviceEntryCacheKey(hostResourceName),
                existingServiceEntrySpec(collidingPort));

        String result = builder.build(context);

        assertTrue(result.contains("targetPort: 8443"));
        // name is a field the builder owns, so its value replaces the stale one.
        assertTrue(result.contains("name: http-9080"));
        assertFalse(result.contains("stale-name"));
        assertEqualsOccurrences(1, "number: 9080", result);
    }

    private String destinationRuleSection(String result) {
        int index = result.indexOf("kind: DestinationRule");
        return index == -1 ? "" : result.substring(index);
    }

    @Test
    void buildKeepsAnExistingResolution() throws Exception {
        when(routesGetterService.getRoutes(any(), any())).thenReturn(List.of(
                Route.builder().path("http://api.example.com:9080/v2").gatewayPrefix("/system/elem-b")
                        .type(RouteType.EXTERNAL_SERVICE).build()));

        ResourceBuildContext<List<Snapshot>> context = contextWithSnapshot("snap-1");
        String hostResourceName = EgressTarget.parse("http://api.example.com").hostResourceName();
        Map<String, Object> existingSpec = existingServiceEntrySpec(port(8080, "http-8080", "HTTP"));
        existingSpec.put("resolution", "STATIC");
        context.getBuildCache().put(
                EgressRouteResourceBuilder.serviceEntryCacheKey(hostResourceName), existingSpec);

        String result = builder.build(context);

        assertTrue(result.contains("resolution: STATIC"));
        assertFalse(result.contains("resolution: DNS"));
    }

    @Test
    void buildSetsLocationAndResolutionWhenTheServiceEntryDoesNotExistYet() throws Exception {
        when(routesGetterService.getRoutes(any(), any())).thenReturn(List.of(
                Route.builder().path("http://api.example.com:9080/v2").gatewayPrefix("/system/elem-b")
                        .type(RouteType.EXTERNAL_SERVICE).build()));

        String result = builder.build(contextWithSnapshot("snap-1"));

        assertTrue(result.contains("location: MESH_EXTERNAL"));
        assertTrue(result.contains("resolution: DNS"));
    }

    @Test
    void buildKeepsAnExistingLocation() throws Exception {
        when(routesGetterService.getRoutes(any(), any())).thenReturn(List.of(
                Route.builder().path("http://api.example.com:9080/v2").gatewayPrefix("/system/elem-b")
                        .type(RouteType.EXTERNAL_SERVICE).build()));

        ResourceBuildContext<List<Snapshot>> context = contextWithSnapshot("snap-1");
        String hostResourceName = EgressTarget.parse("http://api.example.com").hostResourceName();
        Map<String, Object> existingSpec = existingServiceEntrySpec(port(8080, "http-8080", "HTTP"));
        existingSpec.put("location", "MESH_INTERNAL");
        context.getBuildCache().put(
                EgressRouteResourceBuilder.serviceEntryCacheKey(hostResourceName), existingSpec);

        String result = builder.build(context);

        assertTrue(result.contains("location: MESH_INTERNAL"));
        assertFalse(result.contains("location: MESH_EXTERNAL"));
    }

    @Test
    void buildRewritesADisabledTlsMode() throws Exception {
        when(routesGetterService.getRoutes(any(), any())).thenReturn(List.of(
                Route.builder().path("https://api.example.com/v2").gatewayPrefix("/system/elem-a")
                        .type(RouteType.EXTERNAL_SERVICE).build()));

        ResourceBuildContext<List<Snapshot>> context = contextWithSnapshot("snap-1");
        String hostResourceName = EgressTarget.parse("https://api.example.com").hostResourceName();
        Map<String, Object> disabledEntry = new LinkedHashMap<>();
        disabledEntry.put("port", Map.of("number", 443));
        disabledEntry.put("tls", new LinkedHashMap<>(Map.of(
                "mode", "DISABLE", "credentialName", "operator-client-cert")));
        context.getBuildCache().put(
                EgressRouteResourceBuilder.destinationRuleCacheKey(hostResourceName),
                existingDestinationRuleSpec(disabledEntry));

        String result = builder.build(context);
        String destinationRule = destinationRuleSection(result);

        // DISABLE would leave the gateway sending cleartext at an HTTPS port, so it is the one mode
        // the builder overrules.
        assertTrue(destinationRule.contains("mode: SIMPLE"));
        assertFalse(destinationRule.contains("mode: DISABLE"));
        // Overruling the mode does not cost the operator anything else on that entry.
        assertTrue(destinationRule.contains("credentialName: operator-client-cert"));
    }

    @Test
    void buildLeavesADisabledTlsModeOnAPortItDoesNotManage() throws Exception {
        when(routesGetterService.getRoutes(any(), any())).thenReturn(List.of(
                Route.builder().path("https://api.example.com:9443/v2").gatewayPrefix("/system/elem-b")
                        .type(RouteType.EXTERNAL_SERVICE).build()));

        ResourceBuildContext<List<Snapshot>> context = contextWithSnapshot("snap-1");
        String hostResourceName = EgressTarget.parse("https://api.example.com").hostResourceName();
        Map<String, Object> disabledEntry = new LinkedHashMap<>();
        disabledEntry.put("port", Map.of("number", 443));
        disabledEntry.put("tls", Map.of("mode", "DISABLE"));
        context.getBuildCache().put(
                EgressRouteResourceBuilder.destinationRuleCacheKey(hostResourceName),
                existingDestinationRuleSpec(disabledEntry));

        String result = builder.build(context);
        String destinationRule = destinationRuleSection(result);

        assertTrue(destinationRule.contains("mode: DISABLE"));
        assertTrue(destinationRule.contains("mode: SIMPLE"));
    }

    @Test
    void buildSetsTlsModeWhenTheExistingEntryHasNone() throws Exception {
        when(routesGetterService.getRoutes(any(), any())).thenReturn(List.of(
                Route.builder().path("https://api.example.com/v2").gatewayPrefix("/system/elem-a")
                        .type(RouteType.EXTERNAL_SERVICE).build()));

        ResourceBuildContext<List<Snapshot>> context = contextWithSnapshot("snap-1");
        String hostResourceName = EgressTarget.parse("https://api.example.com").hostResourceName();
        Map<String, Object> entryWithoutMode = new LinkedHashMap<>();
        entryWithoutMode.put("port", Map.of("number", 443));
        entryWithoutMode.put("tls", Map.of("credentialName", "operator-client-cert"));
        context.getBuildCache().put(
                EgressRouteResourceBuilder.destinationRuleCacheKey(hostResourceName),
                existingDestinationRuleSpec(entryWithoutMode));

        String result = builder.build(context);
        String destinationRule = destinationRuleSection(result);

        assertTrue(destinationRule.contains("mode: SIMPLE"));
        assertTrue(destinationRule.contains("credentialName: operator-client-cert"));
    }

    @Test
    void buildOmitsHostResourcesWhenTheyAreDisabled() throws Exception {
        org.springframework.test.util.ReflectionTestUtils.setField(builder, "hostResourcesEnabled", false);
        when(routesGetterService.getRoutes(any(), any())).thenReturn(List.of(
                Route.builder().path("https://api.example.com/v2").gatewayPrefix("/system/elem-a")
                        .type(RouteType.EXTERNAL_SERVICE).build()));

        String result = builder.build(contextWithSnapshot("snap-1"));

        assertFalse(result.contains("kind: ServiceEntry"));
        assertFalse(result.contains("kind: DestinationRule"));
        // The egress HTTPRoute is still generated; only the Istio host resources are left to
        // whoever owns them when the flag is off.
        assertTrue(result.contains("kind: HTTPRoute"));
        assertTrue(result.contains("value: /system/elem-a"));
    }

    private Map<String, Object> port(int number, String name, String protocol) {
        Map<String, Object> port = new LinkedHashMap<>();
        port.put("number", number);
        port.put("name", name);
        port.put("protocol", protocol);
        return port;
    }

    private Map<String, Object> portLevelSetting(int number) {
        Map<String, Object> portLevelSetting = new LinkedHashMap<>();
        portLevelSetting.put("port", Map.of("number", number));
        portLevelSetting.put("tls", Map.of("mode", "SIMPLE", "sni", "api.example.com"));
        return portLevelSetting;
    }

    private Map<String, Object> existingServiceEntrySpec(Map<String, Object> existingPort) {
        Map<String, Object> spec = new LinkedHashMap<>();
        spec.put("hosts", List.of("api.example.com"));
        spec.put("location", "MESH_EXTERNAL");
        spec.put("resolution", "DNS");
        spec.put("ports", List.of(existingPort));
        return spec;
    }

    private Map<String, Object> existingDestinationRuleSpec(Map<String, Object> existingPortLevelSetting) {
        Map<String, Object> spec = new LinkedHashMap<>();
        spec.put("host", "api.example.com");
        spec.put("trafficPolicy", Map.of("portLevelSettings", List.of(existingPortLevelSetting)));
        return spec;
    }

    private void assertEqualsOccurrences(int expected, String needle, String haystack) {
        int count = 0;
        int index = 0;
        while ((index = haystack.indexOf(needle, index)) != -1) {
            count++;
            index += needle.length();
        }
        org.junit.jupiter.api.Assertions.assertEquals(expected, count);
    }
}
