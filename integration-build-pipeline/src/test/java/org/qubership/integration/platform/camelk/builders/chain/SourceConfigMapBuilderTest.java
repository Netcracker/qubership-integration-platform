package org.qubership.integration.platform.camelk.builders.chain;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.dataformat.yaml.YAMLMapper;
import org.codehaus.stax2.XMLStreamWriter2;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.qubership.integration.platform.camelk.model.BuildInfo;
import org.qubership.integration.platform.camelk.model.ResourceBuildContext;
import org.qubership.integration.platform.camelk.model.options.ResourceBuildOptions;
import org.qubership.integration.platform.camelk.model.routes.Route;
import org.qubership.integration.platform.camelk.model.routes.RouteType;
import org.qubership.integration.platform.camelk.naming.validation.K8sNameValidator;
import org.qubership.integration.platform.camelk.services.RoutesGetterService;
import org.qubership.integration.platform.camelk.sources.IntegrationServiceCatalog;
import org.qubership.integration.platform.camelk.sources.IntegrationSourceBuilderFactory;
import org.qubership.integration.platform.camelk.sources.PlaceholdersSubstitutionService;
import org.qubership.integration.platform.camelk.sources.builders.xml.XmlIntegrationSourceBuilder;
import org.qubership.integration.platform.camelk.sources.builders.xml.beans.ElementBeansBuilderFactory;
import org.qubership.integration.platform.camelk.sources.builders.xml.beans.builders.chain.RouteInfoBeansBuilder;
import org.qubership.integration.platform.chain.model.Chain;
import org.qubership.integration.platform.chain.model.Snapshot;
import org.qubership.integration.platform.io.writers.camel.xml.ChainRouteBuilder;
import org.qubership.integration.platform.io.writers.camel.xml.XmlBuilder;
import org.xmlunit.builder.Input;
import org.xmlunit.xpath.JAXPXPathEngine;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SourceConfigMapBuilderTest {
    private static final String EGRESS_ADDRESS = "http://egress-gateway:8080";
    private static final String GATEWAY_PREFIX = "/system/elem-a";
    private static final String SERVICE_VARIABLE = "route-elem-a";
    private static final String ENVIRONMENT_ADDRESS = "#{orders:address}";
    private static final String CALL_URI = EGRESS_ADDRESS + "%%{" + SERVICE_VARIABLE + "}/orders";

    private final YAMLMapper yamlMapper = new YAMLMapper();
    private final JAXPXPathEngine xpath = new JAXPXPathEngine();
    private final IntegrationServiceCatalog catalog = mock(IntegrationServiceCatalog.class);
    private final Snapshot snapshot = mock(Snapshot.class);
    private final RoutesGetterService routes = mock(RoutesGetterService.class);
    private final AtomicInteger port = new AtomicInteger(8080);

    @BeforeEach
    void setUp() {
        Chain chain = mock(Chain.class);
        when(chain.getId()).thenReturn("chain-a");
        when(snapshot.getChain()).thenReturn(chain);
        when(snapshot.getId()).thenReturn("snap-a");
        when(routes.getRoutes(snapshot, catalog)).thenReturn(List.of(Route.builder()
                .type(RouteType.EXTERNAL_SERVICE)
                .path(ENVIRONMENT_ADDRESS)
                .variableName(SERVICE_VARIABLE)
                .gatewayPrefix(GATEWAY_PREFIX)
                .build()));
    }

    @Test
    void httpRouteAndSourceUseTheSameDestinationForEachBuild() throws Exception {
        var egress = new EgressRouteResourceBuilder(yamlMapper, routes, context -> "egress-route", new K8sNameValidator());
        egress.egressGatewayName = "egress-gateway";
        egress.domainLabel = "cip.domain";
        egress.bgVersionLabel = "cip.bg-version";
        egress.bgVersion = "v1";
        var source = sourceBuilder(Optional.of(egress));
        var initialBuild = buildContext();

        String initialSource = sourceXml(source, initialBuild);
        port.set(8081);
        JsonNode initialRoute = egressRule(egress, initialBuild);

        var redeploy = buildContext();
        JsonNode updatedRoute = egressRule(egress, redeploy);
        String updatedSource = sourceXml(source, redeploy);

        String initialPrefix = matchPrefix(initialRoute);
        String updatedPrefix = matchPrefix(updatedRoute);
        assertAll(
                () -> assertEquals(8080, initialRoute.at("/backendRefs/0/port").asInt()),
                () -> assertEquals(8081, updatedRoute.at("/backendRefs/0/port").asInt()),
                () -> assertEquals("orders.invalid", initialRoute.at("/backendRefs/0/name").asText()),
                () -> assertEquals("orders.invalid", updatedRoute.at("/backendRefs/0/name").asText()),
                () -> assertNotEquals(initialPrefix, updatedPrefix),
                () -> assertEquals(EGRESS_ADDRESS + initialPrefix + "/orders", callUri(initialSource)),
                () -> assertEquals(EGRESS_ADDRESS + updatedPrefix + "/orders", callUri(updatedSource)),
                () -> assertEquals("0", xpath.evaluate("count(//*[local-name()='bean'])", Input.fromString(initialSource).build()))
        );
    }

    @Test
    void preservesRouteRegistrationMetadataWhenTheEngineManagesEgress() throws Exception {
        String source = sourceXml(sourceBuilder(Optional.empty()), buildContext());

        assertAll(
                () -> assertEquals(CALL_URI, callUri(source)),
                () -> assertEquals(ENVIRONMENT_ADDRESS, registrationProperty(source, "path")),
                () -> assertEquals(GATEWAY_PREFIX, registrationProperty(source, "gatewayPrefix")),
                () -> assertEquals(SERVICE_VARIABLE, registrationProperty(source, "variableName")),
                () -> assertEquals("EXTERNAL_SERVICE", registrationProperty(source, "type"))
        );
    }

    private ResourceBuildContext<List<Snapshot>> buildContext() {
        return ResourceBuildContext.create(BuildInfo.builder()
                        .options(ResourceBuildOptions.builder().name("my-domain").build())
                        .build(), catalog, name -> "http://orders.invalid:" + port.get())
                .updateTo(List.of(snapshot));
    }

    private SourceConfigMapBuilder sourceBuilder(Optional<EgressRouteResourceBuilder> egress) throws Exception {
        XmlBuilder xmlBuilder = mock(XmlBuilder.class);
        doAnswer(invocation -> {
            XMLStreamWriter2 writer = invocation.getArgument(0);
            writer.writeEmptyElement("to");
            writer.writeAttribute("uri", CALL_URI);
            return null;
        }).when(xmlBuilder).buildRoutesContent(any(), anyList());
        var xmlSource = new XmlIntegrationSourceBuilder(mock(ChainRouteBuilder.class), xmlBuilder,
                List.of(new RouteInfoBeansBuilder(routes)), mock(ElementBeansBuilderFactory.class));
        var factory = new IntegrationSourceBuilderFactory(new PlaceholdersSubstitutionService(), List.of(xmlSource));
        var source = new SourceConfigMapBuilder(egress, yamlMapper, factory, context -> "source-config",
                context -> "integration", new K8sNameValidator());
        source.domainLabel = "cip.domain";
        source.bgVersionLabel = "cip.bg-version";
        source.bgVersion = "v1";
        return source;
    }

    private String sourceXml(SourceConfigMapBuilder source, ResourceBuildContext<List<Snapshot>> context) throws Exception {
        return yamlMapper.readTree(source.build(context.updateTo(snapshot))).at("/data/content").asText();
    }

    private JsonNode egressRule(EgressRouteResourceBuilder egress, ResourceBuildContext<List<Snapshot>> context) throws Exception {
        return yamlMapper.readTree(egress.build(context)).at("/spec/rules/0");
    }

    private String matchPrefix(JsonNode rule) {
        return rule.at("/matches/0/path/value").asText();
    }

    private String callUri(String source) {
        return xpath.evaluate("//*[local-name()='to']/@uri", Input.fromString(source).build());
    }

    private String registrationProperty(String source, String property) {
        String expression = "//*[local-name()='property'][@key='%s']/@value".formatted(property);
        return xpath.evaluate(expression, Input.fromString(source).build());
    }
}
