package org.qubership.integration.platform.runtime.catalog.service.domains;

import org.junit.jupiter.api.Test;
import org.qubership.integration.platform.runtime.catalog.kubernetes.KubeOperator;
import org.qubership.integration.platform.runtime.catalog.util.EngineDomainUtils;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.io.ClassPathResource;

import java.io.IOException;
import java.io.UncheckedIOException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class DomainSourceDeploymentPropertiesTest {
    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withInitializer(DomainSourceDeploymentPropertiesTest::loadApplicationYaml)
            .withBean(KubeOperator.class, () -> mock(KubeOperator.class))
            .withBean(EngineDomainUtils.class, () -> mock(EngineDomainUtils.class))
            .withUserConfiguration(ClassicDomainSource.class, MicroDomainSource.class);

    private static void loadApplicationYaml(ConfigurableApplicationContext context) {
        try {
            new YamlPropertySourceLoader().load("application", new ClassPathResource("application.yml"))
                    .forEach(propertySource -> context.getEnvironment().getPropertySources().addLast(propertySource));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Test
    void defaultEnvironmentEnablesBothDomainSources() {
        contextRunner.run(context -> {
            assertThat(context).hasSingleBean(ClassicDomainSource.class);
            assertThat(context).hasSingleBean(MicroDomainSource.class);
        });
    }

    @Test
    void classicDeploymentVariableDisablesOnlyClassicDomainSource() {
        contextRunner.withPropertyValues("CIP_CLASSIC_DEPLOY_ENABLED=false").run(context -> {
            assertThat(context).doesNotHaveBean(ClassicDomainSource.class);
            assertThat(context).hasSingleBean(MicroDomainSource.class);
        });
    }

    @Test
    void microDeploymentVariableDisablesOnlyMicroDomainSource() {
        contextRunner.withPropertyValues("CIP_MICRO_DEPLOY_ENABLED=false").run(context -> {
            assertThat(context).hasSingleBean(ClassicDomainSource.class);
            assertThat(context).doesNotHaveBean(MicroDomainSource.class);
        });
    }
}
