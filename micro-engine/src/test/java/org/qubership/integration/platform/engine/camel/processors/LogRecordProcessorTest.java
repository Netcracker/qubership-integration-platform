package org.qubership.integration.platform.engine.camel.processors;

import org.apache.camel.Exchange;
import org.apache.camel.Expression;
import org.apache.camel.language.simple.SimpleLanguage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.junit.jupiter.MockitoExtension;
import org.qubership.integration.platform.engine.model.logging.ChainRuntimeConfiguration;
import org.qubership.integration.platform.engine.model.logging.LogLoggingLevel;
import org.qubership.integration.platform.engine.service.debugger.ChainRuntimeConfigurationService;
import org.qubership.integration.platform.engine.service.debugger.logging.ChainLogger;
import org.qubership.integration.platform.engine.testutils.DisplayNameUtils;
import org.qubership.integration.platform.engine.testutils.MockExchanges;
import org.qubership.integration.platform.engine.util.MDCUtil;

import java.lang.reflect.Field;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayNameGeneration(DisplayNameUtils.ReplaceCamelCase.class)
class LogRecordProcessorTest {

    private static final String PROPERTY_LOG_LEVEL = getStaticString("PROPERTY_LOG_LEVEL");
    private static final String PROPERTY_SENDER = getStaticString("PROPERTY_SENDER");
    private static final String PROPERTY_RECEIVER = getStaticString("PROPERTY_RECEIVER");
    private static final String PROPERTY_BUSINESS_IDENTIFIERS = getStaticString("PROPERTY_BUSINESS_IDENTIFIERS");
    private static final String PROPERTY_MESSAGE = getStaticString("PROPERTY_MESSAGE");

    private LogRecordProcessor processor;

    @Mock
    SimpleLanguage simpleInterpreter;
    @Mock
    ChainLogger chainLogger;
    @Mock
    ChainRuntimeConfigurationService configurationService;
    @Mock
    Exchange exchange;

    @BeforeEach
    void setUp() {
        exchange = MockExchanges.defaultExchange();
        processor = new LogRecordProcessor(chainLogger, simpleInterpreter, configurationService);
        givenChainLogLevel(LogLoggingLevel.INFO);
    }

    @Test
    void shouldLogErrorRecordWithSenderReceiverAndEvaluatedBusinessIdentifiers() throws Exception {
        Expression customerExpression = mock(Expression.class);
        Expression orderExpression = mock(Expression.class);

        Map<Object, Object> businessIdentifiers = new LinkedHashMap<>();
        businessIdentifiers.put("customerId", "${exchangeProperty.customerId}");
        businessIdentifiers.put("orderId", "${exchangeProperty.orderId}");

        exchange.setProperty(PROPERTY_LOG_LEVEL, "ERROR");
        exchange.setProperty(PROPERTY_SENDER, "Customer API");
        exchange.setProperty(PROPERTY_RECEIVER, "Billing");
        exchange.setProperty(PROPERTY_MESSAGE, "Customer billing synchronization failed");
        exchange.setProperty(PROPERTY_BUSINESS_IDENTIFIERS, businessIdentifiers);

        when(simpleInterpreter.createExpression("${exchangeProperty.customerId}")).thenReturn(customerExpression);
        when(simpleInterpreter.createExpression("${exchangeProperty.orderId}")).thenReturn(orderExpression);
        when(customerExpression.evaluate(exchange, String.class)).thenReturn("C-100500");
        when(orderExpression.evaluate(exchange, String.class)).thenReturn("O-456");

        try (MockedStatic<MDCUtil> mdcUtil = mockStatic(MDCUtil.class)) {
            processor.process(exchange);

            Map<Object, Object> expectedBusinessIdentifiers = new LinkedHashMap<>();
            expectedBusinessIdentifiers.put("customerId", "C-100500");
            expectedBusinessIdentifiers.put("orderId", "O-456");

            mdcUtil.verify(() -> MDCUtil.setBusinessIds(expectedBusinessIdentifiers));
        }

        verify(chainLogger).error(
                "[sender=Customer API    ] [receiver=Billing         ] Customer billing synchronization failed"
        );
    }

    @ParameterizedTest
    @CsvSource({
            "WARNING, INFO, true",
            "WARNING, ERROR, false",
            "INFO, INFO, true",
            "INFO, ERROR, false"
    })
    void shouldLogRecordOnlyWhenChainLogLevelEnablesIt(
            String recordLevel,
            LogLoggingLevel chainLogLevel,
            boolean logged
    ) throws Exception {
        givenChainLogLevel(chainLogLevel);
        exchange.setProperty(PROPERTY_LOG_LEVEL, recordLevel);
        exchange.setProperty(PROPERTY_MESSAGE, "Customer profile synchronized");

        processor.process(exchange);

        if (logged && "WARNING".equals(recordLevel)) {
            verify(chainLogger).warn("Customer profile synchronized");
        } else if (logged) {
            verify(chainLogger).info("Customer profile synchronized");
        }
        verifyNoMoreInteractions(chainLogger);
    }

    @Test
    void shouldLogErrorRecordWhenChainLogLevelIsError() throws Exception {
        givenChainLogLevel(LogLoggingLevel.ERROR);
        exchange.setProperty(PROPERTY_LOG_LEVEL, "ERROR");
        exchange.setProperty(PROPERTY_MESSAGE, "Customer billing synchronization failed");

        processor.process(exchange);

        verify(chainLogger).error("Customer billing synchronization failed");
    }

    @Test
    void shouldLogMessageOnlyWhenSenderAndReceiverMissing() throws Exception {
        exchange.setProperty(PROPERTY_LOG_LEVEL, "ERROR");
        exchange.setProperty(PROPERTY_MESSAGE, "Standalone error record");

        processor.process(exchange);

        verify(chainLogger).error("Standalone error record");
        verifyNoInteractions(simpleInterpreter);
    }

    @Test
    void shouldNotSetBusinessIdentifiersWhenIdentifiersMapEmpty() throws Exception {
        exchange.setProperty(PROPERTY_LOG_LEVEL, "ERROR");
        exchange.setProperty(PROPERTY_MESSAGE, "No business ids available");
        exchange.setProperty(PROPERTY_BUSINESS_IDENTIFIERS, new LinkedHashMap<>());

        try (MockedStatic<MDCUtil> mdcUtil = mockStatic(MDCUtil.class)) {
            processor.process(exchange);

            mdcUtil.verifyNoInteractions();
        }

        verify(chainLogger).error("No business ids available");
        verifyNoInteractions(simpleInterpreter);
    }

    private void givenChainLogLevel(LogLoggingLevel level) {
        when(configurationService.getRuntimeConfiguration(exchange))
                .thenReturn(ChainRuntimeConfiguration.builder().logLoggingLevel(level).build());
    }

    private static String getStaticString(String fieldName) {
        try {
            Field field = LogRecordProcessor.class.getDeclaredField(fieldName);
            field.setAccessible(true);
            return (String) field.get(null);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Failed to access field: " + fieldName, e);
        }
    }
}
