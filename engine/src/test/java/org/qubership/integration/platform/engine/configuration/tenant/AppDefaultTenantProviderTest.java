package org.qubership.integration.platform.engine.configuration.tenant;

import com.netcracker.cloud.context.propagation.core.contextdata.IncomingContextData;
import com.netcracker.cloud.framework.contexts.tenant.TenantContextObject;
import org.junit.jupiter.api.Test;
import org.qubership.integration.platform.engine.camel.context.propagation.CamelExchangeOverrideContextData;

import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class AppDefaultTenantProviderTest {

    private static final String DEFAULT_TENANT = "default-tenant";

    private final AppDefaultTenantProvider provider = new AppDefaultTenantProvider(DEFAULT_TENANT);

    @Test
    void providesDefaultTenantWhenIncomingDataHasNoTenantHeader() {
        assertEquals(DEFAULT_TENANT, provider.provide(dataWithTenant(null)).getTenant());
    }

    @Test
    void providesDefaultTenantWhenIncomingDataIsNull() {
        assertEquals(DEFAULT_TENANT, provider.provide(null).getTenant());
    }

    @Test
    void providesHeaderTenantWhenPresent() {
        assertEquals("header-tenant", provider.provide(dataWithTenant("header-tenant")).getTenant());
    }

    @Test
    void providesCamelOverrideTenantWhenPresent() {
        CamelExchangeOverrideContextData data = new CamelExchangeOverrideContextData(Map.of("Tenant", "camel-tenant"));

        assertEquals("camel-tenant", provider.provide(data).getTenant());
    }

    @Test
    void providesDefaultTenantWhenCamelOverrideHasNoTenantHeader() {
        CamelExchangeOverrideContextData data = new CamelExchangeOverrideContextData(Collections.emptyMap());

        assertEquals(DEFAULT_TENANT, provider.provide(data).getTenant());
    }

    @Test
    void hasLowestProviderOrder() {
        assertEquals(Integer.MIN_VALUE, provider.providerOrder());
    }

    private IncomingContextData dataWithTenant(String tenant) {
        return new IncomingContextData() {
            @Override
            public Object get(String name) {
                return TenantContextObject.TENANT_HEADER.equals(name) ? tenant : null;
            }

            @Override
            public Map<String, List<?>> getAll() {
                return Map.of();
            }
        };
    }
}
