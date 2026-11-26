package org.qubership.integration.platform.maven.plugin.domain.util;

import java.time.Instant;
import java.time.OffsetDateTime;

/**
 * Reads {@code outputTimestamp} the way the reproducible-build convention defines it: epoch seconds or an
 * ISO-8601 instant, with a blank or single-character value meaning unset, since projects leave a placeholder
 * there until they opt in.
 */
public final class OutputTimestamp {
    private OutputTimestamp() {
    }

    public static Instant parse(String outputTimestamp) {
        if (outputTimestamp == null || outputTimestamp.trim().length() < 2) {
            return Instant.now();
        }
        String value = outputTimestamp.trim();
        return value.chars().allMatch(Character::isDigit)
            ? Instant.ofEpochSecond(Long.parseLong(value))
            : OffsetDateTime.parse(value).toInstant();
    }
}
