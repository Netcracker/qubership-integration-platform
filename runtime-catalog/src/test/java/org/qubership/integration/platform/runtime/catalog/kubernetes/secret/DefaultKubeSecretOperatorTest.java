package org.qubership.integration.platform.runtime.catalog.kubernetes.secret;

import io.kubernetes.client.openapi.ApiClient;
import io.kubernetes.client.openapi.ApiException;
import io.kubernetes.client.openapi.apis.CoreV1Api;
import io.kubernetes.client.openapi.models.V1ObjectMeta;
import io.kubernetes.client.openapi.models.V1Secret;
import org.apache.commons.lang3.tuple.Pair;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DefaultKubeSecretOperatorTest {
    private static final String NAMESPACE = "qip";
    private static final String SECRET_NAME = "payments";
    private static final Pair<String, String> SECURED_LABEL = Pair.of("cip-variable-type", "secured");

    private final CoreV1Api coreApi = mock(CoreV1Api.class);
    private final CoreV1Api.APIreadNamespacedSecretRequest request =
            mock(CoreV1Api.APIreadNamespacedSecretRequest.class);
    private DefaultKubeSecretOperator operator;

    @BeforeEach
    void setUp() {
        operator = new DefaultKubeSecretOperator(new ApiClient(), NAMESPACE);
        ReflectionTestUtils.setField(operator, "coreApi", coreApi);
        when(coreApi.readNamespacedSecret(SECRET_NAME, NAMESPACE)).thenReturn(request);
    }

    @Test
    void readsDataFromASecretWithTheSecuredLabel() throws ApiException {
        when(request.execute()).thenReturn(secretWithLabels(Map.of(SECURED_LABEL.getKey(), SECURED_LABEL.getValue())));

        assertEquals(Map.of("base", "https://orders.example.com"),
                operator.getSecretByName(SECRET_NAME, SECURED_LABEL));
    }

    @Test
    void ignoresDataFromSecretsWithoutTheSecuredLabel() throws ApiException {
        when(request.execute()).thenReturn(secretWithLabels(Map.of(SECURED_LABEL.getKey(), "internal")));

        assertEquals(Map.of(), operator.getSecretByName(SECRET_NAME, SECURED_LABEL));
    }

    @Test
    void returnsNoDataWhenTheSecretIsMissing() throws ApiException {
        when(request.execute()).thenThrow(new ApiException(404, "Not Found"));

        assertEquals(Map.of(), operator.getSecretByName(SECRET_NAME, SECURED_LABEL));
    }

    private V1Secret secretWithLabels(Map<String, String> labels) {
        return new V1Secret()
                .metadata(new V1ObjectMeta().name(SECRET_NAME).labels(labels))
                .data(Map.of("base", "https://orders.example.com".getBytes(StandardCharsets.UTF_8)));
    }
}
