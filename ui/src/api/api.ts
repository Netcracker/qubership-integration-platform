import type { EntityFilterModel } from "../components/table/filter/filterTypes.ts";
import type {
  Chain,
  ChainCreationRequest,
  Connection,
  CreateElementRequest,
  LibraryData,
  LibraryElement,
  Snapshot,
  ConnectionRequest,
  ActionDifference,
  Deployment,
  CreateDeploymentRequest,
  EngineDomain,
  EntityLabel,
  ChainLoggingSettings,
  ChainLoggingProperties,
  MaskedField,
  SessionFilterAndSearchRequest,
  PaginationOptions,
  OperationListOptions,
  SessionSearchResponse,
  Session,
  CheckpointSession,
  FolderItem,
  PatchElementRequest,
  UsedService,
  ImportPreview,
  ImportRequest,
  ImportCommitResponse,
  ImportStatusResponse,
  EventsUpdate,
  ListFolderRequest,
  ChainItem,
  CreateFolderRequest,
  UpdateFolderRequest,
  Engine,
  ChainDeployment,
  ElementFilter,
  ActionLogSearchRequest,
  ActionLogResponse,
  ActionLogPagedSearchRequest,
  ActionLogPagedSearchResponse,
  LogExportRequestParams,
  IntegrationSystem,
  SystemRequest,
  EnvironmentRequest,
  Environment,
  SpecificationGroup,
  Specification,
  OperationInfo,
  ImportSystemResult,
  ImportSpecificationResult,
  BaseEntity,
  DetailedDesignTemplate,
  ChainDetailedDesign,
  ElementsSequenceDiagrams,
  DiagramMode,
  ElementWithChainName,
  ApiSpecificationType,
  ApiSpecificationFormat,
  TransferElementRequest,
  Element,
  SystemOperation,
  SpecApiFile,
  LiveExchange,
  ContextSystem,
  IntegrationSystemType,
  UsedProperty,
  DiagnosticValidation,
  BulkDeploymentRequest,
  BulkDeploymentResult,
  CreateMaasKafkaRequest,
  CreateMaasRabbitMQRequest,
  GetMaasKafkaDeclarativeRequest,
  GetMaasRabbitMQDeclarativeRequest,
  ApiResponse,
  ImportVariablesResult,
  VariableImportPreview,
  SecretWithVariables,
  Variable,
  AccessControlSearchRequest,
  AccessControlResponse,
  AccessControlUpdateRequest,
  DiscoveryResponse,
  GeneralImportInstructions,
  ImportInstruction,
  ImportInstructionRequest,
  ImportInstructionResult,
  DeleteImportInstructionsRequest,
  ChainElementCodeResponse,
  MCPSystem,
  MCPSystemCreateRequest,
  MCPSystemUpdateRequest,
  ChainSnapshot,
  TestingServiceMode,
  TestingSelectionSpecification,
  TestingListOptions,
  TestCase,
  TestCaseView,
  TestCaseRequest,
  TestingImportResult,
  EndpointMock,
  EndpointMockRequest,
  TestsRunView,
  TestsRunSource,
  TestCaseRunView,
  TestingValidationError,
} from "./apiTypes.ts";
import { RestApi } from "./rest/restApi.ts";
import { isVsCode, VSCodeExtensionApi } from "./rest/vscodeExtensionApi.ts";

export interface Api {
  getChains(): Promise<Chain[]>;

  getChain(id: string): Promise<Chain>;

  findChainByElementId(elementId: string): Promise<Chain>;

  updateChain(id: string, chain: Partial<Chain>): Promise<Chain>;

  createChain(chain: ChainCreationRequest): Promise<Chain>;

  deleteChain(chainId: string): Promise<void>;

  deleteChains(chainIds: string[]): Promise<void>;

  duplicateChain(chainId: string): Promise<Chain>;

  copyChain(chainId: string, folderId?: string): Promise<Chain>;

  moveChain(chainId: string, folder?: string): Promise<Chain>;

  exportAllChains(): Promise<File>;

  exportChains(chainIds: string[], exportSubchains: boolean): Promise<File>;

  getLibrary(): Promise<LibraryData>;

  getElements(chainId: string): Promise<Element[]>;

  getElementTypes(): Promise<ElementFilter[]>;

  getElementsByType(
    chainId: string,
    elementType: string,
  ): Promise<ElementWithChainName[]>;

  createElement(
    elementRequest: CreateElementRequest,
    chainId: string,
  ): Promise<ActionDifference>;

  updateElement(
    elementRequest: PatchElementRequest,
    chainId: string,
    elementId: string,
  ): Promise<ActionDifference>;

  transferElement(
    transferElementRequest: TransferElementRequest,
    chainId: string,
  ): Promise<ActionDifference>;

  deleteElements(
    elementIds: string[],
    chainId: string,
  ): Promise<ActionDifference>;

  getConnections(chainId: string): Promise<Connection[]>;

  createConnection(
    connectionRequest: ConnectionRequest,
    chainId: string,
  ): Promise<ActionDifference>;

  deleteConnections(
    connectionIds: string[],
    chainId: string,
  ): Promise<ActionDifference>;

  createSnapshot(chainId: string, name?: string): Promise<Snapshot>;

  getSnapshots(chainId: string): Promise<Snapshot[]>;

  getSnapshot(snapshotId: string): Promise<Snapshot>;

  deleteSnapshot(snapshotId: string): Promise<void>;

  deleteSnapshots(snapshotIds: string[]): Promise<void>;

  updateSnapshot(
    snapshotId: string,
    name: string,
    labels: EntityLabel[],
  ): Promise<Snapshot>;

  revertToSnapshot(chainId: string, snapshotId: string): Promise<Snapshot>;

  getLibraryElementByType(type: string): Promise<LibraryElement>;

  getDeployments(chainId: string): Promise<Deployment[]>;

  createDeployment(
    chainId: string,
    request: CreateDeploymentRequest,
  ): Promise<Deployment>;

  deleteDeployment(deploymentId: string): Promise<void>;

  getDomains(): Promise<EngineDomain[]>;

  getLoggingSettings(chainId: string): Promise<ChainLoggingSettings>;

  setLoggingProperties(
    chainId: string,
    properties: ChainLoggingProperties,
  ): Promise<void>;

  deleteLoggingSettings(chainId: string): Promise<void>;

  getMaskedFields(chainId: string): Promise<MaskedField[]>;

  createMaskedField(
    chainId: string,
    maskedField: Partial<Omit<MaskedField, "id">>,
  ): Promise<MaskedField>;

  deleteMaskedFields(chainId: string, maskedFieldIds: string[]): Promise<void>;

  deleteMaskedField(chainId: string, maskedFieldId: string): Promise<void>;

  updateMaskedField(
    chainId: string,
    maskedFieldId: string,
    changes: Partial<Omit<MaskedField, "id">>,
  ): Promise<MaskedField>;

  getSessions(
    chainId: string | undefined,
    filters: SessionFilterAndSearchRequest,
    paginationOptions: PaginationOptions,
  ): Promise<SessionSearchResponse>;

  deleteSessions(sessionIds: string[]): Promise<void>;

  deleteSessionsByChainId(chainId: string | undefined): Promise<void>;

  exportSessions(sessionIds: string[]): Promise<File>;

  importSessions(files: File[]): Promise<Session[]>;

  getSession(sessionId: string): Promise<Session>;

  getCheckpointSessions(sessionIds: string[]): Promise<CheckpointSession[]>;

  getCheckpointSessionsForMicroDomain(
    domain: string,
    sessionIds: string[],
  ): Promise<CheckpointSession[]>;

  retrySessionFromCheckpoint(chainId: string, sessionId: string): Promise<void>;

  retrySessionFromCheckpointForMicroDomain(
    domain: string,
    chainId: string,
    sessionId: string,
  ): Promise<void>;

  getFolder(folderId: string): Promise<FolderItem>;

  getRootFolders(filter: string, openedFolderId: string): Promise<FolderItem[]>;

  getPathToFolder(folderId: string): Promise<FolderItem[]>;

  listFolder(request: ListFolderRequest): Promise<(FolderItem | ChainItem)[]>;

  createFolder(request: CreateFolderRequest): Promise<FolderItem>;

  updateFolder(
    folderId: string,
    changes: UpdateFolderRequest,
  ): Promise<FolderItem>;

  deleteFolder(folderId: string): Promise<void>;

  deleteFolders(folderIds: string[]): Promise<void>;

  moveFolder(folderId: string, targetFolderId?: string): Promise<FolderItem>;

  getNestedChains(folderId: string): Promise<Chain[]>;

  getServicesUsedByChains(chainIds: string[]): Promise<UsedService[]>;

  getChainsUsedByService(systemId: string): Promise<BaseEntity[]>;

  exportServices(serviceIds: string[], modelIds: string[]): Promise<File>;

  exportSpecifications(
    specificationIds: string[],
    specificationGroupId: string[],
  ): Promise<File>;

  getSpecificationModelSource(id: string): Promise<string>;

  generateApiSpecification(
    deploymentIds: string[],
    snapshotIds: string[],
    chainIds: string[],
    httpTriggerIds: string[],
    externalRoutes: boolean,
    specificationType: ApiSpecificationType,
    format: ApiSpecificationFormat,
  ): Promise<File>;

  getImportPreview(file: File): Promise<ImportPreview>;

  commitImport(
    file: File,
    request?: ImportRequest,
    validateByHash?: boolean,
  ): Promise<ImportCommitResponse>;

  getImportStatus(importId: string): Promise<ImportStatusResponse>;

  getEvents(lastEventId: string): Promise<EventsUpdate>;

  getDeploymentsByEngine(
    domain: string,
    engineHost: string,
  ): Promise<ChainDeployment[]>;

  getEnginesByDomain(domain: string): Promise<Engine[]>;

  loadCatalogActionsLog(
    searchRequest: ActionLogSearchRequest,
  ): Promise<ActionLogResponse>;

  loadCatalogActionsLogV2(
    searchRequest: ActionLogPagedSearchRequest,
  ): Promise<ActionLogPagedSearchResponse>;

  exportCatalogActionsLog(params: LogExportRequestParams): Promise<Blob>;

  getServices(
    modelType: string,
    withSpec: boolean,
    includeChainUsage?: boolean,
  ): Promise<IntegrationSystem[]>;

  filterServices(
    filters: EntityFilterModel[],
    includeChainUsage?: boolean,
  ): Promise<IntegrationSystem[]>;

  searchServices(
    searchCondition: string,
    includeChainUsage?: boolean,
  ): Promise<IntegrationSystem[]>;

  createService(system: SystemRequest): Promise<IntegrationSystem>;

  createEnvironment(
    systemId: string,
    envRequest: EnvironmentRequest,
  ): Promise<Environment>;

  updateEnvironment(
    systemId: string,
    environmentId: string,
    envRequest: EnvironmentRequest,
  ): Promise<Environment>;

  deleteEnvironment(systemId: string, environmentId: string): Promise<void>;

  deleteService(serviceId: string): Promise<void>;

  importSystems(
    file: File,
    systemType: IntegrationSystemType,
    systemIds?: string[],
    deployLabel?: string,
    packageName?: string,
    packageVersion?: string,
    packagePartOf?: string,
  ): Promise<ImportSystemResult[]>;

  importSpecification(
    specificationGroupId: string,
    files: File[],
    systemId: string,
  ): Promise<ImportSpecificationResult>;

  getImportSpecificationResult(
    importId: string,
  ): Promise<ImportSpecificationResult>;

  importSpecificationGroup(
    systemId: string,
    name: string,
    files: File[],
    protocol?: string,
  ): Promise<ImportSpecificationResult>;

  deleteSpecificationGroup(id: string): Promise<void>;

  getService(id: string): Promise<IntegrationSystem>;

  /**
   * Update the edited fields of a service.
   *
   * The REST client merges `changes` over `current` before sending the catalog PUT request.
   * VS Code applies edits to `name`, `description`, `labels`, `type`, `extendedProtocol`,
   * `specification`, and `activeEnvironmentId`. Specification import writes `protocol`.
   *
   * @param changes - Edited values. These values override any matching fields in `current`.
   * @param current - Existing values for other fields required by the catalog PUT. VS Code ignores `current`.
   */
  updateService(
    id: string,
    changes: Partial<IntegrationSystem>,
    current?: Partial<IntegrationSystem>,
  ): Promise<IntegrationSystem>;

  getContextServices(): Promise<ContextSystem[]>;

  getContextService(id: string): Promise<ContextSystem>;

  filterContextServices(filters: EntityFilterModel[]): Promise<ContextSystem[]>;

  searchContextServices(searchCondition: string): Promise<ContextSystem[]>;

  createContextService(
    system: Pick<ContextSystem, "name" | "description">,
  ): Promise<ContextSystem>;

  updateContextService(
    id: string,
    data: Partial<ContextSystem>,
  ): Promise<ContextSystem>;

  deleteContextService(serviceId: string): Promise<void>;

  exportContextServices(serviceIds: string[]): Promise<File>;

  getEnvironment(systemId: string, environmentId: string): Promise<Environment>;

  getEnvironments(systemId: string): Promise<Environment[]>;

  getApiSpecifications(systemId: string): Promise<SpecificationGroup[]>;

  getLatestApiSpecification(systemId: string): Promise<Specification>;

  updateApiSpecificationGroup(
    id: string,
    data: Partial<SpecificationGroup>,
  ): Promise<SpecificationGroup>;

  getSpecificationModel(
    systemId?: string,
    specificationGroupId?: string,
  ): Promise<Specification[]>;

  updateSpecificationModel(
    id: string,
    data: Partial<Specification>,
  ): Promise<Specification>;

  getOperations(
    modelId: string,
    options: OperationListOptions,
  ): Promise<SystemOperation[]>;

  getOperationInfo(operationId: string): Promise<OperationInfo>;

  deprecateModel(modelId: string): Promise<Specification>;

  deleteSpecificationModel(id: string): Promise<void>;

  getDetailedDesignTemplates(
    includeContent: boolean,
  ): Promise<DetailedDesignTemplate[]>;

  getDetailedDesignTemplate(
    templateId: string,
  ): Promise<DetailedDesignTemplate>;

  createOrUpdateDetailedDesignTemplate(
    name: string,
    content: string,
  ): Promise<DetailedDesignTemplate>;

  deleteDetailedDesignTemplates(ids: string[]): Promise<void>;

  getChainDetailedDesign(
    chainId: string,
    templateId: string,
  ): Promise<ChainDetailedDesign>;

  getChainSequenceDiagram(
    chainId: string,
    diagramModes: DiagramMode[],
  ): Promise<ElementsSequenceDiagrams>;

  getSnapshotSequenceDiagram(
    chainId: string,
    snapshotId: string,
    diagramModes: DiagramMode[],
  ): Promise<ElementsSequenceDiagrams>;

  modifyHttpTriggerProperties(
    chainId: string,
    specificationGroupId: string,
    httpTriggerIds: string[],
  ): Promise<void>;

  getSpecApiFiles(): Promise<SpecApiFile[]>;

  readSpecificationFileContent(
    fileUri: string,
    specificationFilePath: string,
  ): Promise<string>;

  groupElements(chainId: string, elementIds: string[]): Promise<Element>;

  ungroupElements(chainId: string, groupId: string): Promise<Element[]>;

  cloneElements(
    chainId: string,
    ids: string[],
    containerId?: string,
  ): Promise<Element[]>;

  getExchanges(limit: number): Promise<LiveExchange[]>;

  getAndFilterExchanges(
    limit: number,
    filters: EntityFilterModel[],
  ): Promise<LiveExchange[]>;

  terminateExchange(
    podIp: string,
    deploymentId: string,
    exchangeId: string,
  ): Promise<void>;

  getValidations(
    filters: EntityFilterModel[],
    searchString: string,
  ): Promise<DiagnosticValidation[]>;

  getValidation(validationId: string): Promise<DiagnosticValidation>;

  runValidations(ids: string[]): Promise<void>;

  bulkDeploy(request: BulkDeploymentRequest): Promise<BulkDeploymentResult[]>;

  createMaasKafkaEntity(request: CreateMaasKafkaRequest): Promise<void>;

  createMaasRabbitMQEntity(request: CreateMaasRabbitMQRequest): Promise<void>;

  getMaasKafkaDeclarativeFile(
    request: GetMaasKafkaDeclarativeRequest,
  ): Promise<File>;

  getMaasRabbitMQDeclarativeFile(
    request: GetMaasRabbitMQDeclarativeRequest,
  ): Promise<File>;

  // Admin Tools: Variables Management
  getCommonVariables(): Promise<ApiResponse<Variable[]>>;

  createCommonVariable(variable: Variable): Promise<ApiResponse<string[]>>;

  updateCommonVariable(variable: Variable): Promise<ApiResponse<Variable>>;

  deleteCommonVariables(keys: string[]): Promise<boolean>;

  exportVariables(keys: string[], asArchive?: boolean): Promise<File>;

  importVariablesPreview(
    formData: FormData,
  ): Promise<ApiResponse<VariableImportPreview[]>>;

  importVariables(
    formData: FormData,
  ): Promise<ApiResponse<ImportVariablesResult>>;

  getSecuredVariables(): Promise<ApiResponse<SecretWithVariables[]>>;

  getSecuredVariablesForSecret(
    secretName: string,
  ): Promise<ApiResponse<Variable[]>>;

  createSecuredVariables(
    secretName: string,
    variables: Variable[],
  ): Promise<ApiResponse<Variable[]>>;

  updateSecuredVariables(
    secretName: string,
    variables: Variable[],
  ): Promise<ApiResponse<Variable[]>>;

  deleteSecuredVariables(
    secretName: string,
    keys: string[],
  ): Promise<ApiResponse<boolean>>;

  createSecret(secretName: string): Promise<ApiResponse<boolean>>;

  downloadHelmChart(secretName: string): Promise<File>;

  getUsedProperties(chainId: string): Promise<UsedProperty[]>;

  loadHttpTriggerAccessControl(
    searchRequest: AccessControlSearchRequest,
  ): Promise<AccessControlResponse>;

  updateHttpTriggerAccessControl(
    searchRequest: AccessControlUpdateRequest[],
  ): Promise<void>;

  bulkDeployChainsAccessControl(chainIds: string[]): Promise<void>;

  runServiceDiscovery(): Promise<unknown>;

  isAutodiscoveryInProgress(): Promise<number>;

  getAutodiscoveryResult(): Promise<DiscoveryResponse>;

  // Admin Tools: Import Instructions
  getImportInstructions(): Promise<GeneralImportInstructions>;

  filterImportInstructions(
    filters: EntityFilterModel[],
  ): Promise<GeneralImportInstructions>;

  addImportInstruction(
    request: ImportInstructionRequest,
  ): Promise<void | ImportInstruction>;

  updateImportInstruction(
    request: ImportInstructionRequest,
  ): Promise<void | ImportInstruction>;

  deleteImportInstructions(
    payload: DeleteImportInstructionsRequest,
  ): Promise<void>;

  uploadImportInstructions(file: File): Promise<ImportInstructionResult[]>;

  exportImportInstructions(): Promise<File>;

  getElementsAsCode(chainId: string): Promise<ChainElementCodeResponse>;

  getMcpSystems(withChains: boolean): Promise<MCPSystem[]>;

  getMcpSystem(id: string): Promise<MCPSystem>;

  createMcpSystem(request: MCPSystemCreateRequest): Promise<MCPSystem>;

  updateMcpSystem(
    id: string,
    request: MCPSystemUpdateRequest,
  ): Promise<MCPSystem>;

  deleteMcpSystem(id: string): Promise<void>;

  filterMcpSystems(
    searchString: string,
    filters: EntityFilterModel[],
  ): Promise<MCPSystem[]>;

  exportMcpSystems(ids: string[]): Promise<File>;

  deleteDomain(name: string): Promise<void>;

  getChainSnapshot(snapshotId: string): Promise<ChainSnapshot>;

  extractChain(archive: File, chainId: string): Promise<Chain>;

  getTestingServiceMode(): Promise<TestingServiceMode>;

  getTestCases(
    specification: TestingSelectionSpecification,
    options?: TestingListOptions,
  ): Promise<TestCaseView[]>;

  getTestCaseIds(
    specification: TestingSelectionSpecification,
  ): Promise<string[]>;

  getTestCase(id: string): Promise<TestCaseView>;

  createTestCase(testCase: TestCaseRequest): Promise<TestCase>;

  updateTestCase(id: string, testCase: TestCaseRequest): Promise<TestCase>;

  deleteTestCases(ids: string[]): Promise<void>;

  importTestCases(files: File[]): Promise<TestingImportResult[]>;

  exportTestCases(ids: string[]): Promise<File>;

  getEndpointMocks(
    specification: TestingSelectionSpecification,
    options?: TestingListOptions,
  ): Promise<EndpointMock[]>;

  getEndpointMockIds(
    specification: TestingSelectionSpecification,
  ): Promise<string[]>;

  getEndpointMock(id: string): Promise<EndpointMock>;

  createEndpointMock(endpointMock: EndpointMockRequest): Promise<EndpointMock>;

  updateEndpointMock(
    id: string,
    endpointMock: EndpointMockRequest,
  ): Promise<EndpointMock>;

  deleteEndpointMocks(ids: string[]): Promise<void>;

  importEndpointMocks(files: File[]): Promise<TestingImportResult[]>;

  exportEndpointMocks(ids: string[]): Promise<File>;

  getTestsRuns(
    specification: TestingSelectionSpecification,
    options?: TestingListOptions,
  ): Promise<TestsRunView[]>;

  getTestsRunIds(
    specification: TestingSelectionSpecification,
  ): Promise<string[]>;

  deleteTestsRuns(ids: string[]): Promise<void>;

  cancelTestsRuns(ids: string[]): Promise<void>;

  exportTestsRuns(ids: string[]): Promise<File>;

  startTestsRun(ids: string[], from?: TestsRunSource): Promise<string>;

  getTestCaseRuns(
    specification: TestingSelectionSpecification,
    options?: TestingListOptions,
  ): Promise<TestCaseRunView[]>;

  getTestCaseRunIds(
    specification: TestingSelectionSpecification,
  ): Promise<string[]>;

  getTestCaseRun(id: string): Promise<TestCaseRunView>;

  cancelTestCaseRuns(ids: string[]): Promise<void>;

  exportTestCaseRuns(ids: string[]): Promise<File>;

  getTestCaseRunErrors(
    testCaseRunId: string,
  ): Promise<TestingValidationError[]>;

  exportTestCaseRunErrors(ids: string[]): Promise<File>;

  getSessionByExternalId(externalSessionId: string): Promise<Session>;
}

export const api: Api = isVsCode ? new VSCodeExtensionApi() : new RestApi();
