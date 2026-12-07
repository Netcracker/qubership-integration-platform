package org.qubership.integration.platform.engine.service.groovy;

import groovy.lang.GroovyShell;
import org.apache.camel.impl.DefaultCamelContext;
import org.apache.camel.model.RouteDefinition;
import org.apache.camel.model.ScriptDefinition;
import org.apache.camel.model.language.GroovyExpression;
import org.apache.camel.support.ResourceHelper;
import org.junit.jupiter.api.Test;
import org.qubership.integration.platform.engine.camel.dsl.notification.SourceProcessingNotifier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class GroovyScriptCompilationServiceIntegrationTest {

    @Test
    void shouldDeployWhitespaceOnlyScriptAndPreserveBody() throws Exception {
        CustomGroovyShellFactory groovyShellFactory = mock(CustomGroovyShellFactory.class);
        when(groovyShellFactory.createGroovyShell(null)).thenReturn(new GroovyShell());
        GroovyLanguageWithResettableCache groovyLanguage = new GroovyLanguageWithResettableCache();
        GroovyScriptCompilationService service = new GroovyScriptCompilationService();
        service.groovyShellFactory = groovyShellFactory;
        service.groovyLanguage = groovyLanguage;
        service.sourceProcessingNotifier = mock(SourceProcessingNotifier.class);

        try (DefaultCamelContext context = new DefaultCamelContext()) {
            context.getRegistry().bind("groovy", groovyLanguage);
            RouteDefinition route = new RouteDefinition();
            route.setResource(ResourceHelper.fromString("file:/routes/empty-script.xml", ""));
            route.from("direct:empty-script");
            route.getOutputs().add(new ScriptDefinition(new GroovyExpression("   ")));
            context.addRouteDefinition(route);

            service.compileRoutes(context);
            context.start();

            assertEquals("body", context.createProducerTemplate().requestBody("direct:empty-script", "body"));
        }
    }
}
