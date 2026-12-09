/*
 * Copyright 2024-2025 NetCracker Technology Corporation
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.qubership.integration.platform.runtime.catalog.cr;

import io.kubernetes.client.openapi.models.V1ConfigMap;
import io.kubernetes.client.openapi.models.V1ObjectMeta;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.qubership.integration.platform.camelk.integrations.configuration.IntegrationsConfiguration;
import org.qubership.integration.platform.camelk.model.BuildInfo;
import org.qubership.integration.platform.camelk.model.ResourceBuildContext;
import org.qubership.integration.platform.camelk.model.options.MountOptions;
import org.qubership.integration.platform.camelk.model.options.ResourceBuildOptions;
import org.qubership.integration.platform.camelk.naming.strategies.SourceDslConfigMapNamingStrategy;
import org.qubership.integration.platform.camelk.services.BuildInfoFactory;
import org.qubership.integration.platform.camelk.sources.IntegrationServiceCatalog;
import org.qubership.integration.platform.chain.model.Snapshot;
import org.qubership.integration.platform.runtime.catalog.cr.integrations.configuration.IntegrationConfigurationSerdes;
import org.qubership.integration.platform.runtime.catalog.cr.k8s.CamelKIntegration;
import org.qubership.integration.platform.runtime.catalog.cr.k8s.KubeCustomObject;
import org.qubership.integration.platform.runtime.catalog.cr.rest.v1.dto.ResourceBuildRequest;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.User;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.repository.SnapshotRepository;
import org.qubership.integration.platform.runtime.catalog.service.variables.CommonVariablesService;
import org.qubership.integration.platform.runtime.catalog.service.variables.SecuredVariableService;
import org.springframework.data.domain.AuditorAware;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.qubership.integration.platform.camelk.builders.chain.SourceConfigMapBuilder.CHAIN_ID_LABEL;
import static org.qubership.integration.platform.camelk.builders.chain.SourceConfigMapBuilder.SNAPSHOT_ID_LABEL;

class MicroDomainResourceBuildContextFactoryTest {

    private static final String DOMAIN = "payments";
    private static final String BUILD_NAME = "build-name";
    private static final String NAMESPACE = "qip-catalog";

    private SnapshotRepository snapshotRepository;
    private BuildInfoFactory buildInfoFactory;
    private MicroDomainService microDomainService;
    private IntegrationConfigurationSerdes integrationConfigurationSerdes;
    private IntegrationServiceCatalog integrationServiceCatalog;
    private CommonVariablesService commonVariablesService;
    private SecuredVariableService securedVariableService;
    private SourceDslConfigMapNamingStrategy sourceDslConfigMapNamingStrategy;
    private AuditorAware<User> auditor;
    private MicroDomainResourceBuildContextFactory factory;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        snapshotRepository = mock(SnapshotRepository.class);
        buildInfoFactory = mock(BuildInfoFactory.class);
        microDomainService = mock(MicroDomainService.class);
        integrationConfigurationSerdes = mock(IntegrationConfigurationSerdes.class);
        integrationServiceCatalog = mock(IntegrationServiceCatalog.class);
        commonVariablesService = mock(CommonVariablesService.class);
        securedVariableService = mock(SecuredVariableService.class);
        sourceDslConfigMapNamingStrategy = mock(SourceDslConfigMapNamingStrategy.class);
        auditor = mock(AuditorAware.class);
        when(auditor.getCurrentAuditor()).thenReturn(Optional.empty());
        when(snapshotRepository.findAllByIdIn(any())).thenReturn(List.of());
        when(buildInfoFactory.createBuildInfo(any(), any())).thenAnswer(invocation -> BuildInfo.builder()
            .id(UUID.randomUUID().toString())
            .name(BUILD_NAME)
            .options(invocation.getArgument(0))
            .createdBy(invocation.getArgument(1))
            .build());
        factory = factoryWithHostResources(true);
    }

    private MicroDomainResourceBuildContextFactory factoryWithHostResources(boolean hostResourcesEnabled) {
        return new MicroDomainResourceBuildContextFactory(
                snapshotRepository,
                microDomainService,
                integrationConfigurationSerdes,
                buildInfoFactory,
                integrationServiceCatalog,
                commonVariablesService,
                securedVariableService,
                sourceDslConfigMapNamingStrategy,
                auditor,
                hostResourcesEnabled,
                NAMESPACE);
    }

    private ResourceBuildRequest request(ResourceBuildOptions options) {
        return ResourceBuildRequest.builder()
                .options(options)
                .snapshotIds(List.of("snap-1"))
                .build();
    }

    private ResourceBuildOptions options() {
        return ResourceBuildOptions.builder().name(DOMAIN).build();
    }

    private ResourceBuildRequest buildRequest(String domain) {
        return request(ResourceBuildOptions.builder().name(domain).build());
    }

    private V1ConfigMap configMap(String name, Map<String, String> labels) {
        return new V1ConfigMap().metadata(new V1ObjectMeta().name(name).labels(labels));
    }

    private MicroDomainService.IntegrationResources resources(
            CamelKIntegration integration,
            V1ConfigMap integrationsConfiguration,
            List<V1ConfigMap> sources
    ) {
        return new MicroDomainService.IntegrationResources(
                integration, null, null, integrationsConfiguration, sources, null, List.of());
    }

    /** IntegrationResources with only the fields a given test cares about; the rest read as absent. */
    private MicroDomainService.IntegrationResources resources(CamelKIntegration integration) {
        return new MicroDomainService.IntegrationResources(
                integration, null, null, null, List.of(), null, List.of());
    }

    private CamelKIntegration integrationWithVersion(String name, String resourceVersion) {
        CamelKIntegration integration = new CamelKIntegration();
        integration.setMetadata(new V1ObjectMeta().name(name).resourceVersion(resourceVersion));
        return integration;
    }

    private KubeCustomObject hostResource(String kind, String name, String resourceVersion) {
        KubeCustomObject object = new KubeCustomObject();
        object.setKind(kind);
        object.setMetadata(new V1ObjectMeta().name(name).resourceVersion(resourceVersion));
        object.setSpec(new LinkedHashMap<>());
        return object;
    }

    @DisplayName("Stamps a fresh build id and the strategy name onto the context, and skips the append step")
    @Test
    void buildsContextWithGeneratedBuildInfo() {
        ResourceBuildContext<List<Snapshot>> context =
                factory.createResourceBuildContext(request(options()), false).context();

        assertEquals(BUILD_NAME, context.getBuildInfo().getName());
        assertEquals(DOMAIN, context.getBuildInfo().getOptions().getName());
        assertDoesNotThrow(() -> UUID.fromString(context.getBuildInfo().getId()),
                "the build id must be a generated UUID");
        assertTrue(context.getData().isEmpty());
        verify(snapshotRepository).findAllByIdIn(List.of("snap-1"));
        verify(microDomainService, never()).getMainIntegrationResources(any());
    }

    @DisplayName("Wires the injected IntegrationServiceCatalog into the built context -- a factory that built "
            + "its own or omitted one previously left every external-system service-call element unable to "
            + "resolve its system at build time")
    @Test
    void buildsContextWithRealServiceCatalog() {
        ResourceBuildContext<List<Snapshot>> context =
                factory.createResourceBuildContext(request(options()), false).context();

        assertSame(integrationServiceCatalog, context.getServiceCatalog());
    }

    @Test
    void createsContextWithoutReadingVariables() {
        factory.createResourceBuildContext(request(options()), false);

        verifyNoInteractions(commonVariablesService, securedVariableService);
    }

    @Test
    void resolvesCommonAndDefaultSecretValuesWithDefaultSecretPrecedence() {
        when(commonVariablesService.getVariables()).thenReturn(Map.of(
                "commonUrl", "https://common.example.com",
                "shared", "common-value"));
        when(securedVariableService.getDefaultVariablesForResolution()).thenReturn(Map.of(
                "shared", "secured-value"));

        ResourceBuildContext<List<Snapshot>> context =
                factory.createResourceBuildContext(request(options()), false).context();

        assertEquals("https://common.example.com", context.getRouteVariableLookup().apply("commonUrl"));
        assertEquals("secured-value", context.getRouteVariableLookup().apply("shared"));
        assertNull(context.getRouteVariableLookup().apply("missing"));
        verify(commonVariablesService).getVariables();
        verify(securedVariableService).getDefaultVariablesForResolution();
        verify(securedVariableService, never()).getNamedVariablesForResolution(anyString());
    }

    @Test
    void namedSecretReferencesReadOnlyTheReferencedSecret() {
        when(securedVariableService.getNamedVariablesForResolution("payments")).thenReturn(Map.of(
                "ordersBase", "https://orders.example.com",
                "refundsBase", "https://refunds.example.com"));

        ResourceBuildContext<List<Snapshot>> context =
                factory.createResourceBuildContext(request(options()), false).context();

        assertEquals("https://orders.example.com", context.getRouteVariableLookup().apply("payments:ordersBase"));
        assertEquals("https://refunds.example.com", context.getRouteVariableLookup().apply("payments:refundsBase"));
        verify(securedVariableService).getNamedVariablesForResolution("payments");
        verify(securedVariableService, never()).getDefaultVariablesForResolution();
        verifyNoInteractions(commonVariablesService);
    }

    @Test
    void resolvesNamespaceWithoutReadingCommonVariables() {
        when(securedVariableService.getDefaultVariablesForResolution()).thenReturn(Map.of());
        when(commonVariablesService.getVariables()).thenReturn(Map.of("namespace", "user-supplied"));

        ResourceBuildContext<List<Snapshot>> context =
                factory.createResourceBuildContext(request(options().toBuilder().namespace("build-namespace").build()),
                        false).context();

        assertEquals(NAMESPACE, context.getRouteVariableLookup().apply("namespace"));
        verifyNoInteractions(commonVariablesService);
    }

    @DisplayName("Stamps the requesting user onto the build, since a micro domain keeps no deployment row to audit")
    @Test
    void buildsContextWithTheCurrentUserAsCreator() {
        when(auditor.getCurrentAuditor()).thenReturn(Optional.of(new User("user-1", "test-admin")));

        ResourceBuildContext<List<Snapshot>> context =
                factory.createResourceBuildContext(request(options()), false).context();

        assertEquals("test-admin", context.getBuildInfo().getCreatedBy());
    }

    @DisplayName("Leaves the creator unset when there is no current user")
    @Test
    void buildsContextWithoutCreatorWhenTheAuditorIsEmpty() {
        ResourceBuildContext<List<Snapshot>> context =
                factory.createResourceBuildContext(request(options()), false).context();

        assertNull(context.getBuildInfo().getCreatedBy());
    }

    @DisplayName("Leaves the options untouched when appending finds no existing resources")
    @Test
    void appendWithNoResourcesLeavesOptionsUntouched() {
        when(microDomainService.getMainIntegrationResources(DOMAIN)).thenReturn(java.util.Optional.empty());
        ResourceBuildOptions options = options();
        options.getMount().setResources(Set.of("/from-options"));

        ResourceBuildContext<List<Snapshot>> context =
                factory.createResourceBuildContext(request(options), true).context();

        assertEquals(Set.of("/from-options"), context.getBuildInfo().getOptions().getMount().getResources());
        verify(microDomainService).getMainIntegrationResources(DOMAIN);
    }

    @DisplayName("Merges the integration's mount resources and empty dirs into the build options")
    @Test
    void appendMergesMountResourcesAndEmptyDirs() {
        CamelKIntegration integration = new CamelKIntegration();
        CamelKIntegration.IntegrationSpec.Traits.MountTrait mount =
                new CamelKIntegration.IntegrationSpec.Traits.MountTrait(
                        List.of("/from-integration"), List.of("/dir-integration"), false);
        CamelKIntegration.IntegrationSpec.Traits traits =
                new CamelKIntegration.IntegrationSpec.Traits();
        traits.setMount(mount);
        CamelKIntegration.IntegrationSpec spec = new CamelKIntegration.IntegrationSpec();
        spec.setTraits(traits);
        integration.setSpec(spec);
        when(microDomainService.getMainIntegrationResources(DOMAIN))
                .thenReturn(java.util.Optional.of(resources(integration, null, List.of())));

        ResourceBuildOptions options = options();
        options.getMount().setResources(new java.util.HashSet<>(Set.of("/from-options")));
        options.getMount().setEmptyDirs(new java.util.HashSet<>(Set.of("/dir-options")));

        ResourceBuildContext<List<Snapshot>> context =
                factory.createResourceBuildContext(request(options), true).context();

        MountOptions merged = context.getBuildInfo().getOptions().getMount();
        assertEquals(Set.of("/from-integration", "/from-options"), merged.getResources());
        assertEquals(Set.of("/dir-integration", "/dir-options"), merged.getEmptyDirs());
    }

    @DisplayName("Merges into its own copy of the mount options, leaving the caller's request untouched")
    @Test
    void appendDoesNotWriteBackIntoTheRequestedOptions() {
        CamelKIntegration integration = new CamelKIntegration();
        CamelKIntegration.IntegrationSpec.Traits.MountTrait mount =
                new CamelKIntegration.IntegrationSpec.Traits.MountTrait(
                        List.of("/from-integration"), List.of("/dir-integration"), false);
        CamelKIntegration.IntegrationSpec.Traits traits =
                new CamelKIntegration.IntegrationSpec.Traits();
        traits.setMount(mount);
        CamelKIntegration.IntegrationSpec spec = new CamelKIntegration.IntegrationSpec();
        spec.setTraits(traits);
        integration.setSpec(spec);
        when(microDomainService.getMainIntegrationResources(DOMAIN))
                .thenReturn(java.util.Optional.of(resources(integration, null, List.of())));

        ResourceBuildOptions options = options();
        options.getMount().setResources(new java.util.HashSet<>(Set.of("/from-options")));
        options.getMount().setEmptyDirs(new java.util.HashSet<>(Set.of("/dir-options")));
        MountOptions requested = options.getMount();

        factory.createResourceBuildContext(request(options), true);

        // toBuilder().build() copies the reference, so without a real copy the merge would land in
        // the caller's own MountOptions and a second build from the same request would union against
        // the first build's result.
        assertEquals(Set.of("/from-options"), requested.getResources(),
                "the merge must not reach the mount options the caller still holds");
        assertEquals(Set.of("/dir-options"), requested.getEmptyDirs());
    }

    @DisplayName("Caches the parsed integrations configuration under the config map name")
    @Test
    void appendCachesIntegrationsConfiguration() {
        CamelKIntegration integration = new CamelKIntegration();
        V1ConfigMap cfgMap = configMap("cfg-map", null);
        IntegrationsConfiguration parsed = new IntegrationsConfiguration();
        when(integrationConfigurationSerdes.getFromConfigMap(cfgMap)).thenReturn(parsed);
        when(microDomainService.getMainIntegrationResources(DOMAIN))
                .thenReturn(java.util.Optional.of(resources(integration, cfgMap, List.of())));

        ResourceBuildContext<List<Snapshot>> context =
                factory.createResourceBuildContext(request(options()), true).context();

        assertSame(parsed, context.getBuildCache().get("cfg-map"));
    }

    @DisplayName("Reuses existing source config map names keyed by both snapshot id and chain id")
    @Test
    void appendReusesExistingSourceConfigMapNames() {
        org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.chain.Chain chain =
                new org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.chain.Chain();
        chain.setId("chain-1");
        org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.chain.Snapshot snapshot =
                new org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.chain.Snapshot();
        snapshot.setId("snap-1");
        snapshot.setChain(chain);
        when(snapshotRepository.findAllByIdIn(any())).thenReturn(List.of(snapshot));

        CamelKIntegration integration = new CamelKIntegration();
        V1ConfigMap sourceBySnapshot = configMap("src-snap", Map.of(SNAPSHOT_ID_LABEL, "snap-1"));
        V1ConfigMap sourceByChain = configMap("src-chain", Map.of(CHAIN_ID_LABEL, "chain-1"));
        when(microDomainService.getMainIntegrationResources(DOMAIN))
                .thenReturn(java.util.Optional.of(
                        resources(integration, null, List.of(sourceBySnapshot, sourceByChain))));

        factory.createResourceBuildContext(request(options()), true);

        verify(sourceDslConfigMapNamingStrategy).useName(any(), eq("src-snap"));
        verify(sourceDslConfigMapNamingStrategy).useName(any(), eq("src-chain"));
    }

    @Test
    void recordsTheLiveMetadataOfEveryObjectItReadUnderAppendMode() {
        CamelKIntegration integration = integrationWithVersion("int-res", "42");
        when(microDomainService.getMainIntegrationResources(DOMAIN))
                .thenReturn(Optional.of(resources(integration)));

        var built = factory.createResourceBuildContext(buildRequest(DOMAIN), true);

        V1ObjectMeta observed =
                built.observations().get(new MicroDomainService.ResourceKey("Integration", "int-res"));
        assertNotNull(observed, "an object Phase 1 read must be recorded, not omitted");
        assertEquals("42", observed.getResourceVersion());
    }

    @Test
    void skipsHostResourceSpecsWhenHostResourcesAreDisabled() {
        var built = factoryWithHostResources(false).createResourceBuildContext(buildRequest(DOMAIN), false);

        assertFalse(
                built.observations().containsKey(new MicroDomainService.ResourceKey("ServiceEntry", "example-com")),
                "nothing writes host resources when the flag is off, so nothing needs their preconditions");
        // The flag also spares every build two cluster-wide LIST calls.
        verify(microDomainService, never()).getExistingServiceEntries();
        verify(microDomainService, never()).getExistingDestinationRules();
    }

    // The test that fails if someone collapses the map to two states.
    @Test
    void omitsKeysItNeverLookedAtUnderRewriteMode() {
        when(microDomainService.getExistingServiceEntries())
                .thenReturn(List.of(hostResource("ServiceEntry", "example-com", "7")));
        when(microDomainService.getExistingDestinationRules()).thenReturn(List.of());

        var built = factory.createResourceBuildContext(buildRequest(DOMAIN), false);

        assertFalse(
                built.observations().containsKey(new MicroDomainService.ResourceKey("Integration", "int-res")),
                "REWRITE performs no Phase 1 read of the Integration, so its key must be absent, "
                        + "not present-and-empty -- present-and-empty would make the write attempt a create");
        assertTrue(
                built.observations().containsKey(new MicroDomainService.ResourceKey("ServiceEntry", "example-com")),
                "host resources are read in both modes and must still be recorded");
        verify(microDomainService, never()).getMainIntegrationResources(anyString());
    }
}
