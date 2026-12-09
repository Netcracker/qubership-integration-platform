package org.qubership.integration.platform.io.util;

import org.junit.jupiter.api.Test;

import java.net.MalformedURLException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SimpleHttpUriUtilsTest {

    @Test
    void extractsAFullUrlVariableAsTheAuthority() throws MalformedURLException {
        String uri = "#{ordersBase}/v2/orders?expand=items";

        assertEquals("#{ordersBase}", SimpleHttpUriUtils.extractProtocolAndDomainWithPort(uri));
        assertEquals("/v2/orders?expand=items", SimpleHttpUriUtils.extractPathAndQueryFromUri(uri));
        assertTrue(SimpleHttpUriUtils.isValidProtocolAndDomainWithPort(uri));
    }

    @Test
    void keepsALiteralPortAttachedToALeadingVariableAuthority() throws MalformedURLException {
        String uri = "#{ordersBase}:8080/v2/orders?expand=items";

        assertEquals("#{ordersBase}:8080", SimpleHttpUriUtils.extractProtocolAndDomainWithPort(uri));
        assertEquals("/v2/orders?expand=items", SimpleHttpUriUtils.extractPathAndQueryFromUri(uri));
        assertTrue(SimpleHttpUriUtils.isValidProtocolAndDomainWithPort(uri));

        String securedUri = "#{e2e-secret-fixture:ordersBase}:9443/v3/orders";
        assertEquals("#{e2e-secret-fixture:ordersBase}:9443",
                SimpleHttpUriUtils.extractProtocolAndDomainWithPort(securedUri));
        assertEquals("/v3/orders", SimpleHttpUriUtils.extractPathAndQueryFromUri(securedUri));
        assertTrue(SimpleHttpUriUtils.isValidProtocolAndDomainWithPort(securedUri));
    }

    @Test
    void extractsAVariableHostnameAfterALiteralScheme() throws MalformedURLException {
        String uri = "https://#{ordersHost}:9443/v2/orders?expand=items";

        assertEquals("https://#{ordersHost}:9443", SimpleHttpUriUtils.extractProtocolAndDomainWithPort(uri));
        assertEquals("/v2/orders?expand=items", SimpleHttpUriUtils.extractPathAndQueryFromUri(uri));

        String securedUri = "https://#{e2e-secret-fixture:API_HOST}:9443/v3/orders?expand=items";
        assertEquals("https://#{e2e-secret-fixture:API_HOST}:9443",
                SimpleHttpUriUtils.extractProtocolAndDomainWithPort(securedUri));
        assertEquals("/v3/orders?expand=items", SimpleHttpUriUtils.extractPathAndQueryFromUri(securedUri));
        assertTrue(SimpleHttpUriUtils.isValidProtocolAndDomainWithPort(securedUri));
    }

    @Test
    void keepsTheDnsSuffixAfterAVariable() throws MalformedURLException {
        String uri = "https://#{tenant}.example.com:9443/orders";
        assertEquals("https://#{tenant}.example.com:9443", SimpleHttpUriUtils.extractProtocolAndDomainWithPort(uri));
        assertEquals("/orders", SimpleHttpUriUtils.extractPathAndQueryFromUri(uri));

        String qualified = "https://api-#{team:tenant}.example.com?version=1";
        assertEquals("https://api-#{team:tenant}.example.com",
                SimpleHttpUriUtils.extractProtocolAndDomainWithPort(qualified));
        assertEquals("?version=1", SimpleHttpUriUtils.extractPathAndQueryFromUri(qualified));
    }

    @Test
    void keepsFormattingLiteralServiceAddressesUnchanged() throws MalformedURLException {
        assertEquals("https://example.com:9443/api", SimpleHttpUriUtils.formatUri("example.com:9443/api"));
        assertEquals("http://example.com/api", SimpleHttpUriUtils.formatUri("http://example.com/api"));
    }
}
