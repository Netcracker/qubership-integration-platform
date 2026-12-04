package org.qubership.integration.platform.runtime.catalog.adapters;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.qubership.integration.platform.io.model.exportimport.system.ServiceEnvironment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ServiceEnvironmentAdapterTest {

    @DisplayName("Should expose empty properties when the delegate has none and keep values put into them")
    @Test
    void shouldReturnEmptyPropertiesAndKeepPutValueWhenDelegatePropertiesAreNull() {
        ServiceEnvironmentAdapter adapter = new ServiceEnvironmentAdapter(new ServiceEnvironment());

        assertTrue(adapter.getProperties().isEmpty());
        adapter.getProperties().put("key", "value");

        assertEquals("value", adapter.getProperties().get("key"));
    }
}
