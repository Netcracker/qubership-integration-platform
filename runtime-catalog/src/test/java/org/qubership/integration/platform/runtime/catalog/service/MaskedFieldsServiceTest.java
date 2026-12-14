package org.qubership.integration.platform.runtime.catalog.service;

import jakarta.persistence.EntityExistsException;
import jakarta.persistence.EntityNotFoundException;
import org.junit.jupiter.api.Test;
import org.qubership.integration.platform.chain.impl.runtimecfg.ChainRuntimeConfigurationImpl;
import org.qubership.integration.platform.chain.impl.runtimecfg.MaskedFieldImpl;
import org.qubership.integration.platform.chain.model.runtimecfg.ChainRuntimeConfiguration;
import org.qubership.integration.platform.runtime.catalog.service.runtimecfg.ChainRuntimeConfigurationService;

import java.util.List;
import java.util.Optional;
import java.util.function.UnaryOperator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class MaskedFieldsServiceTest {
    private static final String CHAIN_ID = "orders";
    private static final MaskedFieldImpl TOKEN = new MaskedFieldImpl("token");
    private static final MaskedFieldImpl PIN = new MaskedFieldImpl("pin");

    private final ChainRuntimeConfigurationService configurations = mock(ChainRuntimeConfigurationService.class);
    private final MaskedFieldsService service = new MaskedFieldsService(configurations);
    private ChainRuntimeConfiguration current;

    @Test
    void returnsNoFieldsWithoutAnOverrideOrMaskedFieldList() {
        when(configurations.getRuntimeConfiguration(CHAIN_ID))
            .thenReturn(Optional.empty(), Optional.of(ChainRuntimeConfigurationImpl.builder().maskingEnabled(true).build()));

        assertThat(service.getByChainId(CHAIN_ID)).isEmpty();
        assertThat(service.getByChainId(CHAIN_ID)).isEmpty();
    }

    @Test
    void returnsTheFieldsConfiguredForTheChain() {
        when(configurations.getRuntimeConfiguration(CHAIN_ID)).thenReturn(Optional.of(
            ChainRuntimeConfigurationImpl.builder().maskedFields(List.of(TOKEN, PIN)).build()));

        assertThat(service.getByChainId(CHAIN_ID)).containsExactly(TOKEN, PIN);
    }

    @Test
    void createsTheFirstFieldAndAppendsTheNextWithoutChangingLoggingSettings() {
        applyUpdatesTo(ChainRuntimeConfigurationImpl.builder().maskingEnabled(true).build());

        assertThat(service.create(CHAIN_ID, "token")).isEqualTo(TOKEN);
        assertThat(service.create(CHAIN_ID, "pin")).isEqualTo(PIN);

        assertThat(current.getMaskedFields()).containsExactly(TOKEN, PIN);
        assertThat(current.getMaskingEnabled()).isTrue();
    }

    @Test
    void rejectsCreationOfAnExistingField() {
        applyUpdatesTo(ChainRuntimeConfigurationImpl.builder().maskedFields(List.of(TOKEN)).build());

        assertThatThrownBy(() -> service.create(CHAIN_ID, "token"))
            .isInstanceOf(EntityExistsException.class).hasMessageContaining("token");
    }

    @Test
    void renamesOnlyTheMatchingField() {
        applyUpdatesTo(ChainRuntimeConfigurationImpl.builder().maskedFields(List.of(TOKEN, PIN)).build());
        var renamed = new MaskedFieldImpl("authorization");

        assertThat(service.update(CHAIN_ID, "token", "authorization")).isEqualTo(renamed);
        assertThat(current.getMaskedFields()).containsExactly(renamed, PIN);
    }

    @Test
    void rejectsRenamingAFieldToAnExistingName() {
        applyUpdatesTo(ChainRuntimeConfigurationImpl.builder().maskedFields(List.of(TOKEN, PIN)).build());

        assertThatThrownBy(() -> service.update(CHAIN_ID, "token", "pin"))
            .isInstanceOf(EntityExistsException.class).hasMessageContaining("pin");
        assertThat(current.getMaskedFields()).containsExactly(TOKEN, PIN);
    }

    @Test
    void allowsAFieldToKeepItsName() {
        applyUpdatesTo(ChainRuntimeConfigurationImpl.builder().maskedFields(List.of(TOKEN, PIN)).build());

        assertThat(service.update(CHAIN_ID, "token", "token")).isEqualTo(TOKEN);
        assertThat(current.getMaskedFields()).containsExactly(TOKEN, PIN);
    }

    @Test
    void rejectsRenamingAMissingField() {
        applyUpdatesTo(ChainRuntimeConfigurationImpl.builder().maskedFields(List.of(TOKEN)).build());

        assertThatThrownBy(() -> service.update(CHAIN_ID, "missing", "pin"))
            .isInstanceOf(EntityNotFoundException.class).hasMessageContaining("missing");
    }

    @Test
    void deletesOnlyTheNamedField() {
        applyUpdatesTo(ChainRuntimeConfigurationImpl.builder().maskedFields(List.of(TOKEN, PIN)).build());

        service.delete(CHAIN_ID, "token");
        service.delete(CHAIN_ID, "token");

        assertThat(current.getMaskedFields()).containsExactly(PIN);
    }

    @Test
    void bulkDeletionKeepsUnlistedFieldsAndIgnoresMissingNames() {
        var email = new MaskedFieldImpl("email");
        applyUpdatesTo(ChainRuntimeConfigurationImpl.builder().maskedFields(List.of(TOKEN, PIN, email)).build());

        service.delete(CHAIN_ID, List.of("pin", "missing", "email"));

        assertThat(current.getMaskedFields()).containsExactly(TOKEN);
    }

    private void applyUpdatesTo(ChainRuntimeConfiguration initial) {
        current = initial;
        doAnswer(call -> {
            UnaryOperator<ChainRuntimeConfiguration> update = call.getArgument(1);
            current = update.apply(current);
            return null;
        }).when(configurations).checkAndSet(eq(CHAIN_ID), any());
    }
}
