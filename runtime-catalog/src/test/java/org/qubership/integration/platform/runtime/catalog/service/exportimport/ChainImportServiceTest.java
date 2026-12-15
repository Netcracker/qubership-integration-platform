package org.qubership.integration.platform.runtime.catalog.service.exportimport;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.qubership.integration.platform.chain.impl.ChainImpl;
import org.qubership.integration.platform.chain.impl.runtimecfg.ChainRuntimeConfigurationImpl;
import org.qubership.integration.platform.chain.impl.runtimecfg.MaskedFieldImpl;
import org.qubership.integration.platform.chain.model.runtimecfg.ChainRuntimeConfiguration;
import org.qubership.integration.platform.chain.model.runtimecfg.MaskedField;
import org.qubership.integration.platform.io.model.exportimport.MetaInfoExternalEntity;
import org.qubership.integration.platform.io.model.exportimport.chain.ChainCommitRequestAction;
import org.qubership.integration.platform.io.model.exportimport.chain.ChainExternalContentEntity;
import org.qubership.integration.platform.io.model.exportimport.chain.ChainExternalEntity;
import org.qubership.integration.platform.io.model.exportimport.chain.DeploymentExternalEntity;
import org.qubership.integration.platform.io.readers.chain.ChainModelMapper;
import org.qubership.integration.platform.io.readers.chain.ChainReader;
import org.qubership.integration.platform.io.readers.migrations.FileMigrationService;
import org.qubership.integration.platform.runtime.catalog.configuration.MapperAutoConfiguration;
import org.qubership.integration.platform.runtime.catalog.cr.BulkDeploymentService;
import org.qubership.integration.platform.runtime.catalog.cr.rest.v1.dto.DeployMode;
import org.qubership.integration.platform.runtime.catalog.exception.exceptions.DomainTypeDisabledException;
import org.qubership.integration.platform.runtime.catalog.model.domains.DomainType;
import org.qubership.integration.platform.runtime.catalog.model.domains.EngineDomain;
import org.qubership.integration.platform.runtime.catalog.model.exportimport.chain.ChainExternalMapperEntity;
import org.qubership.integration.platform.runtime.catalog.model.exportimport.chain.ImportChainResult;
import org.qubership.integration.platform.runtime.catalog.model.exportimport.chain.ImportChainsAndInstructionsResult;
import org.qubership.integration.platform.runtime.catalog.model.exportimport.instructions.ChainImportInstructionsConfig;
import org.qubership.integration.platform.runtime.catalog.model.exportimport.instructions.ChainsIgnoreOverrideResult;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.chain.Chain;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.chain.Deployment;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.chain.Folder;
import org.qubership.integration.platform.runtime.catalog.persistence.configs.entity.chain.Snapshot;
import org.qubership.integration.platform.runtime.catalog.rest.v1.dto.deployment.bulk.BulkDeploymentResponse;
import org.qubership.integration.platform.runtime.catalog.rest.v1.dto.deployment.bulk.BulkDeploymentStatus;
import org.qubership.integration.platform.runtime.catalog.rest.v1.dto.exportimport.chain.ImportChainPreviewDTO;
import org.qubership.integration.platform.runtime.catalog.rest.v1.dto.exportimport.chain.ImportEntityStatus;
import org.qubership.integration.platform.runtime.catalog.rest.v1.dto.exportimport.engine.ImportDomainDTO;
import org.qubership.integration.platform.runtime.catalog.rest.v1.dto.exportimport.remoteimport.ChainCommitRequest;
import org.qubership.integration.platform.runtime.catalog.service.ActionsLogService;
import org.qubership.integration.platform.runtime.catalog.service.ChainService;
import org.qubership.integration.platform.runtime.catalog.service.DependencyService;
import org.qubership.integration.platform.runtime.catalog.service.ElementService;
import org.qubership.integration.platform.runtime.catalog.service.FolderService;
import org.qubership.integration.platform.runtime.catalog.service.SnapshotService;
import org.qubership.integration.platform.runtime.catalog.service.exportimport.instructions.ImportInstructionsService;
import org.qubership.integration.platform.runtime.catalog.service.exportimport.mapper.chain.ChainExternalEntityMapper;
import org.qubership.integration.platform.runtime.catalog.service.helpers.ChainFinderService;
import org.qubership.integration.platform.runtime.catalog.service.runtimecfg.ChainRuntimeConfigurationService;
import org.qubership.integration.platform.runtime.catalog.util.ChainUtils;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import javax.sql.DataSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ChainImportServiceTest {

    @Mock
    private ChainFinderService chainFinderService;
    @Mock
    private FolderService folderService;
    @Mock
    private ChainExternalEntityMapper chainExternalEntityMapper;
    @Mock
    private ChainModelMapper chainModelMapper;
    @Mock
    private ChainReader chainReader;
    @Mock
    private ChainService chainService;
    @Mock
    private DependencyService dependencyService;
    @Mock
    private ElementService elementService;
    @Mock
    private ActionsLogService actionsLogService;
    @Mock
    private SnapshotService snapshotService;
    @Mock
    private ImportSessionService importSessionService;
    @Mock
    private BulkDeploymentService bulkDeploymentService;
    @Mock
    private ChainRuntimeConfigurationService runtimeConfigurationService;
    @Mock
    private ImportInstructionsService importInstructionsService;

    @InjectMocks
    private ChainImportService service;

    /** Snapshot IDs per domain, in the order the import passed them to {@code deploySnapshots}. */
    private final Map<String, List<String>> deployedSnapshotIds = new HashMap<>();

    private static ChainExternalEntity externalChain(String group) {
        return ChainExternalEntity.builder()
                .id("c1")
                .name("Chain 1")
                .metaInfo(group == null ? null : MetaInfoExternalEntity.builder().group(group).build())
                .content(ChainExternalContentEntity.builder().build())
                .build();
    }

    @DisplayName("resolveRootFolderName should return the first group segment")
    @Test
    void shouldResolveFirstSegmentAsRootName() {
        assertEquals("A", ChainImportService.resolveRootFolderName(externalChain("A/B/C")));
    }

    @DisplayName("resolveRootFolderName should be null when metaInfo is absent")
    @Test
    void shouldResolveNullRootNameWhenNoMetaInfo() {
        assertNull(ChainImportService.resolveRootFolderName(externalChain(null)));
    }

    @DisplayName("resolveRootFolderName should be null when the group is blank")
    @Test
    void shouldResolveNullRootNameWhenGroupBlank() {
        assertNull(ChainImportService.resolveRootFolderName(externalChain("   ")));
    }

    @DisplayName("resolveOrCreateRootFolder should reuse an existing root folder")
    @Test
    void shouldReuseExistingRootFolder() {
        Folder existing = Folder.builder().name("A").build();
        when(folderService.findFirstByName("A", null)).thenReturn(existing);

        Folder result = service.resolveOrCreateRootFolder(externalChain("A/B"));

        assertSame(existing, result);
        verify(folderService, never()).save(any(Folder.class), nullable(String.class));
    }

    @DisplayName("resolveOrCreateRootFolder should create the root folder when it is missing")
    @Test
    void shouldCreateMissingRootFolder() {
        Folder saved = Folder.builder().name("A").build();
        when(folderService.findFirstByName("A", null)).thenReturn(null);
        when(folderService.save(any(Folder.class), nullable(String.class))).thenReturn(saved);

        Folder result = service.resolveOrCreateRootFolder(externalChain("A"));

        assertSame(saved, result);
    }

    @DisplayName("resolveOrCreateRootFolder should return null and touch nothing when there is no group")
    @Test
    void shouldReturnNullRootFolderWhenNoGroup() {
        assertNull(service.resolveOrCreateRootFolder(externalChain(null)));
        verifyNoInteractions(folderService);
    }

    @DisplayName("saveImportedChainBackward should persist the folder tree before the chain")
    @Test
    void shouldPersistFolderBeforeChain() {
        Folder folder = Folder.builder().name("A").build();
        Chain imported = Chain.builder().id("c1").name("n").build();
        imported.setParentFolder(folder);
        when(chainFinderService.tryFindById("c1")).thenReturn(Optional.empty());
        when(folderService.setActualizedFolderState(folder)).thenReturn(folder);

        service.saveImportedChainBackward(imported);

        InOrder order = inOrder(folderService, chainService);
        order.verify(folderService).setActualizedFolderState(folder);
        order.verify(chainService).setActualizedChainState(null, imported);
    }

    @DisplayName("saveImportedChainBackward should skip folder persistence when the chain has no parent")
    @Test
    void shouldSkipFolderPersistWhenNoParent() {
        Chain imported = Chain.builder().id("c1").name("n").build();
        when(chainFinderService.tryFindById("c1")).thenReturn(Optional.empty());

        service.saveImportedChainBackward(imported);

        verify(folderService, never()).setActualizedFolderState(any());
        verify(chainService).setActualizedChainState(null, imported);
    }

    @DisplayName("saveImportedChain should reuse an existing root folder and report UPDATED for an existing chain")
    @Test
    void shouldImportIntoExistingFolderAsUpdate() {
        Chain existingChain = Chain.builder().id("c1").name("Chain 1").build();
        Folder existingFolder = Folder.builder().name("A").build();
        Chain mapped = Chain.builder().id("c1").name("Chain 1").build();
        when(chainFinderService.tryFindById("c1")).thenReturn(Optional.of(existingChain));
        when(folderService.findFirstByName("A", null)).thenReturn(existingFolder);
        ArgumentCaptor<ChainExternalMapperEntity> captor =
                ArgumentCaptor.forClass(ChainExternalMapperEntity.class);
        when(chainExternalEntityMapper.toInternalEntity(captor.capture())).thenReturn(mapped);

        ImportChainResult result =
                service.saveImportedChain(externalChain("A/B"), null, Collections.emptySet());

        assertEquals(ImportEntityStatus.UPDATED, result.getStatus());
        assertSame(existingFolder, captor.getValue().getExistingFolder());
        verify(folderService, never()).save(any(Folder.class), nullable(String.class));
    }

    @DisplayName("saveImportedChain should remove existing elements before mapping an update")
    @Test
    void shouldRemoveElementsBeforeMappingOnUpdate() {
        Chain existingChain = Chain.builder().id("c1").name("Chain 1").build();
        Chain refreshedChain = Chain.builder().id("c1").name("Chain 1").build();
        Chain mapped = Chain.builder().id("c1").name("Chain 1").build();
        when(chainFinderService.tryFindById("c1"))
                .thenReturn(Optional.of(existingChain))
                .thenReturn(Optional.of(existingChain))
                .thenReturn(Optional.of(refreshedChain));
        when(chainModelMapper.map(any(), any())).thenReturn(new ChainImpl());
        when(chainExternalEntityMapper.toInternalEntity(any())).thenReturn(mapped);

        service.saveImportedChain(externalChain(null), null, Collections.emptySet());

        InOrder order = inOrder(elementService, chainModelMapper);
        order.verify(elementService).deleteAllByChainIdAndFlush("c1");
        order.verify(chainModelMapper).map(any(), any());
    }

    @DisplayName("saveImportedChainBackward should merge elements against the existing chain on update")
    @Test
    void shouldMergeElementsOnBackwardUpdate() {
        Chain existingChain = Chain.builder().id("c1").name("Chain 1").build();
        Chain imported = Chain.builder().id("c1").name("Chain 1").build();
        when(chainFinderService.tryFindById("c1")).thenReturn(Optional.of(existingChain));

        service.saveImportedChainBackward(imported);

        verify(elementService).setActualizedChainElements(existingChain.getElements(), imported.getElements());
        verify(elementService, never()).replaceImportedChainElements(any());
        verify(dependencyService).setActualizedElementDependencyStates(
                existingChain.getDependencies(), imported.getDependencies());
        verify(chainService).setActualizedChainState(existingChain, imported);
    }

    @DisplayName("saveImportedChain should replace elements after delete on update")
    @Test
    void shouldReplaceElementsOnV3Update() {
        Chain existingChain = Chain.builder().id("c1").name("Chain 1").build();
        Chain refreshedChain = Chain.builder().id("c1").name("Chain 1").build();
        Chain mapped = Chain.builder().id("c1").name("Chain 1").build();
        when(chainFinderService.tryFindById("c1"))
                .thenReturn(Optional.of(existingChain))
                .thenReturn(Optional.of(existingChain))
                .thenReturn(Optional.of(refreshedChain));
        when(chainModelMapper.map(any(), any())).thenReturn(new ChainImpl());
        when(chainExternalEntityMapper.toInternalEntity(any())).thenReturn(mapped);

        service.saveImportedChain(externalChain(null), null, Collections.emptySet());

        verify(elementService).replaceImportedChainElements(mapped.getElements());
        verify(elementService, never()).setActualizedChainElements(any(), any());
    }

    private ImportChainResult importMaskedFields(String content, boolean enabled, boolean rollback) throws Exception {
        ChainExternalEntity external = externalChain(null);
        external.setContent(new MapperAutoConfiguration().yamlExportImportMapper(true)
                .readValue(content, ChainExternalContentEntity.class));
        external.getContent().setLastImportHash("archive-hash");
        ReflectionTestUtils.setField(service, "updateMaskedFieldsInConsul", enabled);
        when(chainExternalEntityMapper.toInternalEntity(any())).thenReturn(Chain.builder().id("c1").build());
        DataSource dataSource = mock(DataSource.class);
        Connection connection = mock(Connection.class);
        when(dataSource.getConnection()).thenReturn(connection);
        return new TransactionTemplate(new DataSourceTransactionManager(dataSource)).execute(status -> {
            ImportChainResult result = service.saveImportedChain(external, null, Set.of());
            verifyNoInteractions(runtimeConfigurationService);
            if (rollback) {
                status.setRollbackOnly();
            }
            return result;
        });
    }

    @Test
    void advisesDisablingHashValidationWhenResettingTheImportHashFails() throws Exception {
        var consulFailure = new IllegalStateException("Consul unavailable");
        var hashFailure = new IllegalStateException("Database unavailable");
        doThrow(consulFailure).when(runtimeConfigurationService).checkAndSet(eq("c1"), any());
        doThrow(hashFailure).when(chainService).invalidateImportHash("c1", "archive-hash");

        ImportChainResult result = importMaskedFields("maskedFields: []", true, false);

        assertEquals(ImportEntityStatus.ERROR, result.getStatus());
        assertEquals("The chain was saved, but its masked fields could not be updated in Consul."
                + " The import hash could not be reset."
                + " Import the archive again with hash validation disabled.", result.getErrorMessage());
        assertSame(hashFailure, consulFailure.getSuppressed()[0]);
    }

    @ParameterizedTest
    @ValueSource(strings = {"[]", "[{name: password}]"})
    void replacesMaskedFieldsAfterCommit(String fields) throws Exception {
        importMaskedFields("maskedFields: " + fields, true, false);

        ArgumentCaptor<UnaryOperator<ChainRuntimeConfiguration>> modifier = ArgumentCaptor.captor();
        verify(runtimeConfigurationService).checkAndSet(eq("c1"), modifier.capture());
        var existing = ChainRuntimeConfigurationImpl.builder().maskingEnabled(true)
                .maskedFields(List.of(MaskedFieldImpl.builder().name("old").build())).build();
        var updated = modifier.getValue().apply(existing);
        assertEquals(existing.getMaskingEnabled(), updated.getMaskingEnabled());
        assertEquals(fields.equals("[]") ? List.of() : List.of("password"),
                updated.getMaskedFields().stream().map(MaskedField::getName).toList());
    }

    @Test
    void preservesMaskedFieldsWhenArchiveOmitsThem() throws Exception {
        importMaskedFields("{}", true, false);
        verifyNoInteractions(runtimeConfigurationService);
    }

    @Test
    void preservesMaskedFieldsWhenImportRollsBack() throws Exception {
        importMaskedFields("maskedFields: []", true, true);
        verifyNoInteractions(runtimeConfigurationService);
    }

    @Test
    void preservesMaskedFieldsWhenUpdatesAreDisabled() throws Exception {
        importMaskedFields("maskedFields: []", false, false);
        verifyNoInteractions(runtimeConfigurationService);
    }

    // makeDeployActions builds a snapshot for every imported chain whose commit request asks for one,
    // decides which domains the snapshot goes to, and deploys the snapshots domain by domain.

    private static ImportChainResult importedChain(String id, String... archiveDomains) {
        return ImportChainResult.builder()
                .id(id)
                .name(id + "-name")
                .status(ImportEntityStatus.CREATED)
                .deployments(Arrays.stream(archiveDomains)
                        .<DeploymentExternalEntity>map(domain -> DeploymentExternalEntity.builder().domain(domain).build())
                        .toList())
                .build();
    }

    private static ChainCommitRequest commitRequest(String id, ChainCommitRequestAction action, String... domains) {
        return ChainCommitRequest.builder()
                .id(id)
                .deployAction(action)
                .domains(Arrays.stream(domains)
                        .<ImportDomainDTO>map(domain -> ImportDomainDTO.builder().name(domain).build())
                        .toList())
                .build();
    }

    private Snapshot snapshotIsBuilt(String chainId, String snapshotId) {
        Snapshot snapshot = Snapshot.builder()
                .id(snapshotId)
                .chain(Chain.builder().id(chainId).name(chainId + "-name").build())
                .build();
        when(snapshotService.build(eq(chainId), any())).thenReturn(snapshot);
        return snapshot;
    }

    private static BulkDeploymentResponse response(
            Snapshot snapshot,
            String domain,
            BulkDeploymentStatus status,
            String errorMessage
    ) {
        return BulkDeploymentResponse.builder()
                .chainId(snapshot.getChain().getId())
                .status(status)
                .errorMessage(errorMessage)
                .domain(EngineDomain.builder().name(domain).build())
                .build();
    }

    /** Records each deploy in {@link #deployedSnapshotIds} and reports every snapshot as created. */
    private void deploysSucceed() {
        doAnswer(invocation -> {
            Collection<Snapshot> snapshots = invocation.getArgument(0);
            String domain = invocation.<Collection<String>>getArgument(1).iterator().next();
            Consumer<BulkDeploymentResponse> resultConsumer = invocation.getArgument(4);
            snapshots.forEach(snapshot -> {
                deployedSnapshotIds.computeIfAbsent(domain, key -> new ArrayList<>()).add(snapshot.getId());
                resultConsumer.accept(response(snapshot, domain, BulkDeploymentStatus.CREATED, null));
            });
            return null;
        }).when(bulkDeploymentService).deploySnapshots(any(), any(), any(), any(), any());
    }

    private void makeDeployActions(List<ImportChainResult> chains, List<ChainCommitRequest> commitRequests) {
        service.makeDeployActions(chains, commitRequests, Map.of(), "import-1", Set.of());
    }

    @Test
    void deployWithDomainsDeploysToTheDomainsPickedInTheRequest() {
        snapshotIsBuilt("c1", "s1");
        deploysSucceed();

        makeDeployActions(
                List.of(importedChain("c1", "archive-domain")),
                List.of(commitRequest("c1", ChainCommitRequestAction.DEPLOY, "picked-domain")));

        assertEquals(Map.of("picked-domain", List.of("s1")), deployedSnapshotIds);
    }

    @Test
    void deployWithoutDomainsDeploysToTheDomainsTheArchiveLists() {
        snapshotIsBuilt("c1", "s1");
        deploysSucceed();

        makeDeployActions(
                List.of(importedChain("c1", "archive-domain")),
                List.of(commitRequest("c1", ChainCommitRequestAction.DEPLOY)));

        assertEquals(Map.of("archive-domain", List.of("s1")), deployedSnapshotIds);
    }

    @Test
    void requestWithoutActionDeploysToTheDomainsTheArchiveLists() {
        snapshotIsBuilt("c1", "s1");
        deploysSucceed();

        makeDeployActions(
                List.of(importedChain("c1", "archive-domain")),
                List.of(commitRequest("c1", null, "ignored-domain")));

        assertEquals(Map.of("archive-domain", List.of("s1")), deployedSnapshotIds);
    }

    @Test
    void importWithoutCommitRequestsDeploysToTheDomainsTheArchiveLists() {
        snapshotIsBuilt("c1", "s1");
        deploysSucceed();

        makeDeployActions(List.of(importedChain("c1", "archive-domain")), null);

        assertEquals(Map.of("archive-domain", List.of("s1")), deployedSnapshotIds);
    }

    @Test
    void instructionActionReplacesTheRequestedAction() {
        snapshotIsBuilt("c1", "s1");

        service.makeDeployActions(
                List.of(importedChain("c1", "archive-domain")),
                List.of(commitRequest("c1", ChainCommitRequestAction.DEPLOY, "picked-domain")),
                Map.of("c1", ChainCommitRequestAction.SNAPSHOT), "import-1", Set.of());

        verify(snapshotService).build(eq("c1"), any());
        verify(bulkDeploymentService, never()).deploySnapshots(any(), any(), any(), any(), any());
    }

    @Test
    void snapshotActionBuildsTheSnapshotWithoutDeployingIt() {
        snapshotIsBuilt("c1", "s1");

        makeDeployActions(
                List.of(importedChain("c1", "archive-domain")),
                List.of(commitRequest("c1", ChainCommitRequestAction.SNAPSHOT, "picked-domain")));

        verify(snapshotService).build(eq("c1"), any());
        verify(bulkDeploymentService, never()).deploySnapshots(any(), any(), any(), any(), any());
    }

    @Test
    void noneActionAndAChainWithoutARequestGetNoSnapshot() {
        makeDeployActions(
                List.of(importedChain("c1", "archive-domain"), importedChain("c2", "archive-domain")),
                List.of(commitRequest("c1", ChainCommitRequestAction.NONE)));

        verifyNoInteractions(snapshotService);
        verify(bulkDeploymentService, never()).deploySnapshots(any(), any(), any(), any(), any());
    }

    private static List<String> resultDomains(ImportChainResult chain) {
        return chain.getDeployments().stream().map(DeploymentExternalEntity::getDomain).toList();
    }

    @Test
    void deployWithDomainsReportsTheRequestedActionAndDomains() {
        snapshotIsBuilt("c1", "s1");
        deploysSucceed();
        ImportChainResult chain = importedChain("c1");
        chain.setDeployAction(ChainCommitRequestAction.SNAPSHOT);

        makeDeployActions(List.of(chain), List.of(commitRequest("c1", ChainCommitRequestAction.DEPLOY, "picked-domain")));

        assertEquals(ChainCommitRequestAction.DEPLOY, chain.getDeployAction());
        assertEquals(List.of("picked-domain"), resultDomains(chain));
    }

    @Test
    void noneActionReportsNoneWithoutDomains() {
        ImportChainResult chain = importedChain("c1", "archive-domain");
        chain.setDeployAction(ChainCommitRequestAction.DEPLOY);

        makeDeployActions(List.of(chain), List.of(commitRequest("c1", ChainCommitRequestAction.NONE)));

        assertEquals(ChainCommitRequestAction.NONE, chain.getDeployAction());
        assertEquals(List.of(), resultDomains(chain));
    }

    @Test
    void requestWithoutActionKeepsTheArchiveActionAndDomains() {
        snapshotIsBuilt("c1", "s1");
        deploysSucceed();
        ImportChainResult chain = importedChain("c1", "archive-domain");
        chain.setDeployAction(ChainCommitRequestAction.DEPLOY);

        makeDeployActions(List.of(chain), List.of(commitRequest("c1", null, "ignored-domain")));

        assertEquals(ChainCommitRequestAction.DEPLOY, chain.getDeployAction());
        assertEquals(List.of("archive-domain"), resultDomains(chain));
    }

    @Test
    void chainsThatFailedOrWereSkippedOrIgnoredGetNoSnapshot() {
        List<ImportChainResult> chains = List.of(
                importedChain("c1", "archive-domain"),
                importedChain("c2", "archive-domain"),
                importedChain("c3", "archive-domain"));
        chains.get(0).setStatus(ImportEntityStatus.ERROR);
        chains.get(1).setStatus(ImportEntityStatus.SKIPPED);
        chains.get(2).setStatus(ImportEntityStatus.IGNORED);

        makeDeployActions(chains, null);

        verifyNoInteractions(snapshotService);
    }

    @Test
    void chainWithoutDeploymentsListGetsASnapshotAndKeepsItsStatus() {
        snapshotIsBuilt("c1", "s1");
        ImportChainResult chain = importedChain("c1");
        chain.setDeployments(null);

        makeDeployActions(List.of(chain), null);

        assertEquals(ImportEntityStatus.CREATED, chain.getStatus());
        verify(bulkDeploymentService, never()).deploySnapshots(any(), any(), any(), any(), any());
    }

    @Test
    void failedSnapshotBuildMarksTheChainAsFailedAndSkipsItsDeploy() {
        when(snapshotService.build(eq("c1"), any())).thenThrow(new IllegalStateException("broken chain"));
        ImportChainResult chain = importedChain("c1", "archive-domain");

        makeDeployActions(List.of(chain), null);

        assertEquals(ImportEntityStatus.ERROR, chain.getStatus());
        assertEquals("Chain is saved but without snapshot: broken chain", chain.getErrorMessage());
        verify(bulkDeploymentService, never()).deploySnapshots(any(), any(), any(), any(), any());
    }

    @Test
    void chainsGoingToTheSameDomainAreDeployedTogetherInAppendMode() {
        snapshotIsBuilt("c1", "s1");
        snapshotIsBuilt("c2", "s2");
        deploysSucceed();

        makeDeployActions(List.of(importedChain("c1", "orders"), importedChain("c2", "orders")), null);

        assertEquals(Map.of("orders", List.of("s1", "s2")), deployedSnapshotIds);
        verify(bulkDeploymentService).deploySnapshots(any(), eq(List.of("orders")), eq(DeployMode.APPEND), any(), any());
    }

    @Test
    void failedDeployMarksTheChainAsFailedWithTheDomainAndTheReason() {
        Snapshot snapshot = snapshotIsBuilt("c1", "s1");
        doAnswer(invocation -> {
            invocation.<Consumer<BulkDeploymentResponse>>getArgument(4)
                    .accept(response(snapshot, "orders", BulkDeploymentStatus.FAILED_DEPLOY, "trigger conflict"));
            return null;
        }).when(bulkDeploymentService).deploySnapshots(any(), any(), any(), any(), any());
        ImportChainResult chain = importedChain("c1", "orders");

        makeDeployActions(List.of(chain), null);

        assertEquals(ImportEntityStatus.ERROR, chain.getStatus());
        assertEquals("Chain is saved but not deployed: domain orders: trigger conflict", chain.getErrorMessage());
    }

    @Test
    void exceptionForOneDomainFailsOnlyTheChainsSentToThatDomain() {
        Snapshot microSnapshot = snapshotIsBuilt("c1", "s1");
        snapshotIsBuilt("c2", "s2");
        deploysSucceed();
        DomainTypeDisabledException disabled = new DomainTypeDisabledException(DomainType.MICRO);
        doThrow(disabled).when(bulkDeploymentService)
                .deploySnapshots(any(), eq(List.of("micro-domain")), any(), any(), any());
        when(bulkDeploymentService.buildResponseForSnapshots(List.of(microSnapshot), "micro-domain", DomainType.MICRO,
                BulkDeploymentStatus.FAILED_DEPLOY, disabled.getMessage()))
                .thenReturn(List.of(response(microSnapshot, "micro-domain", BulkDeploymentStatus.FAILED_DEPLOY,
                        disabled.getMessage())));
        ImportChainResult microChain = importedChain("c1", "micro-domain");
        ImportChainResult classicChain = importedChain("c2", "classic-domain");

        makeDeployActions(List.of(microChain, classicChain), null);

        assertEquals(ImportEntityStatus.ERROR, microChain.getStatus());
        assertEquals("Chain is saved but not deployed: domain micro-domain: Domain type MICRO is disabled",
                microChain.getErrorMessage());
        assertEquals(ImportEntityStatus.CREATED, classicChain.getStatus());
        assertEquals(Map.of("classic-domain", List.of("s2")), deployedSnapshotIds);
    }

    @Test
    void resultWithoutAnIdDoesNotStopTheOtherChainsFromDeploying() {
        snapshotIsBuilt("c1", "s1");
        deploysSucceed();
        ImportChainResult unreadable = ImportChainResult.builder()
                .status(ImportEntityStatus.ERROR)
                .errorMessage("Exception while chain import: bad YAML")
                .build();

        makeDeployActions(List.of(unreadable, importedChain("c1", "orders")), null);

        assertEquals(Map.of("orders", List.of("s1")), deployedSnapshotIds);
    }

    @Test
    void replacedDeploymentsAreReadOnceAndPassedToEveryDomain() {
        snapshotIsBuilt("c1", "s1");
        snapshotIsBuilt("c2", "s2");
        deploysSucceed();
        List<Deployment> replaced = List.of(new Deployment());
        when(bulkDeploymentService.findReplacedDeployments(any())).thenReturn(replaced);

        makeDeployActions(List.of(importedChain("c1", "domain-a"), importedChain("c2", "domain-b")), null);

        verify(bulkDeploymentService, times(1)).findReplacedDeployments(any());
        verify(bulkDeploymentService).deploySnapshots(any(), eq(List.of("domain-a")), any(), same(replaced), any());
        verify(bulkDeploymentService).deploySnapshots(any(), eq(List.of("domain-b")), any(), same(replaced), any());
    }

    @Test
    void progressAdvancesAfterEveryDeployResponse() {
        snapshotIsBuilt("c1", "s1");
        snapshotIsBuilt("c2", "s2");
        deploysSucceed();

        makeDeployActions(List.of(importedChain("c1", "orders"), importedChain("c2", "orders")), null);

        InOrder order = inOrder(importSessionService);
        order.verify(importSessionService).calculateImportStatus("import-1", 2, 0,
                ImportSessionService.SNAPSHOT_BUILD_PERCENTAGE_THRESHOLD, 100);
        order.verify(importSessionService).calculateImportStatus("import-1", 2, 1,
                ImportSessionService.SNAPSHOT_BUILD_PERCENTAGE_THRESHOLD, 100);
    }

    @DisplayName("getChainsImportPreview reads a chain file named with either qip or cip")
    @Test
    void previewReadsChainFilesNamedWithQipOrCip(@TempDir Path importDirectory) throws Exception {
        writeChainFile(importDirectory, "qip-chain", "qip-chain.chain.qip.yaml");
        writeChainFile(importDirectory, "cip-chain", "cip-chain.chain.cip.yaml");
        writeChainFile(importDirectory, "other-chain", "other-chain.chain.other.yaml");
        FileMigrationService fileMigrationService = mock(FileMigrationService.class);
        when(fileMigrationService.migrate(anyString(), anyCollection()))
                .thenAnswer(invocation -> invocation.getArgument(0));
        ChainImportService previewService = new ChainImportService(
                new MapperAutoConfiguration().yamlExportImportMapper(true), null, chainService, chainFinderService,
                folderService, snapshotService, chainExternalEntityMapper, importSessionService, actionsLogService,
                dependencyService, elementService, null, null, fileMigrationService,
                List.of(), chainModelMapper, chainReader, bulkDeploymentService, runtimeConfigurationService);

        List<ImportChainPreviewDTO> previews = previewService.getChainsImportPreview(
                importDirectory.toFile(), ChainImportInstructionsConfig.builder().build());

        Map<String, ImportChainPreviewDTO> byId = new HashMap<>();
        previews.stream().filter(preview -> preview.getId() != null).forEach(preview -> byId.put(preview.getId(), preview));
        assertEquals(Set.of("qip-chain", "cip-chain"), byId.keySet());
        assertNull(byId.get("qip-chain").getErrorMessage());
        assertNull(byId.get("cip-chain").getErrorMessage());
        assertEquals(3, previews.size());
        assertNotNull(previews.stream().filter(preview -> preview.getId() == null).findFirst()
                .orElseThrow().getErrorMessage());
    }

    // importChains saves the chains the commit requests select and passes them to makeDeployActions.
    // saveImportedChain is stubbed; the archive is a directory of chain files that each list archive-domain.

    private ChainImportService archiveImportService(Map<String, ChainCommitRequestAction> chainsToImport) throws Exception {
        FileMigrationService fileMigrationService = mock(FileMigrationService.class);
        when(fileMigrationService.migrate(anyString(), anyCollection()))
                .thenAnswer(invocation -> invocation.getArgument(0));
        TransactionTemplate transactionTemplate = mock(TransactionTemplate.class);
        lenient().when(transactionTemplate.execute(any()))
                .thenAnswer(invocation -> invocation.<TransactionCallback<?>>getArgument(0).doInTransaction(null));
        when(importInstructionsService.performChainIgnoreOverrideInstructions(any()))
                .thenReturn(new ChainsIgnoreOverrideResult(chainsToImport, null, null));
        ChainImportService archiveService = new ChainImportService(
                new MapperAutoConfiguration().yamlExportImportMapper(true), transactionTemplate, chainService,
                chainFinderService, folderService, snapshotService, chainExternalEntityMapper, importSessionService,
                actionsLogService, dependencyService, elementService, null,
                importInstructionsService, fileMigrationService, List.of(), chainModelMapper, chainReader,
                bulkDeploymentService, runtimeConfigurationService);
        ReflectionTestUtils.setField(archiveService, "artifactDescriptorVersion", "test");
        ChainImportService spied = spy(archiveService);
        lenient().doAnswer(invocation -> {
            ChainExternalEntity chain = invocation.getArgument(0);
            return ImportChainResult.builder()
                    .id(chain.getId())
                    .status(ImportEntityStatus.CREATED)
                    .deployAction(chain.getContent().getDeployAction())
                    .deployments(chain.getContent().getDeployments())
                    .build();
        }).when(spied).saveImportedChain(any(), any(), any());
        return spied;
    }

    private static Map<String, ChainCommitRequestAction> noInstructions(String... chainIds) {
        Map<String, ChainCommitRequestAction> chainsToImport = new HashMap<>();
        Arrays.stream(chainIds).forEach(chainId -> chainsToImport.put(chainId, null));
        return chainsToImport;
    }

    private static List<String> importedIds(ImportChainsAndInstructionsResult result) {
        return result.chainResults().stream().map(ImportChainResult::getId).sorted().toList();
    }

    @Test
    void nullCommitRequestsImportAndDeployEveryChain(@TempDir Path importDirectory) throws Exception {
        writeDeployedChainFile(importDirectory, "c1");
        writeDeployedChainFile(importDirectory, "c2");
        snapshotIsBuilt("c1", "s1");
        snapshotIsBuilt("c2", "s2");
        deploysSucceed();

        ImportChainsAndInstructionsResult result = archiveImportService(noInstructions("c1", "c2"))
                .importChains(importDirectory.toFile(), null, "import-1", Set.of(), false);

        assertEquals(List.of("c1", "c2"), importedIds(result));
        assertEquals(List.of("s1", "s2"), deployedSnapshotIds.get("archive-domain").stream().sorted().toList());
    }

    @Test
    void emptyCommitRequestsImportNoChain(@TempDir Path importDirectory) throws Exception {
        writeDeployedChainFile(importDirectory, "c1");
        writeDeployedChainFile(importDirectory, "c2");
        ChainImportService archiveService = archiveImportService(noInstructions("c1", "c2"));

        ImportChainsAndInstructionsResult result = archiveService
                .importChains(importDirectory.toFile(), List.of(), "import-1", Set.of(), false);

        assertEquals(List.of(), importedIds(result));
        verify(archiveService, never()).saveImportedChain(any(), any(), any());
        verifyNoInteractions(snapshotService);
        verify(bulkDeploymentService, never()).deploySnapshots(any(), any(), any(), any(), any());
    }

    // A request with no list used to arrive as [], and each overridden chain added itself to it, so a chain read
    // after the first one was neither saved nor reported. No list now arrives as null, which the old code rejected,
    // so this case guards the fixed path only. Two overridden chains cover any directory order.
    @Test
    void hashValidationReportsNoChainTheRequestLeavesOut(@TempDir Path importDirectory) throws Exception {
        writeDeployedChainFile(importDirectory, "c1");
        String hash = ChainUtils.getChainFilesHash(importDirectory.resolve("chains").resolve("c1").toFile(), "test");
        lenient().when(chainService.getChainHash("c1")).thenReturn(hash);

        ImportChainsAndInstructionsResult result = archiveImportService(noInstructions())
                .importChains(importDirectory.toFile(), List.of(), "import-1", Set.of(), true);

        assertEquals(List.of(), importedIds(result));
    }

    @Test
    void overriddenChainsWithNullCommitRequestsAreAllImportedAsSnapshots(@TempDir Path importDirectory) throws Exception {
        writeDeployedChainFile(importDirectory, "c1");
        writeDeployedChainFile(importDirectory, "c2");
        snapshotIsBuilt("c1", "s1");
        snapshotIsBuilt("c2", "s2");
        Map<String, ChainCommitRequestAction> chainsToImport = new HashMap<>(Map.of(
                "c1", ChainCommitRequestAction.SNAPSHOT,
                "c2", ChainCommitRequestAction.SNAPSHOT));

        ImportChainsAndInstructionsResult result = archiveImportService(chainsToImport)
                .importChains(importDirectory.toFile(), null, "import-1", Set.of(), false);

        assertEquals(List.of("c1", "c2"), importedIds(result));
        result.chainResults().forEach(chain -> assertEquals(ChainCommitRequestAction.SNAPSHOT, chain.getDeployAction()));
        verify(bulkDeploymentService, never()).deploySnapshots(any(), any(), any(), any(), any());
    }

    @Test
    void v1RequestTakesTheInstructionAction(@TempDir Path importDirectory) throws Exception {
        writeDeployedChainFile(importDirectory, "c1");
        writeDeployedChainFile(importDirectory, "c2");
        Map<String, ChainCommitRequestAction> chainsToImport = noInstructions("c2");
        chainsToImport.put("c1", ChainCommitRequestAction.SNAPSHOT);
        ChainCommitRequest overridden = commitRequest("c1", ChainCommitRequestAction.DEPLOY);
        ChainCommitRequest plain = commitRequest("c2", ChainCommitRequestAction.DEPLOY);

        List<ImportChainResult> results = archiveImportService(chainsToImport)
                .restoreChainsFromDirBackward(importDirectory.toFile(), List.of(overridden, plain), null, Set.of());

        assertEquals(List.of("c1", "c2"), results.stream().map(ImportChainResult::getId).sorted().toList());
        assertEquals(ChainCommitRequestAction.SNAPSHOT, overridden.getDeployAction());
        assertEquals(ChainCommitRequestAction.DEPLOY, plain.getDeployAction());
    }

    @Test
    void v1ImportWithoutAListReportsTheInstructionAction(@TempDir Path importDirectory) throws Exception {
        writeDeployedChainFile(importDirectory, "c1");
        writeDeployedChainFile(importDirectory, "c2");
        Map<String, ChainCommitRequestAction> chainsToImport = noInstructions("c2");
        chainsToImport.put("c1", ChainCommitRequestAction.SNAPSHOT);

        Map<String, ChainCommitRequestAction> actions = archiveImportService(chainsToImport)
                .restoreChainsFromDirBackward(importDirectory.toFile(), null, null, Set.of()).stream()
                .collect(Collectors.toMap(ImportChainResult::getId, ImportChainResult::getDeployAction));

        assertEquals(Map.of("c1", ChainCommitRequestAction.SNAPSHOT, "c2", ChainCommitRequestAction.DEPLOY), actions);
    }

    @Test
    void instructionsRunOnlyForTheChainsTheRequestSelects(@TempDir Path importDirectory) throws Exception {
        writeDeployedChainFile(importDirectory, "c1", "any-name");
        writeDeployedChainFile(importDirectory, "c2");
        ChainImportService archiveService = archiveImportService(noInstructions());

        archiveService.importChains(importDirectory.toFile(), List.of(commitRequest("c1", ChainCommitRequestAction.NONE)),
                "import-1", Set.of(), false);
        archiveService.importChains(importDirectory.toFile(), List.of(), "import-2", Set.of(), false);

        verify(importInstructionsService).performChainIgnoreOverrideInstructions(Set.of("c1"));
        verify(importInstructionsService).performChainIgnoreOverrideInstructions(Set.of());
    }

    private static void writeDeployedChainFile(Path importDirectory, String chainId) throws Exception {
        writeDeployedChainFile(importDirectory, chainId, chainId);
    }

    private static void writeDeployedChainFile(Path importDirectory, String chainId, String directoryName) throws Exception {
        Path chainDirectory = importDirectory.resolve("chains").resolve(directoryName);
        Files.createDirectories(chainDirectory);
        Files.writeString(chainDirectory.resolve(chainId + ".chain.cip.yaml"), """
                id: %s
                name: %s
                content:
                  deployAction: DEPLOY
                  deployments:
                    - domain: archive-domain
                  elements: []
                """.formatted(chainId, chainId));
    }

    private static void writeChainFile(Path importDirectory, String chainId, String fileName) throws Exception {
        Path chainDirectory = importDirectory.resolve("chains").resolve(chainId);
        Files.createDirectories(chainDirectory);
        Files.writeString(chainDirectory.resolve(fileName), """
                id: %s
                name: %s
                content:
                  elements: []
                """.formatted(chainId, chainId));
    }
}
