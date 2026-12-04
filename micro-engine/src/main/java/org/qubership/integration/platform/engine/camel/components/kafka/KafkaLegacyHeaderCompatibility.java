package org.qubership.integration.platform.engine.camel.components.kafka;

import org.apache.camel.Message;
import org.apache.camel.component.kafka.KafkaConstants;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

public final class KafkaLegacyHeaderCompatibility {

    private static final Map<String, String> REPLACED_HEADERS = Map.of(
            "kafka.KEY", KafkaConstants.KEY,
            "kafka.TOPIC", KafkaConstants.TOPIC,
            "kafka.HEADERS", KafkaConstants.HEADERS,
            "kafka.PARTITION_KEY", KafkaConstants.PARTITION_KEY,
            "kafka.PARTITION", KafkaConstants.PARTITION,
            "kafka.OVERRIDE_TOPIC", KafkaConstants.OVERRIDE_TOPIC,
            "kafka.OFFSET", KafkaConstants.OFFSET,
            "kafka.TIMESTAMP", KafkaConstants.TIMESTAMP
    );

    private final List<String> legacyHeaderNames;

    public KafkaLegacyHeaderCompatibility(List<String> legacyHeaderNames) {
        this.legacyHeaderNames = List.copyOf(new LinkedHashSet<>(legacyHeaderNames));
    }

    public void apply(Message message) {
        for (String legacyHeaderName : legacyHeaderNames) {
            String currentHeaderName = REPLACED_HEADERS.get(legacyHeaderName);
            if (currentHeaderName != null) {
                message.setHeader(legacyHeaderName, message.getHeader(currentHeaderName));
            }
        }
    }

    public void applyLegacyOverrides(Message message) {
        for (String legacyHeaderName : legacyHeaderNames) {
            String currentHeaderName = REPLACED_HEADERS.get(legacyHeaderName);
            if (currentHeaderName != null && message.getHeader(currentHeaderName) == null) {
                Object value = message.getHeader(legacyHeaderName);
                if (value != null) {
                    message.setHeader(currentHeaderName, value);
                }
            }
        }
    }

    public Object getHeaderValue(Message message, String currentHeaderName) {
        Object value = message.getHeader(currentHeaderName);
        if (value != null) {
            return value;
        }

        String legacyHeaderName = getLegacyHeaderName(currentHeaderName);
        return legacyHeaderName == null ? null : message.getHeader(legacyHeaderName);
    }

    public <T> T getHeaderValue(Message message, String currentHeaderName, Class<T> type) {
        Object value = message.getHeader(currentHeaderName);
        if (value != null) {
            return message.getHeader(currentHeaderName, type);
        }

        String legacyHeaderName = getLegacyHeaderName(currentHeaderName);
        return legacyHeaderName == null ? null : message.getHeader(legacyHeaderName, type);
    }

    public Object removeHeaderValue(Message message, String currentHeaderName) {
        Object value = getHeaderValue(message, currentHeaderName);
        message.removeHeader(currentHeaderName);
        String legacyHeaderName = getLegacyHeaderName(currentHeaderName);
        if (legacyHeaderName != null) {
            message.removeHeader(legacyHeaderName);
        }
        return value;
    }

    private String getLegacyHeaderName(String currentHeaderName) {
        return legacyHeaderNames.stream()
                .filter(name -> currentHeaderName.equals(REPLACED_HEADERS.get(name)))
                .findFirst()
                .orElse(null);
    }
}
