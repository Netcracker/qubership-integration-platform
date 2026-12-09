package org.qubership.integration.platform.runtime.catalog.service.designgenerator;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.qubership.integration.platform.runtime.catalog.model.designgenerator.DiagramLangType;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.chain.element.ChainElement;
import org.qubership.integration.platform.runtime.catalog.service.designgenerator.processors.HttpSenderDesignProcessor;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HttpSenderDesignProcessorTest {

    @ParameterizedTest
    @CsvSource({
        "https://example.com/orders?active=true, https://example.com",
        "https://#{HOST}/orders?active=true, https://#{HOST}",
        "#{BASE_URL}/orders?active=true, #{BASE_URL}",
        "#{partners:BASE_URL}/orders?active=true, #{partners:BASE_URL}"
    })
    void labelsTheParticipantWithTheAddressAndTheArrowWithTheRequest(String uri, String address) {
        ChainElement sender = new ChainElement();
        sender.setProperties(Map.of("uri", uri, "httpMethod", "GET"));
        HttpSenderDesignProcessor processor = new HttpSenderDesignProcessor();
        SequenceDiagramBuilder diagram = new SequenceDiagramBuilder(DiagramLangType.PLANT_UML);

        assertEquals("External service: " + address, processor.getExternalParticipantName(sender));
        processor.processBefore("chain", diagram, sender);
        String rendered = diagram.build().get(DiagramLangType.PLANT_UML);
        assertTrue(rendered.contains("GET, /orders?active=true"), rendered);
    }
}
