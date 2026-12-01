package org.qubership.integration.platform.io.readers.system;

public class ApiOwnershipException extends IllegalArgumentException {
    public ApiOwnershipException(String message) {
        super(message);
    }

    public ApiOwnershipException(String message, Throwable cause) {
        super(message, cause);
    }
}
