package org.qubership.integration.platform.io.util;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.net.MalformedURLException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SimpleHttpUriUtilsTest {

    @ParameterizedTest(name = "{0}")
    @CsvSource({
            "#{ordersBase}/v2/orders?expand=items, #{ordersBase}, /v2/orders?expand=items",
            "#{ordersBase}:8080/v2/orders?expand=items, #{ordersBase}:8080, /v2/orders?expand=items",
            "#{e2e-secret-fixture:ordersBase}:9443/v3/orders, #{e2e-secret-fixture:ordersBase}:9443, /v3/orders",
            "https://#{ordersHost}:9443/v2/orders?expand=items, https://#{ordersHost}:9443, /v2/orders?expand=items",
            "https://#{e2e-secret-fixture:API_HOST}:9443/v3/orders, https://#{e2e-secret-fixture:API_HOST}:9443, /v3/orders",
            "https://#{tenant}.example.com:9443/orders, https://#{tenant}.example.com:9443, /orders",
            "https://api-#{team:tenant}.example.com?version=1, https://api-#{team:tenant}.example.com, ?version=1"
    })
    void splitsSenderUri(String uri, String authority, String suffix) throws MalformedURLException {
        assertEquals(authority, SimpleHttpUriUtils.extractProtocolAndDomainWithPort(uri));
        assertEquals(suffix, SimpleHttpUriUtils.extractPathAndQueryFromUri(uri));
        assertTrue(SimpleHttpUriUtils.isValidProtocolAndDomainWithPort(uri));
    }

    @ParameterizedTest
    @CsvSource({
            "example.com:9443/api, https://example.com:9443/api",
            "http://example.com/api, http://example.com/api"
    })
    void formatsLiteralServiceAddress(String address, String expected) throws MalformedURLException {
        assertEquals(expected, SimpleHttpUriUtils.formatUri(address));
    }
}
