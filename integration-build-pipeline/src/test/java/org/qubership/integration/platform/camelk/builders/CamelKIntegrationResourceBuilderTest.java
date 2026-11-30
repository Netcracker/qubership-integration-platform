package org.qubership.integration.platform.camelk.builders;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.dataformat.yaml.YAMLMapper;
import com.github.jknack.handlebars.EscapingStrategy;
import com.github.jknack.handlebars.Handlebars;
import com.github.jknack.handlebars.io.ClassPathTemplateLoader;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.qubership.integration.platform.camelk.integrations.configuration.SourceDefinition;
import org.qubership.integration.platform.camelk.locations.SourceMountPointGetter;
import org.qubership.integration.platform.camelk.model.BuildInfo;
import org.qubership.integration.platform.camelk.model.ResourceBuildContext;
import org.qubership.integration.platform.camelk.model.options.ContainerOptions;
import org.qubership.integration.platform.camelk.model.options.JvmOptions;
import org.qubership.integration.platform.camelk.model.options.Limits;
import org.qubership.integration.platform.camelk.model.options.ResourceBuildOptions;
import org.qubership.integration.platform.camelk.naming.NamingStrategy;
import org.qubership.integration.platform.camelk.naming.validation.K8sNameValidator;
import org.qubership.integration.platform.camelk.sources.IntegrationServiceCatalog;
import org.qubership.integration.platform.chain.model.Snapshot;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class CamelKIntegrationResourceBuilderTest {

    private final YAMLMapper yaml = new YAMLMapper();
    private CamelKIntegrationResourceBuilder builder;

    @BeforeEach
    void setUp() {
        // Same Handlebars setup as HandlebarConfiguration.customResourceTemplates(); prettyPrint shapes the YAML.
        Handlebars handlebars = new Handlebars()
                .with(new ClassPathTemplateLoader("/cr/templates", ".hbs"))
                .with(EscapingStrategy.NOOP);
        handlebars.prettyPrint(true);

        NamingStrategy<ResourceBuildContext<List<Snapshot>>> name = ctx -> "my-domain-v1-integration";
        NamingStrategy<ResourceBuildContext<Snapshot>> sourceName = ctx -> "my-domain-v1-source";

        SourceMountPointGetter sourceMountPointGetter = mock(SourceMountPointGetter.class);
        when(sourceMountPointGetter.apply(any())).thenReturn("/etc/camel/sources/chain.xml");

        SourceDefinitionBuilder sourceDefinitionBuilder = mock(SourceDefinitionBuilder.class);
        when(sourceDefinitionBuilder.build(any())).thenReturn(SourceDefinition.builder()
                .id("chain-id")
                .name("chain")
                .language("xml")
                .location("/etc/camel/sources/chain.xml")
                .build());

        builder = new CamelKIntegrationResourceBuilder(
                handlebars, name, name, name, sourceName,
                sourceMountPointGetter, sourceDefinitionBuilder, new K8sNameValidator());
        ReflectionTestUtils.setField(builder, "domainLabel", "my-domain-label");
        ReflectionTestUtils.setField(builder, "bgVersionLabel", "bg-version");
        ReflectionTestUtils.setField(builder, "bgVersion", "v1");
    }

    @Test
    void jvmTraitIsOmittedWhenNoJarOrOptionsAreSet() throws Exception {
        JsonNode traits = traitsOf(baseOptions().jvm(new JvmOptions()).build());

        assertFalse(traits.has("jvm"));
    }

    @Test
    void jvmTraitCarriesJarWithoutOptions() throws Exception {
        JsonNode jvm = traitsOf(baseOptions().jvm(new JvmOptions("/app/lib.jar", null)).build()).get("jvm");

        assertEquals("/app/lib.jar", jvm.get("jar").asText());
        assertFalse(jvm.has("options"));
    }

    @Test
    void jvmTraitCarriesOptionsWithoutJar() throws Exception {
        JsonNode jvm = traitsOf(baseOptions()
                .jvm(new JvmOptions(null, List.of("-XX:+UseContainerSupport")))
                .build()).get("jvm");

        assertFalse(jvm.has("jar"));
        assertEquals("-XX:+UseContainerSupport", jvm.get("options").get(0).asText());
    }

    @Test
    void containerResourcesAreRenderedAsStrings() throws Exception {
        ContainerOptions container = ContainerOptions.builder()
                .limit(Limits.builder().cpu("2").memory("2079Mi").build())
                .request(Limits.builder().cpu("100m").memory("512").build())
                .build();

        JsonNode traits = traitsOf(baseOptions().container(container).build()).get("container");

        assertEquals("2", traits.get("limitCPU").asText());
        assertEquals("2079Mi", traits.get("limitMemory").asText());
        assertEquals("100m", traits.get("requestCPU").asText());
        assertEquals("512", traits.get("requestMemory").asText());
        assertTrue(traits.get("limitCPU").isTextual(), "limitCPU must be a string, not a YAML number");
        assertTrue(traits.get("limitMemory").isTextual(), "limitMemory must be a string, not a YAML number");
        assertTrue(traits.get("requestCPU").isTextual(), "requestCPU must be a string, not a YAML number");
        assertTrue(traits.get("requestMemory").isTextual(), "requestMemory must be a string, not a YAML number");
    }

    private static ResourceBuildOptions.ResourceBuildOptionsBuilder baseOptions() {
        return ResourceBuildOptions.builder()
                .name("my-domain")
                .serviceAccount("my-service-account");
    }

    private JsonNode traitsOf(ResourceBuildOptions options) throws Exception {
        ResourceBuildContext<List<Snapshot>> context = ResourceBuildContext.create(
                BuildInfo.builder().options(options).build(),
                mock(IntegrationServiceCatalog.class)
        ).updateTo(List.of(mock(Snapshot.class)));

        return yaml.readTree(builder.build(context)).get("spec").get("traits");
    }
}
