package org.qubership.integration.platform.camelk.sources.builders.xml.beans.builders.element;

import com.ctc.wstx.stax.WstxOutputFactory;
import org.codehaus.stax2.XMLStreamWriter2;
import org.junit.jupiter.api.Test;
import org.qubership.integration.platform.camelk.sources.SourceBuilderContext;
import org.qubership.integration.platform.chain.impl.ElementBuilder;
import org.qubership.integration.platform.chain.model.Element;
import org.qubership.integration.platform.library.constants.CamelNames;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

import java.io.StringReader;
import java.io.StringWriter;
import java.util.HashMap;
import java.util.Map;
import javax.xml.parsers.DocumentBuilderFactory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SdsTriggerInfoBeanBuilderTest {
    private static final String ELEMENT_ID = "11111111-1111-1111-1111-111111111111";

    private final SdsTriggerInfoBeanBuilder builder = new SdsTriggerInfoBeanBuilder();

    @Test
    void shouldOmitOptionalPropertiesWhenTheyAreAbsent() throws Exception {
        Element element = sdsTriggerElement(Map.of("jobId", "job-1"));

        Map<String, String> actual = buildProperties(element);

        assertEquals(Map.of("jobId", "job-1"), actual);
    }

    @Test
    void shouldBuildWhenOnlyJobIdAndProhibitParallelRunArePresent() throws Exception {
        Element element = sdsTriggerElement(Map.of(
                "jobId", "job-1",
                "prohibitParallelRun", "false"));

        Map<String, String> actual = buildProperties(element);

        assertEquals(Map.of("jobId", "job-1", "prohibitParallelRun", "false"), actual);
    }

    @Test
    void shouldWriteAllPropertiesWhenTheyArePresent() throws Exception {
        Element element = sdsTriggerElement(Map.of(
                "jobId", "job-1",
                "prohibitParallelRun", "true",
                "parallelRunTimeout", "1200000",
                "cron", "0 0/5 * * * ? *"));

        Map<String, String> actual = buildProperties(element);

        assertEquals(Map.of(
                "jobId", "job-1",
                "prohibitParallelRun", "true",
                "parallelRunTimeout", "1200000",
                "cron", "0 0/5 * * * ? *"), actual);
    }

    @Test
    void shouldFailWithElementIdWhenJobIdIsAbsent() {
        Element element = ElementBuilder.createNew()
                .id(ELEMENT_ID)
                .type(CamelNames.SDS_TRIGGER_COMPONENT)
                .properties(Map.of("prohibitParallelRun", "false"))
                .build();

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> builder.build(newWriter(), element, SourceBuilderContext.builder().build()));

        assertTrue(thrown.getMessage().contains(ELEMENT_ID));
        assertTrue(thrown.getMessage().contains("jobId"));
    }

    @Test
    void shouldFailWithElementIdWhenJobIdIsBlank() {
        Element element = sdsTriggerElement(Map.of("jobId", " "));

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> builder.build(newWriter(), element, SourceBuilderContext.builder().build()));

        assertTrue(thrown.getMessage().contains(ELEMENT_ID));
        assertTrue(thrown.getMessage().contains("jobId"));
    }

    private static Element sdsTriggerElement(Map<String, Object> properties) {
        return ElementBuilder.createNew()
                .id(ELEMENT_ID)
                .type(CamelNames.SDS_TRIGGER_COMPONENT)
                .properties(new HashMap<>(properties))
                .build();
    }

    private static XMLStreamWriter2 newWriter() throws Exception {
        return (XMLStreamWriter2) new WstxOutputFactory().createXMLStreamWriter(new StringWriter());
    }

    private Map<String, String> buildProperties(Element element) throws Exception {
        StringWriter output = new StringWriter();
        XMLStreamWriter2 writer = (XMLStreamWriter2) new WstxOutputFactory().createXMLStreamWriter(output);
        try {
            builder.build(writer, element, SourceBuilderContext.builder().build());
            writer.flush();
        } finally {
            writer.close();
        }
        NodeList nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(new InputSource(new StringReader(output.toString())))
                .getElementsByTagName("property");
        Map<String, String> properties = new HashMap<>();
        for (int index = 0; index < nodes.getLength(); index++) {
            org.w3c.dom.Element property = (org.w3c.dom.Element) nodes.item(index);
            properties.put(property.getAttribute("key"), property.getAttribute("value"));
        }
        return properties;
    }
}
