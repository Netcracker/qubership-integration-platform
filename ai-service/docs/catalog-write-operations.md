# Catalog write operations in ai-service

This page lists every place where ai-service changes the runtime catalog over REST: the Java operation, its
parameters, and the catalog endpoint it calls. It covers chains, chain elements, connections, folders, snapshots,
deployments, services (systems), environments, specifications, and MCP systems. Read-only calls (GET, search, list)
are left out unless an operation depends on them.

All calls go through two MicroProfile REST clients, both bound to `catalog-api`:

- `CatalogRestClient`: JSON endpoints.
- `CatalogImportRestClient`: multipart specification import.

Both live in `ai-service/src/main/java/org/qubership/integration/platform/ai/integration/catalog/client/`.

Section 9 proposes an MCP interface that replaces these calls with tools and resources, and a plan to switch to it.
Section 10 does the same for the knowledge sidecar. Section 11 adds retrieval tools modeled on the IDE queries.
Section 12 adds deployment, status and troubleshooting tools. The earlier server `cip-catalog-mcp` is the base to
extend: [cip-catalog-mcp-alignment.md](cip-catalog-mcp-alignment.md) lists what to change in it to match these
sections.

## 1. How the agent reaches the catalog

The agent does not call `CatalogRestClient` from most of its `@Tool` methods. There are three paths.

| Path | Who calls it | What writes to the catalog |
|---|---|---|
| Direct tool | `HarnessSkillAgent` (the only agent that registers `CatalogElementWriteTools`) | `createElement`, `updateElement` `@Tool` methods call the REST client themselves |
| Capture, then materialize | Capture tools (`captureChainStructure`, `captureChainEditSubgraph`, plan and requirement tools) record a structured result. They do not write | Pipeline code later applies the captured graph: `CatalogMutationGateway.applyGraph` and `ChainPatchWriter.write` |
| Scenario | `ChainListScenario`, `DeployChainScenario` (chat scenarios, not `@Tool` methods) | Chain, folder, snapshot, deployment, and logging writes |

All paths use the classes under `integration/catalog/materialize/`, unless noted.

## 2. Direct agent tools that write

Class: `integration/catalog/tool/CatalogElementWriteTools`. Registered on `HarnessSkillAgent`.

| Tool | Parameters | Catalog call |
|---|---|---|
| `createElement` | `chainId` (catalog chain id), `type` (element type, e.g. `http-trigger`), `parentElementId` (optional) | `POST /v1/chains/{chainId}/elements`, body `CatalogCreateElementRequest(type, parentElementId, swimlaneId=null)` |
| `updateElement` | `chainId`, `elementId`, `patchJson` (JSON object string with `name` and/or `properties`) | `GET /v1/chains/{chainId}/elements/{elementId}` to read the current element, then `PATCH /v1/chains/{chainId}/elements/{elementId}` with the patch merged over the current element |
| `listElements` (read only) | `chainId` | `GET /v1/chains/{chainId}/elements` |

Notes:

- `createElement` takes only the type and parent. The tool description tells the agent to call `updateElement`
  afterwards to set the name and properties.
- `updateElement` merges the patch with the current element, because the catalog's `PatchElementRequest` replaces the
  whole `properties` map. It also normalizes `httpMethodRestrict` through `HttpMethodRestrictCatalogShape`.
- After repeated retryable catalog failures on one element, `updateElement` throws `CaptureValidationException`
  instead of returning a tool error, which stops the streaming tool loop.

## 3. Capture tools (no catalog write)

These `@Tool` methods only record structured output that later steps validate and materialize. They never call the
catalog REST client themselves.

| Tool | Class | Output later consumed by |
|---|---|---|
| `captureChainStructure`, `captureChainEditSubgraph` | `compiler/ChainStructureCaptureTool` | Chain plan graph, then `CatalogGraphMaterializer` |
| `captureGraphPatch` | `compiler/CompilerGraphPatchTool` | `ChainPatchWriter` |
| HTTP trigger, configured trigger set, naming manifest, script repair | `compiler/HttpTriggerCaptureTool`, `ConfiguredTriggerSetCaptureTool`, `NamingManifestCaptureTool`, `ScriptBodyRepairTool` | Plan graph |
| Plan, requirement, pattern, APIHub candidate, validation | `plan/*Tool`, `plan/RequirementCaptureTools`, `productpipeline/create/*` | Pipeline stages |

Read-only agent tools (catalog search, schema lookup, APIHub search, documentation search) are in
`CatalogSystemTools`, `ElementSchemaTools`, `ApiHubMcpTools`, and `DocumentationTools`.

## 4. Materializing a chain graph

Entry points:

- Create: `ProductChainMaterializer` calls `CatalogMutationGateway.resolveOrCreateChain` and then
  `CatalogMutationGateway.applyGraph`.
- Edit: `ChainPatchScenario` and `ChainPatchHarnessService` call `ChainPatchWriter.write(patched, patch)`, which calls
  `CatalogGraphMaterializer.apply`.

`CatalogMutationGateway` (`integration/catalog/pipeline/`) runs each call on a worker thread, because the REST client
blocks.

### 4.1 Create the chain

`CatalogChainPublicationService.resolveOrCreate(pipelineId, chainName, chainDescription, folderPath)`

| Step | Call |
|---|---|
| Look for an existing chain with the attempt label | `POST /v1/folders/search`, body `CatalogChainSearchRequest(attemptLabel)` |
| Resolve or create the target folder when `folderPath` is set | `CatalogFolders.resolveOrCreateId(folderPath)`, see 7.1 |
| Create the chain | `POST /v1/chains`, body `CatalogCreateChainRequest(name, description, labels=[attemptLabel], parentId)`. Not retried |
| After a failed create | `POST /v1/folders/search` again, to adopt a chain that landed despite the error |

The attempt label is derived from `pipelineId`, so a retry reuses the chain instead of creating a second one. More
than one match throws `AmbiguousPublicationAttemptException`.

### 4.2 Elements, properties, connections, removals

`CatalogGraphMaterializer.apply(chainId, currentGraph, desiredGraph, map)` coordinates five specialists. The
`MaterializationMap` maps plan node ids to catalog element ids.

| Specialist | Operation | Parameters | Catalog call |
|---|---|---|---|
| `ChainPlanSkeletonMaterializer.materializeOne` | Create one element per plan node, parents first | `chainId`, `elementType` (node type), `parentElementId` (resolved from the parent node). It adopts an auto-generated child of the same type instead of creating one | `POST /v1/chains/{chainId}/elements`, body `CatalogCreateElementRequest(type, parentElementId, null)`. Also `GET /v1/chains/{chainId}/elements` before and after, to detect the new id |
| `ChainPlanSkeletonMaterializer.rollbackChain` | Delete a chain left half-built after a skeleton failure | `chainId` | `DELETE /v1/chains/{chainId}` |
| `UnclaimedGeneratedChildRemover` | Remove generated optional children no plan node claims | `chainId`, ids whose allowed child quantity has a minimum of 0 | `DELETE /v1/chains/{chainId}/elements?elementsIds=...` |
| `ChainPlanPropertiesMaterializer` | Set name and properties of each element | `chainId`, `elementId`, patch body (validated against the element schema, merged with the current element, placement fields preserved) | `PATCH /v1/chains/{chainId}/elements/{elementId}`. Also `GET` of the current element |
| `ChainPlanConnectionsMaterializer` | Create a connection for each plan edge. Containment edges are skipped, since they are placement and not dependencies | `chainId`, `from` and `to` element ids | `POST /v1/chains/{chainId}/dependencies`, body `CatalogCreateDependencyRequest(from, to)`. Reads `GET /v1/chains/{chainId}/dependencies` first to skip existing edges |
| `ChainPlanRemovalsMaterializer` | Remove connections, then elements | `chainId`, dependency ids, then the removal roots (descendants and attached dependencies cascade) | `DELETE /v1/chains/{chainId}/dependencies?dependenciesIds=...`, then `DELETE /v1/chains/{chainId}/elements?elementsIds=...` |
| `CatalogGraphMaterializer.transferGroupedByParent` | Reparent elements | `chainId`, `parentId` (or null for the root), `elements` | `POST /v1/chains/{chainId}/elements/transfer`, body `CatalogTransferElementsRequest(parentId, swimlaneId=null, elements)`. Verified with `GET /v1/chains/{chainId}/elements/{elementId}` |
| `ChainPatchWriter` compensation | Undo completed transfers when a patch fails | `chainId`, previous parent id, elements | Same `transfer` endpoint, with the prior parent. Read-back by `GET .../elements/{elementId}` |

Resilience notes (from the REST client annotations): `createElement`, `createChain`, `createFolder`,
`createSnapshot`, `createDeployment`, `copyChain`, and `duplicateChain` are annotated `@Retry(maxRetries = 0)`, because
a retry after a timeout could create a duplicate. `updateElement` has a 10 second timeout and no retry.

## 5. Services, environments, specifications, MCP systems

These support the chain, because service-call and trigger elements bind to catalog ids.

| Operation | Class and method | Parameters | Catalog call |
|---|---|---|---|
| Create a service | `ApiHubSpecificationImportService` (create when no match by name), `UploadedSpecAutoImporter` | `name`, `type` (normalized, default `INTERNAL`) | `POST /v1/systems`, body `CatalogCreateSystemRequest(name, type)` |
| Create a default environment | `ApiHubSpecificationImportService`: only for `INTERNAL` or `IMPLEMENTED` services with no environment. `UploadedSpecAutoImporter`: only for `INTERNAL` | `systemId`, name and address (service name and `/` for APIHub; `default` and an empty address for upload) | `POST /v1/systems/{systemId}/environments`, body `CatalogCreateEnvironmentRequest(name, address)` |
| Configure a MaaS environment | `InternalAsyncMaasEnvironmentConfigurer` | `systemId`, `environmentId`, name, address, `sourceType` (MaaS by classifier), `properties` | `PUT /v1/systems/{systemId}/environments/{environmentId}`, body `CatalogUpdateEnvironmentRequest` |
| Import a specification as a new group | `CatalogSpecificationImporter.importOpenApiDocument` | `systemId`, `groupName`, `protocol`, document bytes, file name | `POST /v1/specificationGroups/import?systemId=&name=&protocol=` (multipart `file`), then polling `GET /v1/import/{importId}` |
| Import into an existing group | `CatalogSpecificationImporter.importOpenApiDocumentIntoGroup` | `systemId`, `specificationGroupId`, document bytes, file name | `POST /v1/import?specificationGroupId=` (multipart `file`), then polling `GET /v1/import/{importId}` |
| Create an MCP system | `McpSystemCatalogBinder` | `name` (participant), `identifier` (made unique among existing MCP systems), `description` (null) | `POST /v1/catalog/mcp-system`, body `CatalogCreateMcpSystemRequest(name, identifier, description)` |

Callers of the import operations: `CatalogMutationGateway.importApiHubSpecification` (the spec comes from APIHub, via
`ApiHubSpecificationImportService.importFromRefs`) and `CatalogMutationGateway.importUploadedSpec` (a user upload, via
`UploadedSpecAutoImporter.importSpec`). The import step skips a write when `CatalogSpecificationImporter.sameDocument`
shows that the catalog already holds the same source (`GET /v1/models/{modelId}/source`).

`McpSystemCatalogBinder.bind` is called from `DefaultApprovedCompilerExecutionRunner` while it compiles the approved
design.

## 6. Chat scenarios (not `@Tool` methods)

### 6.1 `ChainListScenario` (manage the chain list)

| Change | Parameters | Catalog call |
|---|---|---|
| Rename a chain | chain id, new name | `PUT /v1/chains/{chainId}`, `ChainUpdateRequest(name, null, null)` |
| Describe chains | chain ids, description | `PUT /v1/chains/{chainId}`, `ChainUpdateRequest(null, description, null)` |
| Label chains | chain id, new label list | `PUT /v1/chains/{chainId}`, `ChainUpdateRequest(null, null, labels)` |
| Move chains | chain ids, target folder id | `POST /v1/chains/{chainId}/move?targetFolderId=` |
| Duplicate chains in place | chain ids | `POST /v1/chains/{chainId}/duplicate` |
| Copy chains to a folder | chain ids, target folder id | `POST /v1/chains/{chainId}/copy?targetFolderId=` |
| Delete chains | chain ids | `DELETE /v1/chains/{chainId}` |
| Create folder | path | `POST /v2/folders` (see 7.1) |
| Rename a folder | folder id, new name | `PUT /v2/folders/{folderId}`, `FolderWriteRequest(null, name, description)` |
| Move a folder | folder id, target id (null for the root) | `POST /v2/folders/move`, `MoveFolderRequest(id, targetId)` |
| Delete a folder | folder id (the catalog cascades to nested folders, chains, and deployments) | `DELETE /v2/folders/{folderId}` |

### 6.2 `DeployChainScenario` (deploy and undeploy)

| Operation | Parameters | Catalog call |
|---|---|---|
| Build a snapshot | `chainId` | `POST /v1/catalog/chains/{chainId}/snapshots`. Fails with 400 if the chain fails catalog verification |
| Deploy a snapshot | `chainId`, `domain`, `snapshotId` | `POST /v1/catalog/chains/{chainId}/deployments`, `CreateDeploymentRequest(domain, snapshotId)`; then polls `GET .../deployments` |
| Remove a deployment | `chainId`, `deploymentId` | `DELETE /v1/catalog/chains/{chainId}/deployments/{deploymentId}` |
| Set session logging level | `chainId`, `sessionLevel` | `GET` then `POST /v1/chains/{chainId}/properties/logging` with the effective properties and the new session level |
| Create a Kafka MaaS topic | `namespace`, `topicClassifierName` | `POST /v1/maas-actions/kafka?namespace=&topicClassifierName=` |

## 7. Shared helper

### 7.1 `CatalogFolders` (`chain/folder/`)

`create(path)` and `resolveOrCreateId(path)` walk the folder path and create each missing level.

- Parameters: `parentId` of the current level (null at the root), `segment` (folder name), and no description.
- Catalog call: `POST /v2/folders`, body `FolderWriteRequest(parentId, segment, null)`. Not retried, because a timed-out
  create may have landed.
- Callers: `CatalogChainPublicationService` (chain target folder) and `ChainListScenario`.

## 8. Endpoint index

Every write endpoint of `CatalogRestClient` and `CatalogImportRestClient`, with the section that uses it.

| Method and path | Java method | Section |
|---|---|---|
| `POST /v1/chains` | `createChain` | 4.1 |
| `PUT /v1/chains/{chainId}` | `updateChain` | 6.1 |
| `DELETE /v1/chains/{chainId}` | `deleteChain` | 4.2, 6.1 |
| `POST /v1/chains/{chainId}/copy` | `copyChain` | 6.1 |
| `POST /v1/chains/{chainId}/duplicate` | `duplicateChain` | 6.1 |
| `POST /v1/chains/{chainId}/move` | `moveChain` | 6.1 |
| `POST /v2/folders` | `createFolder` | 7.1 |
| `PUT /v2/folders/{folderId}` | `updateFolder` | 6.1 |
| `DELETE /v2/folders/{folderId}` | `deleteFolder` | 6.1 |
| `POST /v2/folders/move` | `moveFolder` | 6.1 |
| `POST /v1/catalog/chains/{chainId}/snapshots` | `createSnapshot` | 6.2 |
| `POST /v1/catalog/chains/{chainId}/deployments` | `createDeployment` | 6.2 |
| `DELETE /v1/catalog/chains/{chainId}/deployments/{deploymentId}` | `deleteDeployment` | 6.2 |
| `POST /v1/maas-actions/kafka` | `createMaasKafkaTopic` | 6.2 |
| `POST /v1/chains/{chainId}/properties/logging` | `updateLoggingProperties` | 6.2 |
| `POST /v1/catalog/mcp-system` | `createMcpSystem` | 5 |
| `POST /v1/chains/{chainId}/elements` | `createElement` | 2, 4.2 |
| `PATCH /v1/chains/{chainId}/elements/{elementId}` | `updateElement` | 2, 4.2 |
| `DELETE /v1/chains/{chainId}/elements` | `deleteElements` | 4.2 |
| `POST /v1/chains/{chainId}/elements/transfer` | `transferElements` | 4.2 |
| `POST /v1/chains/{chainId}/dependencies` | `createConnection` | 4.2 |
| `DELETE /v1/chains/{chainId}/dependencies` | `deleteDependencies` | 4.2 |
| `POST /v1/systems` | `createSystem` | 5 |
| `POST /v1/systems/{systemId}/environments` | `createEnvironment` | 5 |
| `PUT /v1/systems/{systemId}/environments/{environmentId}` | `updateEnvironment` | 5 |
| `POST /v1/specificationGroups/import` | `importSpecificationGroup` | 5 |
| `POST /v1/import` | `importSpecification` | 5 |

`CatalogRestClient` also declares search, filter, and list endpoints that the write paths use for lookups
(`/v1/folders/search`, `/v1/folders/filter`, `/v2/folders/list`, `/v1/systems/search`, `/v1/systems/filter`).
`/v1/folders/search` is part of the idempotent chain create (4.1); the rest are read-only.

## 9. MCP interface agreement (proposal)

This section proposes a catalog MCP server that wraps every operation in sections 2 to 8. The wrapper changes no logic:
each `CatalogRestClient` and `CatalogImportRestClient` method becomes either an MCP tool (writes, and reads that send a
request body) or an MCP resource (reads that need only ids). Everything ai-service decides today stays in ai-service
and calls the tools and resources one at a time. Section 9.2 lists those parts, and 9.8 is the delivery plan.

### 9.1 Rules

| Topic | Agreement |
|---|---|
| Coverage | All 55 methods of the two REST clients are wrapped: 27 write tools (9.3), 5 read tools (9.4), and 23 resources (9.5). No operation is left on direct REST. |
| Tool names | The method name in `snake_case`: `createChain` is `create_chain`. |
| Tool input | The method parameters, under the same names. Path and query parameters become top-level fields. A request body becomes the fields of the request record (for example `name`, `description`, `labels`, `parentId` for `CatalogCreateChainRequest`). |
| Tool result | The JSON the catalog returns, unchanged, as `structuredContent` and as text. A method that returns `void` returns an empty object. |
| Resources | One URI template per read method, with the same ids and query parameters as the REST path. MIME type `application/json`, except `get_model_source`, which is `text/plain`. The content is the JSON the catalog returns, unchanged. |
| Errors | See 9.7. A non-2xx catalog response is passed through with its status code and its body. The server adds no error codes and no error shape. |
| Timeouts and retries | The server does not retry. The retry and timeout policy stays on the ai-service gateway methods, copied from the REST clients: no retry on `create_*`, `copy_chain`, `duplicate_chain`, `create_deployment`, and `update_element`; a 10-second timeout; two retries with a 200 ms delay and the circuit breaker on everything else. |
| Authentication | The static bearer token `qip.ai.catalog.token` (`CATALOG_TOKEN`) that `CatalogBearerTokenFilter` adds to `CatalogRestClient` calls. See 9.9. |
| Annotations | Resources and read tools are read-only. `delete_*` tools set `destructiveHint`. |

### 9.2 What stays in ai-service

These parts decide what to call and in which order. They are not catalog operations, so no tool wraps them. They call
the tools and resources listed.

| Part | Where | Calls |
|---|---|---|
| Idempotent chain create: search by the attempt label, fail on more than one match, create when none is found | `CatalogChainPublicationService` | `search_folder_items`, `create_chain` |
| Merge of a patch with the current element, `httpMethodRestrict` normalization, read-back after a timeout | `ChainPlanPropertiesMaterializer`, `CatalogElementWrites`, `HttpMethodRestrictCatalogShape` | resource `elements/{elementId}`, `update_element` |
| Extracting the id of a created element from the diff | `CatalogElementWrites.extractCreatedElementId` | `create_element` |
| Walking a folder path and creating each missing level | `CatalogFolders` | `list_folder`, `create_folder` |
| Polling a deployment until it settles (section 12 moves this into `deploy_chain` and `get_deployment_status`) | `DeployChainScenario.pollDeploymentStatus` | resource `chains/{chainId}/deployments` |
| Polling an import until it is done | `CatalogSpecificationImporter` | resource `imports/{importId}` |
| Effective logging properties: custom, then Consul default, then catalog default | `DeployChainScenario` | resource `chains/{chainId}/logging`, `update_logging_properties` |
| Graph apply: skeleton, properties, connections, removals, adoption of generated children | `CatalogGraphMaterializer` and the four `ChainPlan*Materializer` classes, `UnclaimedGeneratedChildRemover` | `create_element`, `update_element`, `create_connection`, `delete_elements`, `delete_dependencies`, `transfer_elements`, and the element and dependency resources |
| Compensating undo of a failed edit | `ChainPatchWriter` | `transfer_elements`, `delete_elements`, `delete_dependencies`, `update_element`, resource `elements/{elementId}` |
| Worker-thread entry points of the pipeline | `CatalogMutationGateway`: `resolveOrCreateChain`, `applyGraph`, `importApiHubSpecification`, `importUploadedSpec` | the rows above |
| The three agent tools | `CatalogElementWriteTools` (`createElement`, `updateElement`, `listElements`) | `create_element`, `update_element`, and the two element resources |

A composite tool such as `apply_chain_graph` would move this logic into the server. That changes where the logic runs,
so it is outside this wrapper. If it is wanted, it is a separate change that starts after phase 6.

### 9.3 Write tools

Result types such as `ChainDto` and `ChainDiffDto` are the records declared in `CatalogRestClient`. `Label` is
`CatalogChainLabel(name, technical)`.

#### Chains

| Tool | REST call | Input | Result |
|---|---|---|---|
| `create_chain` | `POST /v1/chains` | `name`, `description`, `businessDescription`, `assumptions`, `outOfScope`, `labels[Label]`, `parentId` | `ChainDto` |
| `update_chain` | `PUT /v1/chains/{chainId}` | `chainId`, `name`, `description`, `businessDescription`, `assumptions`, `outOfScope`, `labels[Label]` | `ChainDto` |
| `delete_chain` | `DELETE /v1/chains/{chainId}` | `chainId` | empty |
| `copy_chain` | `POST /v1/chains/{chainId}/copy` | `chainId`, `targetFolderId` | `ChainDto` |
| `duplicate_chain` | `POST /v1/chains/{chainId}/duplicate` | `chainId` | `ChainDto` |
| `move_chain` | `POST /v1/chains/{chainId}/move` | `chainId`, `targetFolderId` | `ChainDto` |

#### Folders

| Tool | REST call | Input | Result |
|---|---|---|---|
| `create_folder` | `POST /v2/folders` | `parentId`, `name`, `description` | `FolderItemDto` |
| `update_folder` | `PUT /v2/folders/{folderId}` | `folderId`, `parentId`, `name`, `description` | `FolderItemDto` |
| `delete_folder` | `DELETE /v2/folders/{folderId}` | `folderId` | empty |
| `move_folder` | `POST /v2/folders/move` | `id`, `targetId` | `FolderItemDto` |

#### Elements and connections

| Tool | REST call | Input | Result |
|---|---|---|---|
| `create_element` | `POST /v1/chains/{chainId}/elements` | `chainId`, `type`, `parentElementId`, `swimlaneId` | `ChainDiffDto` |
| `update_element` | `PATCH /v1/chains/{chainId}/elements/{elementId}` | `chainId`, `elementId`, `body` (the patch object ai-service builds: `name`, the whole `properties` map, and the placement fields) | `ChainDiffDto` |
| `delete_elements` | `DELETE /v1/chains/{chainId}/elements` | `chainId`, `elementsIds[]` (roots only) | `ChainDiffDto` |
| `transfer_elements` | `POST /v1/chains/{chainId}/elements/transfer` | `chainId`, `parentId`, `swimlaneId`, `elements[]` | `ChainDiffDto` |
| `create_connection` | `POST /v1/chains/{chainId}/dependencies` | `chainId`, `from`, `to` | `ChainDiffDto` |
| `delete_dependencies` | `DELETE /v1/chains/{chainId}/dependencies` | `chainId`, `dependenciesIds[]` | `ChainDiffDto` |

#### Snapshots, deployments, logging, Kafka topics

| Tool | REST call | Input | Result |
|---|---|---|---|
| `create_snapshot` | `POST /v1/catalog/chains/{chainId}/snapshots` | `chainId` | `SnapshotDto`. A chain that fails catalog verification returns status 400 |
| `create_deployment` | `POST /v1/catalog/chains/{chainId}/deployments` | `chainId`, `domain`, `snapshotId` | `DeploymentDto` |
| `delete_deployment` | `DELETE /v1/catalog/chains/{chainId}/deployments/{deploymentId}` | `chainId`, `deploymentId` | empty |
| `update_logging_properties` | `POST /v1/chains/{chainId}/properties/logging` | `chainId`, `sessionsLoggingLevel`, `logLoggingLevel`, `logPayload[]`, `dptEventsEnabled`, `maskingEnabled` | empty |
| `create_maas_kafka_topic` | `POST /v1/maas-actions/kafka` | `namespace`, `topicClassifierName` | empty |

#### Systems, environments, specifications, MCP systems

| Tool | REST call | Input | Result |
|---|---|---|---|
| `create_system` | `POST /v1/systems` | `name`, `type`, `description`, `labels[Label]` | `SystemDto` |
| `create_environment` | `POST /v1/systems/{systemId}/environments` | `systemId`, `name`, `address` | `EnvironmentDto` |
| `update_environment` | `PUT /v1/systems/{systemId}/environments/{environmentId}` | `systemId`, `environmentId`, `name`, `address`, `sourceType`, `properties` (JSON) | `EnvironmentDto` |
| `import_specification_group` | `POST /v1/specificationGroups/import` | `systemId`, `name`, `protocol`, `contentBase64`, `fileName` | `ImportSpecificationDto` |
| `import_specification` | `POST /v1/import` | `specificationGroupId`, `contentBase64`, `fileName` | `ImportSpecificationDto` |
| `create_mcp_system` | `POST /v1/catalog/mcp-system` | `name`, `identifier`, `description` | `CatalogMcpSystemDto` |

The two import calls are `multipart/form-data` today: `SpecificationFileForm` carries a `File` in the part `files`, and
`CatalogSpecificationImporter` writes the uploaded bytes to a temporary file named after `fileName` (default
`openapi.json`). MCP carries JSON, so the tool takes the same bytes as `contentBase64`, and the server rebuilds the
multipart request with the file name. Base64 keeps the bytes identical to what `UploadedSpecAutoImporter` reads from
object storage. This is the only place where a tool input differs from the method input.

### 9.4 Read tools

These five reads send a request body, so a resource URI cannot express them. They are tools with `readOnlyHint`.

| Tool | REST call | Input | Result |
|---|---|---|---|
| `search_folder_items` | `POST /v1/folders/search` | `searchCondition` (not blank) | `FolderItemDto[]` |
| `filter_folder_items` | `POST /v1/folders/filter` | `filters[{column, condition, value}]` | `FolderItemDto[]` |
| `list_folder` | `POST /v2/folders/list` | `folderId`, `filters[]` | `FolderItemDto[]` |
| `search_systems` | `POST /v1/systems/search` | `searchCondition` | `SystemDto[]` |
| `filter_systems` | `POST /v1/systems/filter` | `filters[{column, condition, value}]` | `SystemDto[]` |

The filter field is `column` in JSON. The Java record `FilterDto` names it `feature` and maps it with
`@JsonProperty("column")`, and a request that says `feature` fails inside the catalog's filter builder.

### 9.5 Resources

Each resource is one URI template for one `GET`. A client reads it with `resources/read`. The template variables are
the REST path ids and query parameters, so the server maps a read to the REST call without any other input.

| URI template | REST call | Result |
|---|---|---|
| `catalog://chains/{chainId}` | `GET /v1/chains/{chainId}` | `ChainDto` |
| `catalog://chains/{chainId}/snapshots` | `GET /v1/catalog/chains/{chainId}/snapshots` | `SnapshotDto[]` |
| `catalog://chains/{chainId}/deployments` | `GET /v1/catalog/chains/{chainId}/deployments` | `DeploymentDto[]` |
| `catalog://chains/{chainId}/logging` | `GET /v1/chains/{chainId}/properties/logging` | `ChainLoggingPropertiesSetDto` |
| `catalog://chains/{chainId}/elements` | `GET /v1/chains/{chainId}/elements` | `CatalogElementResponseDto[]` |
| `catalog://chains/{chainId}/elements/{elementId}` | `GET /v1/chains/{chainId}/elements/{elementId}` | `CatalogElementResponseDto` |
| `catalog://chains/{chainId}/elements/type/{type}` | `GET /v1/chains/{chainId}/elements/type/{type}` | `CatalogElementResponseDto[]` |
| `catalog://chains/{chainId}/dependencies` | `GET /v1/chains/{chainId}/dependencies` | `CatalogDependencyDto[]` |
| `catalog://domains` | `GET /v1/catalog/domains` | `DomainDto[]` |
| `catalog://mcp-systems` | `GET /v1/catalog/mcp-system` | `CatalogMcpSystemDto[]` |
| `catalog://library/{name}` | `GET /v1/library/{name}` | `CatalogElementDescriptorDto` |
| `catalog://systems/{systemId}` | `GET /v1/systems/{systemId}` | `SystemDto` |
| `catalog://systems/{systemId}/environments` | `GET /v1/systems/{systemId}/environments` | `EnvironmentDto[]` |
| `catalog://systems/{systemId}/specification-groups` | `GET /v1/specificationGroups?systemId=` | `SpecificationGroupDto[]` |
| `catalog://systems/{systemId}/specifications` | `GET /v1/models?systemId=` | `SpecificationDto[]` |
| `catalog://models/{modelId}` | `GET /v1/models/{modelId}` | `SpecificationDto` |
| `catalog://models/{modelId}/source` | `GET /v1/models/{modelId}/source` | the specification text |
| `catalog://models/{modelId}/operations{?offset,count,searchFilter}` | `GET /v1/operations?modelId=&offset=&count=&searchFilter=` | `OperationDto[]` |
| `catalog://operations/{operationId}` | `GET /v1/operations/{operationId}` | `OperationDto` |
| `catalog://operations/{operationId}/schemas{?mode}` | `GET /v1/operations/{operationId}/schemas` | `OperationSchemaMapsDto` |
| `catalog://operations/{operationId}/schemas/request{?contentType}` | `GET /v1/operations/{operationId}/schemas/request` | JSON schema |
| `catalog://operations/{operationId}/schemas/response{?contentType,responseCode}` | `GET /v1/operations/{operationId}/schemas/response` | JSON schema |
| `catalog://imports/{importId}` | `GET /v1/import/{importId}` | `ImportSpecificationDto` |

The URIs are new names. Nothing in the code defines them. A resource has no `isError` flag, so a failed read returns a
JSON-RPC error (9.7).

### 9.6 Mapping from current operations

| Current operation (section) | Tools | Resources |
|---|---|---|
| Agent `createElement`, `updateElement`, `listElements` (2) | `create_element`, `update_element` | `elements`, `elements/{elementId}` |
| Create the chain (4.1) | `search_folder_items`, `create_chain` | none |
| Create the folder path (4.1, 7.1) | `list_folder`, `create_folder` | none |
| Apply a graph: skeleton, properties, connections, removals (4.2) | `create_element`, `update_element`, `create_connection`, `delete_elements`, `delete_dependencies`, `transfer_elements`, `delete_chain` | `elements`, `elements/{elementId}`, `dependencies` |
| Undo of a failed edit (`ChainPatchWriter`) | `transfer_elements`, `delete_elements`, `delete_dependencies`, `update_element` | `elements/{elementId}` |
| Create or reuse a service, environment, specification (5) | `search_systems`, `filter_systems`, `create_system`, `create_environment`, `update_environment`, `import_specification_group`, `import_specification` | `systems/{systemId}`, `environments`, `specification-groups`, `specifications`, `models/{modelId}/source`, `imports/{importId}` |
| Bind a service call to an operation | none | `systems/{systemId}`, `models/{modelId}`, `operations/{operationId}`, the three schema resources, `models/{modelId}/operations` |
| Load element descriptors | none | `library/{name}` |
| Create an MCP system (5) | `create_mcp_system` | `mcp-systems` |
| Chain and folder list actions (6.1) | `update_chain`, `move_chain`, `copy_chain`, `duplicate_chain`, `delete_chain`, `update_folder`, `move_folder`, `delete_folder`, `filter_folder_items` | `chains/{chainId}` |
| Snapshot, deploy, undeploy, logging, Kafka topic (6.2) | `create_snapshot`, `create_deployment`, `delete_deployment`, `update_logging_properties`, `create_maas_kafka_topic`, `search_folder_items` | `snapshots`, `deployments`, `logging`, `domains`, `elements`, `chains/{chainId}` |
| Open-chain context | none | `chains/{chainId}`, `snapshots`, `deployments`, `elements`, `dependencies` |

### 9.7 Errors

What the catalog returns today, read from `GlobalExceptionHandler` and the ai-service client:

- Every failure is a status code plus one JSON body, `ExceptionDTO`: `serviceName`, `errorMessage`, `errorDate`, and
  `details` (an object or null).
- A rejected element property is a plain 400. `ElementService.validateElementProperties` throws
  `ElementValidationException` (a `ChainModificationException`) with a message such as `Value not found for <name>` or
  `Invalid Value for <name>`. The body has no error code and no property path field.
- Other statuses: 404 for a missing entity, 409 for an existing entity, 400 for most business failures, 500 for the
  rest. A missing specification returns 404 with an empty body.
- An import that raised a warning returns 200 with an `ExceptionDTO` body. The wrapper passes it through as a success.

ai-service tells failures apart by status only. `CatalogResponseExceptionMapper` turns 4xx other than 429 into
`CatalogNonRetryableResponseException`, which carries the body and offers `catalogErrorMessage()` (the parsed
`errorMessage`). Everything else, 429 and 5xx included, becomes a plain `WebApplicationException`. The update-element
repair loop counts any 400 or 422 (`CatalogToolSupport.isRetryableCatalogClientError`). The constant
`CODE_CATALOG_SCHEMA_VALIDATION_ERROR` is declared in `CatalogToolResult` and no code returns it.

The agreement follows from that:

| Case | Tool result | Resource read |
|---|---|---|
| Catalog returns 2xx | The body as `structuredContent` | The body as the resource content |
| Catalog returns a non-2xx status | `isError=true`, `structuredContent` = `{ "httpStatus": <int>, "body": <catalog body as JSON, text, or null> }` | JSON-RPC error with `data` = `{ "httpStatus": <int>, "body": ... }` |
| The server cannot reach the catalog | JSON-RPC error without `httpStatus`, so the gateway raises the connection or timeout exception the REST client raises today | the same |

The gateway turns `{httpStatus, body}` back into the exceptions above, with the same body, so
`catalogErrorMessage()`, `isRetryableCatalogClientError`, `KnownFailureMapper`, and the materializers keep working
unchanged. No new error code is introduced. The server does not classify a 400.

### 9.8 Plan

Each phase leaves ai-service working. The gateway has the same method signatures as the two REST clients, and a switch
changes the type a class injects and nothing else.

| Phase | Work | Done when |
|---|---|---|
| 0. Decisions | Settle the open points in 9.9: host, library, transport, authentication, exposure to agents | Each point has an answer in this document |
| 1. Server skeleton | Server project with the chosen library and transport. Pass-through client to the catalog REST API. Authentication. The error shape from 9.7. One tool (`create_folder`) and one resource (`catalog://domains`) as the proof | An MCP client creates a folder and reads the domains. A 400 returns `{httpStatus, body}` with the catalog body |
| 2. Write tools | The 27 tools of 9.3, in the order chains, folders, elements and connections, deployments, systems and imports. The import tools rebuild the multipart request | A contract test per tool calls it and compares the catalog call and the result with the REST call |
| 3. Read side | The 5 read tools of 9.4 and the 23 resources of 9.5 | A contract test per resource. The contract test for `filter_*` sends `column` |
| 4. Gateway | `CatalogMcpGateway` in ai-service with every method of `CatalogRestClient` and `CatalogImportRestClient`. It calls the tool or resource of the same name, restores the exceptions from 9.7, and carries the fault-tolerance annotations of the REST clients. The DTO records nested in `CatalogRestClient` move to their own file first, since the REST client cannot be removed while they live in it | The gateway passes the existing `CatalogResponseExceptionMapperTest` and `RestClientTimeoutContractTest` cases, rewritten against it |
| 5. Switch callers | Move the 51 main classes that reference `CatalogRestClient` or `CatalogImportRestClient`, one group per change: element and connection materializers and `ChainPatchWriter`; `CatalogChainPublicationService` and `CatalogFolders`; the chain list and deploy scenarios; the system, environment, and import classes; the read-only callers (`CatalogSystemFinder`, `ChainCatalogFactsService`, `OpenChainTurnContextFactory`, `CatalogOperationsReadCache`, `CatalogElementDescriptorLoader`, `WorkContractMaterial`, and the rest) | Each group's tests pass against a gateway mock. The 81 test files that reference the clients change in the same group as the class they test |
| 6. Remove REST | Delete the two REST clients, `CatalogBearerTokenFilter`, and the `catalog-api` REST client settings once nothing injects them | Search finds no `@RestClient CatalogRestClient`. The full build and the end-to-end suite pass |

Verification for phases 2 and 3: each contract test runs the same input through the REST client and through the MCP
tool or resource against one catalog, and checks that the status and body match, including a failing input. Phase 5
needs the end-to-end suite once per group, since the wrapper must not change any chain that ai-service produces.

### 9.9 Open decisions

The plan assumes the defaults below until you decide otherwise.

| Decision | Default in this plan | Why |
|---|---|---|
| Host | A standalone server that calls the catalog REST API, not code inside `runtime-catalog` | Every catalog rule stays where it is, and the status and body in 9.7 are the catalog's own. Hosting inside `runtime-catalog` is possible; the server would then still call its REST controllers, not the service layer, for the same reason |
| Library and transport | Open | Not derived from any existing MCP code in the repository. Phase 1 needs the answer. The ai-service client must support tools, resources and resource templates, so check that before choosing |
| Authentication | The MCP client sends the static bearer token on every call, and the server forwards it to the catalog | `CatalogRestClient` sends it today, and `CatalogImportRestClient` sends none, so the import calls gain a header. Confirm that the catalog accepts it |
| Specification size | `contentBase64`, no new limit | ai-service accepts request bodies up to 50 MB (`quarkus.http.limits.max-body-size`), and base64 adds about a third to a specification. Phase 2 checks the largest specification in the test corpus against the transport's message limit |
| Exposure to agents | Not exposed. The agent keeps its three tools in `CatalogElementWriteTools`, backed by the gateway | They carry logic (merge, repair counter, `CaptureValidationException`). Exposing 32 tools and 23 resources to a model needs its own allowlist and is a separate change |
| Composite tools | Not in this plan | See 9.2 |

## 10. Knowledge base MCP interface (proposal)

ai-service reads a second data source besides the catalog: the knowledge sidecar. It is a Python FastAPI service
(`ai-service/knowledge-sidecar`) that serves two read-only corpora over REST, and ai-service reaches it through
`KnowledgeSidecarApi`. This section wraps it the same way section 9 wraps the catalog: no new behavior, one tool or
resource per sidecar endpoint. The sidecar has no write endpoints.

### 10.1 What exists today

| Corpus | Content | Storage and retrieval | ai-service users |
|---|---|---|---|
| Private knowledge package (`QIP_KNOWLEDGE_PATH`, default `/knowledge`) | Canonical knowledge objects: skills, patterns, element contracts, with relations | Rows from `lancedb/knowledge_objects.jsonl`, loaded into memory by `LanceDbProvider`. The native `lancedb` library is not required. Lookups are by id, by type filter, by relation, and by a bounded context query | `SidecarKnowledgeClient`, `DefaultKnowledgeContextProvider`, `RequirementDiscoveryKnowledgeTool` |
| Public documentation (`QIP_DOCUMENTATION_PATH`, default `/documentation`) | Product manuals split into sections | A LanceDB table `sections` opened from `<root>/index`. Search is LanceDB full-text search (`query_type="fts"`) | `DocumentationTools` |

Neither corpus is searched by vector today. The sidecar reports a `vector` capability when the package manifest names an
embedding model, but no query uses it, and ai-service has no `EmbeddingModel` or `EmbeddingStore` call. 10.8 treats
vector search as an open decision, outside this wrapper.

### 10.2 Rules

| Topic | Agreement |
|---|---|
| Coverage | All 9 endpoints of `KnowledgeSidecarApi`: 6 read tools (10.3) and 3 resources (10.4) |
| Tool names | The sidecar path in `snake_case`: `/v1/query/exact` is `query_exact`. The Java method names (`exact`, `filter`, `context`) are too generic to stand alone on a server |
| Tool input | The request record fields, under the same names, with the same limits the sidecar enforces |
| Tool result | The sidecar JSON, unchanged, as `structuredContent` and as text |
| Errors | The same pass-through as 9.7: a non-2xx response becomes `isError=true` with `{httpStatus, body}`. The sidecar body is `{code, message, retryable}` with the codes of `SDK_ERROR_MAP` (`KNOWLEDGE_NOT_FOUND` 404, `KNOWLEDGE_TEMPORARILY_UNAVAILABLE` 503, `KNOWLEDGE_INVALID_REQUEST` 400, `KNOWLEDGE_RUNTIME_CONTRACT_FAILURE` 503) |
| Pinning | Every query carries `expectedPackageChecksum` or `expectedChecksum`. The sidecar rejects a stale checksum. The server forwards the field and does not resolve it |
| Timeouts | Connect 2 s and read 10 s, as `quarkus.rest-client.knowledge-sidecar.*` today. The server does not retry |
| Annotations | Every tool and resource is read-only |

### 10.3 Read tools

These endpoints are `POST` with a body, so they are tools with `readOnlyHint`.

| Tool | Sidecar call | Input | Result |
|---|---|---|---|
| `query_exact` | `POST /v1/query/exact` | `expectedPackageChecksum`, `id` | `{packageRef, object}` |
| `query_filter` | `POST /v1/query/filter` | `expectedPackageChecksum`, `type`, `limit` (1–100, default 20) | `{packageRef, objects[]}` |
| `query_relations` | `POST /v1/query/relations` | `expectedPackageChecksum`, `id`, `kinds[]` | `{packageRef, relations[]}` |
| `query_context` | `POST /v1/query/context` | `expectedPackageChecksum`, `requestText`, `capabilityId`, `phase`, `elementTypes[]`, `maxObjects` (1–50, default 12), `maxChars` (1–100000, default 20000) | `{packageRef, capabilities[], objects[], contentChars}` |
| `search_documentation` | `POST /v1/documentation/search` | `expectedChecksum`, `query` (1–2000 characters), `elementTypes[]`, `limit` (1–50, default 5) | `{checksum, results[{id, path, title, headingPath, url, snippet, startByte, endByte}]}` |
| `read_documentation` | `POST /v1/documentation/read` | `expectedChecksum`, `id`, `cursor`, `maxBytes` (1–64000, default 12000) | `{checksum, id, path, title, url, headingPath, startByte, endByte, text, context, complete, nextCursor}` |

### 10.4 Resources

| URI template | Sidecar call | Result |
|---|---|---|
| `knowledge://package` | `GET /v1/package` | `{packageRef}` of the active package |
| `knowledge://documentation/manifest` | `GET /v1/documentation/manifest` | `{schemaVersion, checksum, documentCount, sectionCount}` |
| `knowledge://health/ready` | `GET /v1/health/ready` | `{status, packageRef}` |

`GET /v1/health/live` is the container probe and is not wrapped. The URIs are new names. A failed read returns a
JSON-RPC error with `{httpStatus, body}`, as in 9.7.

### 10.5 What stays in ai-service

| Part | Where | Calls |
|---|---|---|
| Choosing the package for a conversation: the run's pinned package, else the active one | `DefaultKnowledgeContextProvider` | `knowledge://package` |
| Pinning the documentation corpus per consultation turn, and recording each read as an artifact | `DocumentationTools` | `knowledge://documentation/manifest`, `search_documentation`, `read_documentation` |
| Checking that a response names the package that was asked for, and the documentation checksum | `SidecarKnowledgeClient.verifyIdentity`, `verifyDocumentationChecksum` | none |
| Mapping a failure to `KnowledgeFailureKind` | `SidecarKnowledgeClient.mapFailure` | none |
| Bounded requirement lookup: 8 objects, 12000 characters, the answer text | `RequirementDiscoveryKnowledgeTool` | `query_context` |
| The two agent tools, their wording, and the lookup budgets (`qip.ai.*.max-*-calls`) | `DocumentationTools`, `qip.ai.pattern-selector.*`, `qip.ai.compiler-skill.*` | `search_documentation`, `read_documentation`, `query_exact`, `query_filter`, `query_relations`, `query_context` |
| Readiness of the `/q/health/ready` endpoint | `KnowledgeSidecarReadinessCheck` | `knowledge://health/ready`, `knowledge://documentation/manifest` |

### 10.6 Mapping from current operations

| Current operation | Tool or resource |
|---|---|
| `KnowledgeClient.exact` | `query_exact` |
| `KnowledgeClient.filter` | `query_filter` |
| `KnowledgeClient.relations` | `query_relations` |
| `KnowledgeClient.context` | `query_context` |
| `documentationManifest` | `knowledge://documentation/manifest` |
| `searchDocumentation` | `search_documentation` |
| `readDocumentation` | `read_documentation` |
| `activePackage` | `knowledge://package` |
| Readiness probe | `knowledge://health/ready` |

### 10.7 Plan

| Phase | Work | Done when |
|---|---|---|
| 0. Decisions | Settle 10.8 together with 9.9: host, transport, authentication | Each point has an answer |
| 1. Server | Pass-through server for the 6 tools and 3 resources, with the error shape of 10.2. Where it runs follows the host decision | An MCP client reads the package and runs a documentation search |
| 2. Contract tests | Per tool and resource, run the same input through the REST client and through MCP against one sidecar, and compare status and body, including a stale checksum | All 9 pass |
| 3. Gateway | `KnowledgeMcpGateway` with every method of `KnowledgeSidecarApi`, mapping `{httpStatus, body}` back to the exceptions `SidecarKnowledgeClient.mapFailure` expects | `SidecarKnowledgeClientTest` passes against it |
| 4. Switch callers | The classes that inject `@RestClient KnowledgeSidecarApi`: `SidecarKnowledgeClient`, `DefaultKnowledgeContextProvider`, `KnowledgeSidecarReadinessCheck`. Tests: `SidecarKnowledgeClientTest`, `PolicyChoiceNativeIT` | The end-to-end suite passes with the same answers and citations |
| 5. Remove REST | Delete `KnowledgeSidecarApi` and the `knowledge-sidecar` REST client settings | Search finds no `@RestClient KnowledgeSidecarApi` |

### 10.8 Open decisions

| Decision | Default in this plan | Why |
|---|---|---|
| Server | The sidecar serves the MCP endpoint itself. A separate server that calls its REST API is the alternative | The sidecar already owns both corpora and the checksum checks. Whether it shares an endpoint with the catalog tools of section 9 is open |
| Vector search | Not in this plan | No query uses vectors today. Adding semantic search is new behavior: it needs an embedding model, an index built into the package, and a ranking decision. `application.properties` names `LLM_EMBEDDING_MODEL`, but no code uses it. Say if you want a separate plan |
| Exposure to agents | Not exposed directly. The agent keeps `searchDocumentation`, `readDocumentation` and `searchRequirementKnowledge`, backed by the gateway | They carry pinning, recording, and budgets |
| Authentication | None today. The sidecar is colocated and ai-service sends no header | Confirm whether the MCP endpoint needs one |

## 11. Knowledge retrieval tools modeled on the IDE queries (proposal)

Section 10 wraps the sidecar as it is. This section is different: it changes how ai-service retrieves knowledge. The
model is the IDE retrieval in `cip-ai/cip-apm-skills` (`cip-knowledge-context-loader/scripts/query-runtime.mjs`). The
goal is that an agent in ai-service gets the same objects for the same request as an agent in the IDE, including
patterns and anti-patterns. I read both implementations. I did not run either of them, and I did not read the compiled
knowledge export.

### 11.1 What the IDE does

`query-runtime.mjs` has five commands. Three are retrieval, and none of them returns an object body.

| Command | Input | Result | Needed in ai-service |
|---|---|---|---|
| `query` | `--request` (verbatim), `--limit` (default 5), `--why`, `--no-rerank` | `capabilities`, `knowledge_objects[{id, title, type}]`, `object_count`, `objects_matched`, `unmatched_tokens`, `ranking{mode, model, note}`, `why` | Yes: `knowledge_query` |
| `health` | `--export`, `--db` | `status`, `objects`, `expected_objects`, `manifest_checksum`, `knowledge_version`, `source`, `native_lancedb`, `fallback` | Covered by 10.4 |
| `certification` | `--export` | `status`: `CERTIFIED`, `NOT_CERTIFIED` or `UNKNOWN` | Covered by 10.4 |
| `invocation` | `--skill` or `--request` | Script path, `npm install` and exit codes of a `cip-conf-*-generator` skill | No: it describes IDE scripts |
| `doctor` | none | Install diagnostics | No |

`query` returns more than the knowledge ids, and ai-service does not need all of it:

- `intent` is a keyword heuristic. The skills say never to decide on it, so the tool does not return it.
- `project_facts` and `project_plane` read a second table built from the user's repository. ai-service has no such
  table: it reads existing chains from the catalog.
- `generator_invocation` is a lookup over IDE skill assets.

The skills read the list as ids. Each skill declares `capabilities`, `required-ids` and `forbidden` in its metadata, and
it takes the objects it names from the package by id. `cip-knowledge-pattern-selector` declares
`required-ids: [GP-01 … GP-07]` and `forbidden: [anti-patterns]`. `cip-utility-scope-chain` detects AP-01 to AP-12.
I did not find the IDE command that returns the text behind an id. The sidecar already has it: `query_exact`.

### 11.2 How the sidecar differs today

Both use the same idea: request words select capabilities, and capabilities select objects. The details differ.

| Step | IDE (`resolve` in `query-runtime.mjs`) | Sidecar (`RuntimeContext.context` in `runtime.py`) |
|---|---|---|
| Request words to capabilities | Exact match, shared stem, camelCase part, prefix or suffix, and a synonym map. Weights 1, 0.9, 0.7, 0.6 | Exact token match against the capability index. The `GENERATOR` and `VALIDATOR` phases add fixed tokens |
| Stop words | A list of function words that never match | No stop-word list in `context()` |
| Object score | Sum over matched capabilities of weight × IDF, so a capability on most objects counts less | Number of matched capabilities that contain the object |
| Vector re-rank | Reciprocal-rank fusion with all-MiniLM-L6-v2 (384 dimensions) when the rows carry vectors and the model is installed. Otherwise `lexical only`, which is accepted | None |
| Result size | Up to `limit` × 4 objects, at most 2 `Example` objects | Up to `maxObjects` (default 12) and `maxChars` (default 20000), at most 2 `Example` objects |
| Type filter | None in the command. The skill's `forbidden` list is applied by the caller | None |
| Words nothing matched | Returned as `unmatched_tokens` | Not returned |
| Explanation | `--why`: capability → object → score | None |
| Source of capabilities | `metadata.capabilities` on each object | Files `capabilities/capability-catalog.yaml`, `capability-index.yaml`, `capability-relations.yaml` |

So the same request can return different objects in the two places. The last row is the one to check first: if the two
capability sources disagree, no ranking change makes them match.

### 11.3 Tools

Two tools, one per thing the IDE flow does: find ids for a request, then take the objects by id. They sit beside the
tools of section 10 and replace none of them. `query_context` keeps its current behavior until its callers move.

| Tool | Models | Input | Result |
|---|---|---|---|
| `knowledge_query` | IDE `query` | `expectedPackageChecksum`, `request`, `limit` (default 5), `types[]` (optional), `excludeTypes[]` (optional), `why` (default false), `rerank` (default true) | `{packageRef, capabilities[], objects[{id, title, type}], objectCount, objectsMatched, unmatchedTokens[], ranking{mode, model, note}, why}` |
| `knowledge_get` | The skills reading objects by id, or a whole id family by prefix | `expectedPackageChecksum`, `ids[]`, `prefixes[]` (id prefixes ending in a hyphen, such as `GRA-CP-`); at least one, no limit on how many | `{packageRef, objects[], missing[]}`. Objects are the canonical form of `query_exact`, with the body |

Rules:

- `request` is passed on as the user wrote it. The tool does not paraphrase or classify it.
- `limit` has the IDE meaning: the result holds up to `limit` × 4 objects. 11.7 asks whether to keep that.
- `types` and `excludeTypes` take the object types of the knowledge model (`Pattern`, `AntiPattern`, `Standard`,
  `Example`, `ValidatorRule` and so on). They are the only addition to the IDE command. They exist so a caller can
  state the `forbidden` list of its skill. The tool applies no default exclusion.
- `knowledge_get` lists unknown ids, and prefixes that match no object, in `missing` and does not fail. `query_exact` fails with `KNOWLEDGE_NOT_FOUND` for
  one unknown id.
- Pinning, errors and timeouts follow 10.2. Both tools are read-only. The result keeps the IDE field names in
  `camelCase`.
- Listing every object of one type needs no new tool: `query_filter` with `type=AntiPattern` does it.

### 11.4 How the calls fit the IDE skills

| Task | Calls | IDE skill it follows |
|---|---|---|
| Context for generation or planning | `knowledge_query(request)`, then `knowledge_get` for the ids the prompt needs | `cip-knowledge-context-loader` |
| Pattern selection | `knowledge_query(request, types=[Pattern])`, or `knowledge_get` with the golden pattern ids and `prefixes=[GRA-CP-]` for the composite patterns. `excludeTypes=[AntiPattern]` | `cip-knowledge-pattern-selector` |
| Review of a chain against anti-patterns | `knowledge_query(request, types=[AntiPattern])` or `query_filter(type=AntiPattern)` | `cip-utility-scope-chain` |
| Validation rules | `knowledge_query(request, types=[ValidatorRule, Rule])` | `cip-tool-chain-validator` |

Today ai-service does this in one call, `query_context`, and the object bodies arrive inside it. With the new tools it
is two calls. The prompt assembly in `CompilerSkillContextBuilder` stays the same after the switch.

### 11.5 Where the logic lives

The ranking has to run next to the data, so it lives in the sidecar. The IDE script cannot be reused there: it is
Node, and the sidecar image is Python.

- Port `matchCapabilities`, `resolve` and the stop and synonym lists into a new module under
  `knowledge-sidecar/src/qip_knowledge_sidecar/`. `vendor/cip-runtime` is a read-only copy of the upstream SDK and is
  not edited.
- Vector re-rank is a later, optional step. The IDE accepts `lexical only`, and so does this plan. Re-rank needs the
  same embedding model in Python and vectors in the package rows. Neither is confirmed.

### 11.6 Plan

| Phase | Work | Done when |
|---|---|---|
| 0. Verify | Answer the first three rows of 11.7 against the real export | Each has an answer |
| 1. Baseline | Run the 25 labelled requests of `retrieval-eval.requests.json` through `query-runtime.mjs query --no-rerank` on the export. Record the ranked ids per request and recall@5 and MRR from `retrieval-eval.mjs` | The numbers are stored next to the requests |
| 2. Port | The lexical `resolve` in the sidecar, behind `knowledge_query`, with `types` and `excludeTypes` | For all 25 requests the sidecar returns the same ids in the same order as phase 1, or each difference is explained |
| 3. Tools | `knowledge_query` and `knowledge_get` on the MCP endpoint of section 10, with the pass-through rules of 10.2 | An MCP client runs the 25 requests and reads the objects |
| 4. Gateway and callers | Add both tools to `KnowledgeMcpGateway`. Move `CompilerSkillContextBuilder.appendRuntimeContextPackage` and `RequirementDiscoveryKnowledgeTool` from `query_context` to the two tools | The end-to-end suite passes. Quality is no worse than phase 1 on the same requests |
| 5. Pattern and anti-pattern use | Decide who calls which tool in 11.4, then wire it. This is the step that changes agent behavior | The decision is recorded in 11.7 |
| 6. Optional re-rank | Only if 11.7 says yes: embeddings in Python, vectors in the package, fusion as in the IDE | Recall@5 and MRR are above the lexical numbers of phase 1 |

### 11.7 Open decisions

| Decision | Default in this plan | Why |
|---|---|---|
| Ids of the golden patterns | Unverified | The pattern selector's load step names `GP-01 … GP-07` (`knowledge_get` ids), and `SelectedPatternTool` accepts `^GP-0[1-7]$`. The IDE example package lists ids like `CIP:PAT-000232` with the title `TP-03: Kafka Trigger`. If `GP-nn` is a title prefix and not an id, `knowledge_get` cannot take it. Check in phase 0 |
| Capability source | Unverified | IDE reads `metadata.capabilities`, the sidecar reads three capability files. Check that both give the same object-to-capability map for the same export |
| Same export in both places | Assumed | The IDE reads `objects.jsonl.gz`. The sidecar reads `knowledge_objects.jsonl` of the mounted package. Compare the package checksums or the object counts |
| Fields left out of `query` | `intent`, `project_*`, `generator_invocation` | See 11.1. Say if you want any of them |
| `limit` meaning | The IDE meaning, up to `limit` × 4 objects | It makes the 25-request comparison exact. A plain maximum is clearer but changes the numbers |
| `query_context` | Kept until phase 4, then removed from ai-service callers | One retrieval path afterwards. The sidecar endpoint can stay for other clients |
| Type filter default | No default exclusion | The IDE leaves the choice to each skill. A default for the pattern selector belongs in phase 5, not in the tool |
| Re-rank | Not in phases 1–5 | Adds a Python embedding dependency and needs vectors in the package. The IDE also runs `lexical only` when they are missing |
| Exposure to agents | Not exposed directly, as in 10.8 | The agent tools carry pinning, recording and budgets |

## 12. Deployment, status and troubleshooting tools (proposal)

Section 9 wraps the deployment calls one to one: `create_deployment`, `delete_deployment` and the resource
`catalog://chains/{chainId}/deployments`. That is not enough for an agent that has to deploy a chain, say whether the
deployment worked, and say why not. The status rule, the polling and the failure evidence are inside
`DeployChainScenario` today. This section moves the reusable part into tools. Unlike sections 9 and 10, it is not a pure
wrapper: three tools combine several catalog calls. I read the ai-service code and the controller signatures of the
catalog. I did not run a deployment, and I did not read the request parameters of the catalog endpoints marked
"unread" below.

### 12.1 What exists today

| Need | Where | What it does |
|---|---|---|
| Deploy | `DeployChainScenario.deployResolved`, `applyDeploy` | Lists the deployments of the chain. If the domain already has one, asks to redeploy, deletes it (`delete_deployment`), then calls `create_deployment` |
| Settle | `pollDeploymentStatus` | Lists the deployments, takes the one on the domain, stops when the status is `DEPLOYED` or `FAILED` or when `pollTimeoutMillis` passes. The values of `pollTimeoutMillis` and `pollDelayMillis` are constructor arguments that I did not trace |
| Status of the chain | `reportStatus`, `deploymentWatchTarget` | Lists the deployments. Watches the one on the `default` domain, else the only live one. Prints each pod and its status |
| Status rule | `catalogStatus` | No pod states: `PROCESSING`. Any pod `FAILED`: `FAILED`. Every pod `DEPLOYED` (at least one present): `DEPLOYED`. Anything else: `PROCESSING` |
| Failure evidence | `runtimeErrors`, `runtimeDiagnostic` | The `error` string of each pod, joined as `pod: error`. It is stored as `PinnedFailure` and reused by the edit flow |
| Missing Kafka topics | `MaasKafkaTopicsFollowUp.isMissingTopicsError`, `offeredTopics` | An error that contains `Failed to get classifier ` or `Kafka topics (` … `) not found` starts the topic flow: read the elements, collect the classifiers, offer `create_maas_kafka_topic` |
| Session logging before deploy | `offerSessionLogging` | Reads the logging properties and writes the session level |

### 12.2 What the catalog offers and ai-service does not use

| Catalog endpoint | Returns | Why it matters for troubleshooting |
|---|---|---|
| `RuntimeDeploymentState` inside `GET /v1/catalog/chains/{chainId}/deployments` | `status`, `error`, `stacktrace`, `suspended` per pod | `RuntimeStateDto` keeps only `status` and `error`. The stack trace and the `suspended` flag are sent and dropped |
| `GET /v1/catalog/chains/{chainId}/deployments/{deploymentId}` | One `DeploymentResponse` | Status of a known deployment without listing the chain |
| `GET /v1/catalog/domains/{domainName}/engines` | Engine pods of the domain | Tells a failed deployment from a domain with no engine |
| `GET /v1/catalog/domains/{domainName}/engines/{engineHost}/deployments` | `EngineDeploymentResponse`: chain, snapshot, `RuntimeDeploymentState` | What one pod reports, from the pod side |
| `GET /v1/catalog/runtime-deployments` | Runtime deployments of all chains on all pods, with `DeploymentInfo` including `chainStatusCode`. Optional `fields` filter. `204` when empty | Status code of a failed deployment, and conflicts with other chains. The shape of `ChainRuntimeDeployment` is unread |
| `GET /v1/catalog/validation/findRouteDeployments` | The deployment that uses a route | Fits an HTTP trigger that fails because the route is taken. The parameters are unread |
| `GET /v1/catalog/live-exchanges`, `POST /v1/catalog/live-exchanges`, `DELETE /v1/catalog/live-exchanges/{podIp}/{deploymentId}/{exchangeId}` | Running sessions of the engines, and a kill call | Runtime problems after a successful deploy. Out of scope for this section |

### 12.3 Added resources (one to one)

These wrap catalog endpoints that ai-service does not call yet. Rules are those of 9.1: unchanged JSON, `204` is passed
on as an empty result, a non-2xx status follows 9.7.

| Resource | REST call |
|---|---|
| `catalog://chains/{chainId}/deployments/{deploymentId}` | `GET /v1/catalog/chains/{chainId}/deployments/{deploymentId}` |
| `catalog://domains/{domainName}/engines` | `GET /v1/catalog/domains/{domainName}/engines` |
| `catalog://domains/{domainName}/engines/{engineHost}/deployments` | `GET .../domains/{domainName}/engines/{engineHost}/deployments` |
| `catalog://runtime-deployments{?fields}` | `GET /v1/catalog/runtime-deployments` |

### 12.4 Tools

| Tool | Kind | Input | Result |
|---|---|---|---|
| `deploy_chain` | Write | `chainId`, `snapshotId`, `domain` (default `default`), `waitSeconds` (default 0, maximum 300) | A deployment summary, see below |
| `get_deployment_status` | Read | `chainId`, one of `deploymentId` or `domain` (default `default`), `waitSeconds` (default 0, maximum 300) | A deployment summary, see below |
| `diagnose_deployment` | Read | `chainId`, one of `deploymentId` or `domain` (default `default`) | The deployment summary plus `engines`, `chain` and `findings` |

Deployment summary:

```json
{
  "chainId": "…", "deploymentId": "…", "domain": "default", "snapshotId": "…", "name": "V3",
  "status": "DEPLOYED | FAILED | PROCESSING | ABSENT",
  "settled": true,
  "pods": [{"pod": "10.0.0.5", "status": "FAILED", "error": "…", "stacktrace": "…", "suspended": false}]
}
```

- `deploy_chain` calls `create_deployment`. When `waitSeconds` is above 0 it then reads the deployments of the chain
  at the interval of `pollDelayMillis`, takes the one on the domain, and returns when `status` is `DEPLOYED` or
  `FAILED` or when the time is up (`settled` is false then). The loop and the status rule are those of
  `pollDeploymentStatus` and `catalogStatus`.
- `deploy_chain` does not delete an existing deployment, does not create a snapshot, and does not touch logging.
  Whether to redeploy, which snapshot to use and which session level to set stay in ai-service, because they depend
  on the chat confirmation. Deleting is `delete_deployment`.
- `get_deployment_status` reads the deployment by id, or lists the chain and takes the one on the domain. `ABSENT`
  means the chain has no deployment on that domain. With `waitSeconds` it waits for a deployment that is still
  `PROCESSING`.
- The status is computed by the rule in 12.1 and is not read from a catalog field. The catalog's own `REMOVED` and
  `DRAFT` pod states fall under "anything else", so they give `PROCESSING`, as they do in ai-service today.
- `diagnose_deployment` returns evidence. It does not call a model and does not choose a fix.

`diagnose_deployment` extras:

| Field | Source | Content |
|---|---|---|
| `engines` | `catalog://domains/{domainName}/engines` | Engine pods of the domain, as returned |
| `chain` | `GET /v1/chains/{chainId}` | `currentSnapshot` and `unsavedChanges` |
| `findings[]` | Rules below | `{code, evidence}`. A hint with the text that triggered it, never a replacement for `pods[].error` |

Finding codes. Each rule reads fields that are already in the result:

| Code | Rule |
|---|---|
| `NO_DEPLOYMENT` | No deployment on the domain |
| `NO_RUNTIME_STATE` | The deployment has no pod state. The status is `PROCESSING` |
| `NO_ENGINE_IN_DOMAIN` | The engine list of the domain is empty |
| `MISSING_KAFKA_TOPICS` | A pod error matches `MaasKafkaTopicsFollowUp.isMissingTopicsError`. `evidence` is the error text |
| `SNAPSHOT_BEHIND_CHAIN` | `unsavedChanges` is true, or `currentSnapshot.id` differs from the deployed `snapshotId` |

The list of topics to create is not part of the result: `offeredTopics` reads the elements and the environments with
rules of ai-service. It stays there and calls `create_maas_kafka_topic`.

### 12.5 What changes in ai-service

| Class | Change |
|---|---|
| `DeployChainScenario` | `pollDeploymentStatus`, `catalogStatus`, `runtimeErrors` and `runtimeDiagnostic` are replaced by `deploy_chain` and `get_deployment_status`. The confirmations, the redeploy flow, the logging question, the Kafka topic flow and the localized messages stay |
| `PinnedFailure` | Can carry `pods[].stacktrace` and the findings. Today it carries only `pod: error`. This changes what the edit flow sees, so it is a decision in 12.7 |
| `FailureNarrativeAgent` | Unchanged. It explains the evidence. The tools do not narrate |

Section 9.2 lists "Polling a deployment until it settles" as staying in ai-service. This section reverses that row. If
you prefer to keep the loop in ai-service, drop `waitSeconds`, and the scenario polls `get_deployment_status`.

### 12.6 Plan

| Phase | Work | Done when |
|---|---|---|
| 0. Verify | Read the unread parts: `ChainRuntimeDeployment`, `findRouteDeployments`, `liveDeployments`, and the two poll settings. Deploy a chain that fails (for example a missing Kafka topic) and save the raw `GET .../deployments` and `GET .../engines` responses | The fixtures exist and show whether `stacktrace` and `suspended` arrive |
| 1. Resources | The four resources of 12.3 | A contract test per resource against the REST call |
| 2. Status | `get_deployment_status`, with the status rule ported from `catalogStatus` | The cases of the existing `DeployChainScenario` tests give the same status. The fixture of phase 0 gives `FAILED` |
| 3. Deploy | `deploy_chain` with `waitSeconds` | A contract test compares the catalog call with `create_deployment`. A timeout returns `settled: false` and does not raise an error |
| 4. Diagnose | `diagnose_deployment` and the five findings | Each finding has a test with a real or recorded response |
| 5. Switch | `DeployChainScenario` calls the tools through the gateway of 9.8. Remove the replaced private methods | The existing scenario tests pass and the end-to-end suite deploys and redeploys a chain |
| 6. Agents | Decide in 12.7 whether an agent gets `get_deployment_status` and `diagnose_deployment` | The decision is recorded |

### 12.7 Open decisions

| Decision | Default in this plan | Why |
|---|---|---|
| Polling in the tool | In the tool, with `waitSeconds` up to 300 | One implementation of the status rule. A long call can exceed the transport timeout, so phase 0 must check the limit of the chosen transport. The fallback is polling from ai-service |
| `stacktrace` in results | Returned in `pods[]` | The catalog sends it. A stack trace can be long and can leak internal names, so a limit on its length may be needed. The catalog may already trim it, which is unread |
| Stack trace in `PinnedFailure` | Not added in phases 1–5 | It changes the prompt of the edit flow. Decide after you see a real trace |
| Finding codes | The five in 12.4 | Each comes from a field or an error text already read. More codes need more recorded failures |
| Missing topics list | Stays in ai-service | It depends on element and environment rules. A `missingKafkaTopics` field is possible later |
| Exposure to agents | `get_deployment_status` and `diagnose_deployment` may go to a troubleshooting agent. `deploy_chain` stays behind the chat confirmation | The reads are safe. The write needs the redeploy and logging questions that the scenario asks |
| Sessions of a running chain | Not in this section | `sessions-management` has no client in ai-service. Runtime errors after a successful deploy need one |
| Engine and live-exchange tools | Only the resources in 12.3 | `live-exchanges` can kill a running exchange, which is a separate write decision |