package org.qubership.integration.platform.engine.camel;

import org.apache.camel.NamedNode;
import org.apache.camel.Processor;
import org.apache.camel.Route;
import org.apache.camel.model.CircuitBreakerDefinition;
import org.apache.camel.spi.ProcessorFactory;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.qubership.integration.platform.engine.testutils.DisplayNameUtils;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayNameGeneration(DisplayNameUtils.ReplaceCamelCase.class)
class CustomCircuitBreakerProcessorFactoryTest {

    @Mock
    private ProcessorFactory delegate;

    @Mock
    private ProcessorFactory customFactory;

    @Mock
    private Route route;

    @Test
    void shouldUseQipFactoryForCircuitBreakerDefinitions() throws Exception {
        CircuitBreakerDefinition definition = new CircuitBreakerDefinition();
        Processor customProcessor = mock(Processor.class);
        CustomCircuitBreakerProcessorFactory factory = new CustomCircuitBreakerProcessorFactory(delegate, customFactory);
        when(customFactory.createProcessor(route, definition)).thenReturn(customProcessor);

        Processor result = factory.createProcessor(route, definition);

        assertSame(customProcessor, result);
        verify(customFactory).createProcessor(route, definition);
        verifyNoInteractions(delegate);
    }

    @Test
    void shouldUseQipFactoryForCircuitBreakerChildDefinitions() throws Exception {
        CircuitBreakerDefinition definition = new CircuitBreakerDefinition();
        Processor customProcessor = mock(Processor.class);
        CustomCircuitBreakerProcessorFactory factory = new CustomCircuitBreakerProcessorFactory(delegate, customFactory);
        when(customFactory.createChildProcessor(route, definition, true)).thenReturn(customProcessor);

        Processor result = factory.createChildProcessor(route, definition, true);

        assertSame(customProcessor, result);
        verify(customFactory).createChildProcessor(route, definition, true);
        verifyNoInteractions(delegate);
    }

    @Test
    void shouldDelegateOtherDefinitionsToCamelFactory() throws Exception {
        NamedNode definition = mock(NamedNode.class);
        Processor camelProcessor = mock(Processor.class);
        CustomCircuitBreakerProcessorFactory factory = new CustomCircuitBreakerProcessorFactory(delegate, customFactory);
        when(delegate.createProcessor(route, definition)).thenReturn(camelProcessor);

        Processor result = factory.createProcessor(route, definition);

        assertSame(camelProcessor, result);
        verify(delegate).createProcessor(route, definition);
        verifyNoInteractions(customFactory);
    }
}
