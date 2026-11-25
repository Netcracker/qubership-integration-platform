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
import org.qubership.integration.platform.camelk.model.options.JvmOptions;
import org.qubership.integration.platform.camelk.model.options.ResourceBuildOptions;
import org.qubership.integration.platform.camelk.naming.NamingStrategy;
import org.qubership.integration.platform.camelk.naming.validation.K8sNameValidator;
import org.qubership.integration.platform.camelk.sources.IntegrationServiceCatalog;
import org.qubership.integration.platform.chain.model.Snapshot;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
        JsonNode traits = traitsOf(new JvmOptions());

        assertFalse(traits.has("jvm"));
    }

    @Test
    void jvmTraitCarriesJarWithoutOptions() throws Exception {
        JsonNode jvm = traitsOf(new JvmOptions("/app/lib.jar", null)).get("jvm");

        assertEquals("/app/lib.jar", jvm.get("jar").asText());
        assertFalse(jvm.has("options"));
    }

    @Test
    void jvmTraitCarriesOptionsWithoutJar() throws Exception {
        JsonNode jvm = traitsOf(new JvmOptions(null, List.of("-XX:+UseContainerSupport"))).get("jvm");

        assertFalse(jvm.has("jar"));
        assertEquals("-XX:+UseContainerSupport", jvm.get("options").get(0).asText());
    }

    private JsonNode traitsOf(JvmOptions jvm) throws Exception {
        ResourceBuildOptions options = ResourceBuildOptions.builder()
                .name("my-domain")
                .serviceAccount("my-service-account")
                .jvm(jvm)
                .build();
        ResourceBuildContext<List<Snapshot>> context = ResourceBuildContext.create(
                BuildInfo.builder().options(options).build(),
                mock(IntegrationServiceCatalog.class)
        ).updateTo(List.of(mock(Snapshot.class)));

        return yaml.readTree(builder.build(context)).get("spec").get("traits");
    }
}
