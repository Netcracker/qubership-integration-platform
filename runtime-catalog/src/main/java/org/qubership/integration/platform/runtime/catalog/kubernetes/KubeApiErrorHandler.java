package org.qubership.integration.platform.runtime.catalog.kubernetes;

import org.qubership.integration.platform.runtime.catalog.exception.exceptions.kubernetes.KubeApiConflictException;
import org.qubership.integration.platform.runtime.catalog.exception.exceptions.kubernetes.KubeApiException;

import java.util.function.Supplier;

public final class KubeApiErrorHandler {
    private KubeApiErrorHandler() {
    }

    public static KubeApiConflictException operationConflict(String operation, KubeApiConflictException conflict) {
        return new KubeApiConflictException("Failed to " + operation + " due to conflicting changes.", conflict);
    }

    public static <T> T withOperation(String operation, Supplier<T> action) {
        try {
            return action.get();
        } catch (KubeApiConflictException conflict) {
            throw operationConflict(operation, conflict);
        } catch (KubeApiException failure) {
            throw new KubeApiException("Failed to " + operation + ".", failure);
        }
    }
}
