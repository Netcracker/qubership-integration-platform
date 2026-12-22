package org.qubership.integration.platform.runtime.catalog.cr;

import io.kubernetes.client.openapi.ApiException;
import io.kubernetes.client.openapi.apis.CoreV1Api;
import io.kubernetes.client.openapi.models.V1ConfigMap;
import io.kubernetes.client.openapi.models.V1ObjectMeta;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.qubership.integration.platform.runtime.catalog.exception.exceptions.kubernetes.KubeApiConflictException;
import org.qubership.integration.platform.runtime.catalog.kubernetes.KubeOperator;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ConflictRetryTest {

    @DisplayName("Returns after the first attempt when it succeeds")
    @Test
    void returnsAfterTheFirstSuccessfulAttempt() {
        AtomicInteger attempts = new AtomicInteger();

        ConflictRetry.run("Deploy", attempts::incrementAndGet);

        assertEquals(1, attempts.get());
    }

    @DisplayName("Retries after a conflict and returns when the next attempt succeeds")
    @Test
    void retriesAfterAConflictAndReturnsWhenTheNextAttemptSucceeds() {
        AtomicInteger attempts = new AtomicInteger();

        ConflictRetry.run("Deploy", () -> {
            if (attempts.incrementAndGet() == 1) {
                throw new KubeApiConflictException("conflict", null);
            }
        });

        assertEquals(2, attempts.get());
    }

    @Test
    void retriesTheWriteWhenTheConflictResponseHasANullKind() throws ApiException {
        KubeOperator operator = new KubeOperator();
        CoreV1Api api = mock(CoreV1Api.class);
        ReflectionTestUtils.setField(operator, "coreApi", api);
        ReflectionTestUtils.setField(operator, "namespace", "cip");
        V1ConfigMap config = new V1ConfigMap().metadata(new V1ObjectMeta().name("orders"));
        var read = mock(CoreV1Api.APIreadNamespacedConfigMapRequest.class);
        when(api.readNamespacedConfigMap("orders", "cip")).thenReturn(read);
        when(read.execute()).thenReturn(config);
        var replace = mock(CoreV1Api.APIreplaceNamespacedConfigMapRequest.class);
        when(api.replaceNamespacedConfigMap("orders", "cip", config)).thenReturn(replace);
        when(replace.execute()).thenThrow(new ApiException(409, "Conflict", Map.of(), """
                {"kind":null,"message":"Conflict in namespace cip"}
                """)).thenReturn(config);

        ConflictRetry.run("Deploy", () -> operator.createOrUpdateResource(config));

        verify(replace, times(2)).execute();
    }

    @DisplayName("Reports the operation and retains the last conflict after all attempts")
    @Test
    void reportsTheOperationAfterTheBudgetIsExhausted() {
        KubeApiConflictException conflict = new KubeApiConflictException("conflict", null);
        AtomicInteger attempts = new AtomicInteger();

        KubeApiConflictException thrown = assertThrows(KubeApiConflictException.class,
                () -> ConflictRetry.run("Deploy", () -> {
                    if (attempts.incrementAndGet() < ConflictRetry.MAX_ATTEMPTS) {
                        throw new KubeApiConflictException("earlier conflict", null);
                    }
                    throw conflict;
                }));

        assertSame(conflict, thrown.getCause());
        assertEquals("Deploy failed after 3 attempts due to conflicting changes.", thrown.getMessage());
        assertEquals(ConflictRetry.MAX_ATTEMPTS, attempts.get());
    }

    @DisplayName("Does not retry a failure that is not a conflict")
    @Test
    void doesNotRetryAFailureThatIsNotAConflict() {
        MicroDomainDeployError failure = new MicroDomainDeployError("boom", null);
        AtomicInteger attempts = new AtomicInteger();

        MicroDomainDeployError thrown = assertThrows(MicroDomainDeployError.class,
                () -> ConflictRetry.run("Deploy", () -> {
                    attempts.incrementAndGet();
                    throw failure;
                }));

        assertSame(failure, thrown);
        assertEquals(1, attempts.get());
    }
}
