package org.qubership.integration.platform.runtime.catalog.consul;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.qubership.integration.platform.runtime.catalog.configuration.MapperAutoConfiguration;
import org.qubership.integration.platform.runtime.catalog.consul.ConsulClient.CasUpdate;
import org.qubership.integration.platform.runtime.catalog.consul.exception.ConsulCasConflictException;
import org.qubership.integration.platform.runtime.catalog.consul.exception.ConsulException;
import org.qubership.integration.platform.runtime.catalog.consul.exception.TxnConflictException;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.http.HttpMethod.PUT;
import static org.springframework.http.HttpStatus.CONFLICT;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class ConsulClientTransactionTest {
    private static final String CONSUL_URL = "http://consul.example";
    private static final String JSON = "{\"maskedFields\":[{\"name\":\"café\"}]}";

    private final ObjectMapper objectMapper = new MapperAutoConfiguration().primaryObjectMapper();
    private ConsulClient client;
    private MockRestServiceServer server;

    @BeforeEach
    void setUp() {
        RestTemplate restTemplate = new RestTemplate();
        server = MockRestServiceServer.bindTo(restTemplate).build();
        client = new ConsulClient(restTemplate, CONSUL_URL, objectMapper);
        ReflectionTestUtils.setField(client, "consulToken", "test");
    }

    @Test
    void batchesCasOperationsByCountAndEncodesValuesAsUtf8() {
        expectBatch(64, 0, JSON);
        expectBatch(1, 64, JSON);
        var updates = IntStream.range(0, 65).mapToObj(index -> update(index, JSON)).toList();

        client.checkAndSetKVsInTransaction(updates);

        server.verify();
    }

    @Test
    void splitsRequestsBySerializedSize() {
        String json = "{\"name\":\"" + "x".repeat(250 * 1024) + "\"}";
        expectBatch(1, 0, json);
        expectBatch(1, 1, json);

        client.checkAndSetKVsInTransaction(List.of(update(0, json), update(1, json)));

        server.verify();
    }

    @Test
    void skipsEmptyRequestsAndRejectsAnOversizedOperation() {
        client.checkAndSetKVsInTransaction(List.of());

        var updates = List.of(update(0, "x".repeat(512 * 1024)));
        assertThatThrownBy(() -> client.checkAndSetKVsInTransaction(updates))
                .isInstanceOf(ConsulException.class)
                .hasMessageContaining("config/test/chain-0");
        server.verify();
    }

    @Test
    void reportsConflicts() {
        server.expect(requestTo(CONSUL_URL + "/v1/txn")).andRespond(withStatus(CONFLICT));

        var updates = List.of(update(1, JSON));
        assertThatThrownBy(() -> client.checkAndSetKVsInTransaction(updates))
                .isInstanceOf(TxnConflictException.class);
        server.verify();
    }

    @Test
    void reportsConflictWhenTheKeyChangesAfterRead() {
        server.expect(requestTo(CONSUL_URL + "/v1/kv/config/test/key?cas=7"))
                .andRespond(withSuccess("false", APPLICATION_JSON));

        assertThatThrownBy(() -> client.checkAndSetKV("/config/test/key", JSON, 7L))
                .isInstanceOf(ConsulCasConflictException.class)
                .hasMessageContaining("/config/test/key changed since it was read.")
                .hasMessageContaining("Refresh the configuration and try again.");
        server.verify();
    }

    @ParameterizedTest
    @CsvSource({
        "ACCEPTED, true, HTTP 202",
        "OK, invalid, unexpected response"
    })
    void reportsRejectedKeyUpdates(HttpStatus status, String body, String reason) {
        server.expect(requestTo(CONSUL_URL + "/v1/kv/config/test/key?cas=7"))
                .andRespond(withStatus(status).body(body));

        assertThatThrownBy(() -> client.checkAndSetKV("/config/test/key", JSON, 7L))
                .isExactlyInstanceOf(ConsulException.class)
                .hasMessageContaining("/config/test/key")
                .hasMessageContaining(reason)
                .hasMessageNotContaining(body);
        server.verify();
    }

    private void expectBatch(int size, int firstIndex, String json) {
        server.expect(requestTo(CONSUL_URL + "/v1/txn"))
                .andExpect(method(PUT))
                .andExpect(request -> {
                    byte[] body = ((MockClientHttpRequest) request).getBodyAsBytes();
                    assertThat(body).hasSizeLessThanOrEqualTo(512 * 1024);
                    JsonNode operations = objectMapper.readTree(body);
                    assertThat(operations.size()).isEqualTo(size);
                    for (int offset = 0; offset < size; offset++) {
                        int index = firstIndex + offset;
                        JsonNode kv = operations.get(offset).get("KV");
                        assertThat(kv.get("Verb").asText()).isEqualTo("cas");
                        assertThat(kv.get("Key").asText()).isEqualTo("config/test/chain-" + index);
                        assertThat(kv.get("Index").asLong()).isEqualTo(index);
                        assertThat(new String(Base64.getDecoder().decode(kv.get("Value").asText()), StandardCharsets.UTF_8))
                                .isEqualTo(json);
                    }
                })
                .andRespond(withSuccess("{\"Results\":[],\"Errors\":null}", APPLICATION_JSON));
    }

    private static CasUpdate update(int index, String value) {
        return new CasUpdate("config/test/chain-" + index, value, index);
    }
}
