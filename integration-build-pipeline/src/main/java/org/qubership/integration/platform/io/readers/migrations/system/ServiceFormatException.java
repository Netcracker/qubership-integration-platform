package org.qubership.integration.platform.io.readers.migrations.system;

public class ServiceFormatException extends RuntimeException {
    public ServiceFormatException(String serviceId, String groupId, String versionId, String reason, String action) {
        this(serviceId, groupId, versionId, reason, action, null);
    }

    public ServiceFormatException(
            String serviceId, String groupId, String versionId, String reason, String action, Throwable cause
    ) {
        super("Cannot export service %s, API group %s, version %s. %s. %s"
                .formatted(serviceId, groupId, versionId, reason, action), cause);
    }
}
