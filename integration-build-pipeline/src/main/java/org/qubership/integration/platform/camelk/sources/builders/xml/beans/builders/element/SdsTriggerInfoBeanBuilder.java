package org.qubership.integration.platform.camelk.sources.builders.xml.beans.builders.element;

import org.codehaus.stax2.XMLStreamWriter2;
import org.qubership.integration.platform.camelk.sources.SourceBuilderContext;
import org.qubership.integration.platform.camelk.sources.builders.xml.beans.ElementBeansBuilder;
import org.qubership.integration.platform.chain.model.Element;
import org.qubership.integration.platform.library.constants.CamelNames;
import org.qubership.integration.platform.util.ElementUtils;
import org.springframework.stereotype.Component;

import javax.xml.stream.XMLStreamException;

import static org.qubership.integration.platform.camelk.sources.builders.xml.beans.BeanPropertyHelper.writePropertyElement;
import static org.qubership.integration.platform.util.TriggerUtils.getSdsTriggerJobId;

@Component
public class SdsTriggerInfoBeanBuilder implements ElementBeansBuilder {
    private static final String PROHIBIT_PARALLEL_RUN_PROP = "prohibitParallelRun";
    private static final String PARALLEL_RUN_TIMEOUT_PROP = "parallelRunTimeout";
    private static final String CRON_PROP = "cron";

    @Override
    public boolean applicableTo(Element element) {
        return CamelNames.SDS_TRIGGER_COMPONENT.equals(element.getType());
    }

    @Override
    public void build(XMLStreamWriter2 streamWriter, Element element, SourceBuilderContext context) throws Exception {
        String jobId = getSdsTriggerJobId(element);
        if (jobId == null || jobId.isBlank()) {
            throw new IllegalStateException("SDS trigger element " + element.getId() + " has no jobId");
        }

        streamWriter.writeStartElement("bean");
        streamWriter.writeAttribute("name", "SdsTriggerInfo-" + element.getId());
        streamWriter.writeAttribute("type", "org.qubership.integration.platform.engine.metadata.SdsTriggerInfo");

        streamWriter.writeStartElement("properties");

        writePropertyElement(streamWriter, "jobId", jobId);
        writeOptionalPropertyElement(streamWriter, PROHIBIT_PARALLEL_RUN_PROP, element);
        writeOptionalPropertyElement(streamWriter, PARALLEL_RUN_TIMEOUT_PROP, element);
        writeOptionalPropertyElement(streamWriter, CRON_PROP, element);

        streamWriter.writeEndElement();
        streamWriter.writeEndElement();
    }

    private static void writeOptionalPropertyElement(
        XMLStreamWriter2 streamWriter,
        String key,
        Element element
    ) throws XMLStreamException {
        String value = ElementUtils.getPropertyAsString(element, key);
        if (value != null) {
            writePropertyElement(streamWriter, key, value);
        }
    }
}
