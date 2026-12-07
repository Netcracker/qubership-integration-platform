# Aligning cip-catalog-mcp with ai-service

This file lists the changes that let the `cip-catalog-mcp` server carry every call ai-service makes today to the
runtime catalog and to the knowledge sidecar, one MCP call per REST call. It is written as input for an implementing
agent. It proposes changes; nothing here has been done, built or run.

Two sources fix the facts:

- The server as it is: [`mcp-tools-interface.md`](mcp-tools-interface.md), measured on the server source
  (branch `feature/CIP-2955`, commit `85e4e7c` with its working tree). In this file it is "the server".
- ai-service as it is: the classes named below, in `ai-service/src/main/java/org/qubership/integration/platform/ai/`.
  The REST call behind each operation is also in [`catalog-write-operations.md`](catalog-write-operations.md),
  section 8 (endpoint index), 9 and 10 (catalog and knowledge proposals) and 12 (deployment).

An earlier version of this file targeted `product/old/cip-catalog-mcp`, a TypeScript server. That checkout is the same
repository at commit `c3578f1`, 145 commits behind the measured branch. The TypeScript server no longer exists there.

## 1. What the server is

| Topic | Fact |
|---|---|
| Repository | `git.netcracker.com/PROD.CCSM.CloudBSS/cip/ai-tools/cip-catalog-mcp`, published as `@netcracker/catalog-mcp`, server name `cip-tools` |
| Stack | JavaScript ES modules, Node 22.13 or later, `@modelcontextprotocol/sdk` 1.32.2, `zod` ^3.25. `npm run build` writes `dist/`; `npm test` runs `node --test` |
| Transport | stdio only (`src/index.mjs`). `createServer({ log, kbDir })` builds the server without a transport |
| Purpose | Tools for an IDE agent that builds CIP chains as files in a project folder |
| Tools | 53: 13 reach a deploy target, 2 read the knowledge package, 38 work on project files only |
| Resources | `catalog://chains/{+path}` and `catalog://library/{name}` templates, `knowledge://package`, `knowledge://health/ready`, and reference material (`examples://`, `template://`) |
| Connection | No server-wide catalog address or token. Each call names a project folder (`workspaceRoot`). The server reads `<workspaceRoot>/.tmp/environments/<name>.yaml` and the `CIP_*` environment variables |
| Authentication | A Keycloak password grant (client `frontend`) with the login and password of the environment file. The `Tenant` header comes from `catalog-tenant` or the token's `tenant-id` claim |
| Catalog routes | Through the public gateway: `/api/v1/cip/catalog/chains/...`, `/api/v1/cip/catalog/chains/{id}/properties/logging`, `/cip/catalog/api/v2/import`, `/api/v1/cip/sessions-management/sessions`. No direct `/v1/...` route |
| Knowledge | Read in process from a local package (`data/knowledge`, product `CIP`, `manifest_schema` 1.0). The server never calls the knowledge sidecar |
| Result shape | The tool's own JSON object as `structuredContent` and as text. Deploy tools return summaries with `ok`, `findings`, `written` and `next`, not the catalog JSON |
| Errors | `isError: true`, text `{ code, message, retryable, httpStatus?, body? }`. `httpStatus` and `body` are the catalog's when it answered with an error (`BACKEND_ERROR`) |
| Retries | None. `import_chains` and the chain tests poll until their own limit |

## 2. What ai-service calls today

| Topic | Fact (class) |
|---|---|
| Catalog client | `CatalogRestClient`, config key `catalog-api` (`CATALOG_URL`, default `http://localhost:8091`). 52 methods on direct routes: `/v1/...`, `/v1/catalog/...` and `/v2/folders...`. Every method has a caller in main code |
| Import client | `CatalogImportRestClient`, same config key, multipart: `POST /v1/specificationGroups/import`, `POST /v1/import`, `GET /v1/import/{importId}` |
| Knowledge client | `KnowledgeSidecarApi`, config key `knowledge-sidecar` (`QIP_KNOWLEDGE_SIDECAR_URL`, default `http://localhost:8095`). 9 methods: `GET /v1/health/ready`, `GET /v1/package`, `POST /v1/query/exact`, `/filter`, `/relations`, `/context`, `GET /v1/documentation/manifest`, `POST /v1/documentation/search`, `/read` |
| Fault tolerance | Both catalog clients: `@Timeout` 10 s, `@Retry` 2 retries 200 ms apart on connection, timeout and `WebApplicationException`, aborted on `CatalogNonRetryableResponseException`, `@CircuitBreaker` (4 requests, ratio 0.5, 2 s). Writes that must not repeat carry `@Retry(maxRetries = 0)` |
| Error mapping | `CatalogResponseExceptionMapper`: a 4xx other than 429 becomes `CatalogNonRetryableResponseException` with the body; anything else becomes `WebApplicationException` |
| Authentication | `CatalogBearerTokenFilter` adds `Authorization: Bearer <qip.ai.catalog.token>` (`CATALOG_TOKEN`). `CatalogImportRestClient` registers no token filter. The sidecar takes no token |
| MCP precedent | `ApiHubMcpClient` posts JSON-RPC through a REST client (`apihub-mcp`, header `api-key`, `Mcp-Session-Id`). No MCP client library is in `pom.xml` |

ai-service keeps these decisions itself. A server tool must not repeat or change them:

| Decision | Where in ai-service |
|---|---|
| Merge a patch with the current element before `PATCH`, because the catalog replaces the whole `properties` map | `CatalogElementWrites.mergeWithCurrentElement`, called by `ChainPlanPropertiesMaterializer` and `CatalogElementWriteTools` |
| Rewrite `httpMethodRestrict` to the catalog's shape | `HttpMethodRestrictCatalogShape.applyToPatchBody` |
| Deploy: snapshot, delete the old deployment, create the new one, poll, judge the status | `DeployChainScenario` (`createSnapshot`, `deleteDeployment`, `createDeployment`, `pollDeploymentStatus`, `catalogStatus`) |
| Deployment status rule: no runtime state is `PROCESSING`; any `FAILED` pod is `FAILED`; every pod `DEPLOYED` is `DEPLOYED` | `DeployChainScenario.catalogStatus` |
| Set logging by reading the current set and changing the sessions level only | `DeployChainScenario` (`getLoggingProperties`, then `updateLoggingProperties` with `withSessionLevel`) |
| Import a specification and poll the import until done | `CatalogSpecificationImporter` |

## 3. Each ai-service call against the server

"None" means the server has no tool or resource that makes this catalog or sidecar call. Of the 64 calls, 9 have a
counterpart, and each counterpart differs from what ai-service sends or expects.

### 3.1 Calls with a counterpart

| ai-service call | Server counterpart | Difference |
|---|---|---|
| `createSnapshot` `POST /v1/catalog/chains/{id}/snapshots` | `create_snapshot` | Needs `workspaceRoot` and an environment file. Goes through the gateway route |
| `listSnapshots` `GET /v1/catalog/chains/{id}/snapshots` | `catalog://chains/{id}/snapshots` | Needs `?workspaceRoot=` |
| `listDeployments` `GET /v1/catalog/chains/{id}/deployments` | `catalog://chains/{id}/deployments` | Needs `?workspaceRoot=` |
| `getLoggingProperties` `GET /v1/chains/{id}/properties/logging` | `catalog://chains/{id}/logging` | Needs `?workspaceRoot=` |
| `updateLoggingProperties` `POST /v1/chains/{id}/properties/logging` | `update_logging_properties` | The server sends `logPayloadEnabled` (boolean), which the catalog marks deprecated since 24.4 (`DeploymentRuntimeProperties`). ai-service sends `logPayload` (list, for example `HEADERS`, `PROPERTIES`). The server resets fields it is not given to defaults; ai-service sends all five. With `inherit` the server removes the chain's custom logging (`DELETE`), a call ai-service does not make |
| `listElements` `GET /v1/chains/{id}/elements` | `catalog://chains/{id}/elements` | The server reads one snapshot's elements and returns `{ id, elementType, name }` only. ai-service reads the chain's current elements in full |
| `getLibraryElement` `GET /v1/library/{name}` | `catalog://library/{name}` | The server builds the descriptor from its own schemas, not from the catalog. The fields differ from `CatalogElementDescriptorDto` |
| `ready` `GET /v1/health/ready` | `knowledge://health/ready` | Reports the server's local package, not the sidecar |
| `activePackage` `GET /v1/package` | `knowledge://package` | Reports the server's local package, not the sidecar |

### 3.2 Calls with no counterpart

| Group | ai-service calls |
|---|---|
| Chains | `createChain`, `getChain`, `updateChain`, `deleteChain`, `copyChain`, `duplicateChain`, `moveChain` |
| Folders | `createFolder`, `updateFolder`, `deleteFolder`, `moveFolder`, `listFolder`, `searchFolderItems`, `filterFolderItems` |
| Deployments | `createDeployment`, `deleteDeployment` |
| Kafka, domains, MCP systems | `createMaasKafkaTopic`, `listDomains`, `listMcpSystems`, `createMcpSystem` |
| Elements and connections | `createElement`, `updateElement`, `deleteElements`, `getElement`, `getElementsByType`, `transferElements`, `createConnection`, `listDependencies`, `deleteDependencies` |
| Systems and environments | `createSystem`, `searchSystems`, `filterSystems`, `getSystem`, `getEnvironments`, `createEnvironment`, `updateEnvironment` |
| Specifications and operations | `getSpecificationGroups`, `getApiSpecifications`, `getModel`, `getModelSource`, `getOperation`, `getOperations`, `getOperationSchemas`, `getOperationRequestSchema`, `getOperationResponseSchema` |
| Imports | `importSpecificationGroup`, `importSpecification`, `getImportStatus` |
| Knowledge | `exact`, `filter`, `relations`, `context`, `documentationManifest`, `searchDocumentation`, `readDocumentation` |

Five server tools carry names that look like catalog writes: `create_chain`, `update_chain`, `create_element`,
`update_element` and `create_system`. They write chain and service files under `workspaceRoot` and never call the
catalog. They are not counterparts of `createChain`, `updateChain`, `createElement`, `updateElement` or `createSystem`.

## 4. Decisions this file assumes

Each decision can be reversed. Change the matching section if you do.

| Decision | Choice | Why |
|---|---|---|
| Host | Extend the current server. Do not revive the TypeScript server or start a second project | It is the same repository, and it already has the SDK setup, the error body with `httpStatus` and `body`, and the catalog and knowledge resources |
| Separate entry point | A second server factory registers only the ai-service tools and resources. The IDE entry point stays as it is | The IDE tool names (`create_chain`, `create_element`, …) clash with the catalog tools ai-service needs, and the file tools need a project folder ai-service does not have |
| Transport | Streamable HTTP in stateless mode, at `/mcp/`, for the ai-service entry point. stdio stays for the IDE | ai-service is a Quarkus service in another process |
| Connection | The ai-service entry point reads one catalog address and one bearer token from its own configuration, and takes no `workspaceRoot`, environment file or Keycloak login | ai-service calls the catalog with a static bearer token today (`CATALOG_TOKEN`) |
| Catalog routes | Direct routes, the same ones `CatalogRestClient` calls (`/v1/...`, `/v1/catalog/...`, `/v2/folders...`) | The wrapper must be 1:1 with what ai-service calls. The gateway routes of the IDE tools stay for the IDE |
| Knowledge | The ai-service entry point forwards to the sidecar's REST API | ai-service reads the sidecar's package and documentation corpus today. The server's local package is another package |
| Names | Plain `snake_case` names of the catalog operations, distinct from the IDE tool names. Take them from `catalog-write-operations.md` section 9.3 | The IDE names stay valid for the IDE |
| Result shape | The catalog or sidecar JSON, unchanged. A call that returns nothing returns `{}` | ai-service maps the JSON into the DTOs it has now |
| Retries | The server does not retry. ai-service keeps its retry and circuit breaker around the MCP call | The server already does not retry; ai-service already owns the policy |

## 5. Change list

Do the changes in this order. Each change says what to do and how to tell it is done.

### 5.1 Entry point, transport and configuration

| # | Change | Done when |
|---|---|---|
| 1.1 | Add a factory beside `createServer` that builds a server with only the ai-service set of sections 5.2 to 5.5. It registers no project file tool and no `examples://` or `template://` resource | Listing its tools shows no `workspaceRoot` input |
| 1.2 | Add an HTTP entry point with `StreamableHTTPServerTransport` in stateless mode on `/mcp/`. Create one server per request through the factory of 1.1 | An MCP client connects over HTTP, lists the tools and calls one |
| 1.3 | Read the configuration of the HTTP entry point once: `CATALOG_URL`, `CATALOG_TOKEN`, `KNOWLEDGE_SIDECAR_URL`, the port, and a key checked on every request. A missing `CATALOG_URL` stops the process at start with a clear message | The process refuses to start without `CATALOG_URL` |
| 1.4 | Give the import calls a longer timeout than the other calls, and document the value | A large specification import does not time out |
| 1.5 | Update `buildConfig.yaml`, the deployment values and the pipeline so the image can start the HTTP entry point and exposes its port | The image starts the HTTP entry point |

### 5.2 One wrapper per catalog call

Add one tool or resource per `CatalogRestClient` and `CatalogImportRestClient` method of section 3.2. Each one:

- calls the direct route with the same method, path, query and body as ai-service, with the bearer token of 1.3;
- returns the catalog JSON unchanged, or `{}` for a call with no body;
- on an error status, fails with the server's existing error body: `code` `BACKEND_ERROR`, `httpStatus`, and the
  catalog `body` as received;
- does nothing else: no merge, no second write, no read-back, no default, no cache, no file write.

| # | Group | Done when |
|---|---|---|
| 2.1 | Chains and folders: 14 calls | A chain created through the tool reads back the same as one created over REST |
| 2.2 | Elements and connections: 9 calls. `deleteElements` and `deleteDependencies` repeat the query parameter once per id, as ai-service does | `update_element` makes exactly one catalog call, and the catalog receives the `properties` map as sent |
| 2.3 | Deployments, Kafka, domains, MCP systems: 6 calls | A deployment created through the tool shows in `listDeployments` on the first read |
| 2.4 | Systems, environments, specifications, operations: 16 calls. Reads become resources; reads with a body (`searchSystems`, `filterSystems`, `searchFolderItems`, `filterFolderItems`, `listFolder`) stay tools | Each resource returns the catalog JSON |
| 2.5 | Imports: 3 calls. The tool takes the file as base64 and uploads the bytes as multipart, with no token, as `CatalogImportRestClient` does | A file with non-ASCII text is stored byte for byte |

### 5.3 The nine calls that have a counterpart

The IDE tools stay as they are. The ai-service entry point gets its own versions:

| # | Change | Done when |
|---|---|---|
| 3.1 | `createSnapshot`, `listSnapshots`, `listDeployments`, `getLoggingProperties`, `listElements`: plain wrappers on the direct routes, with no `workspaceRoot` | The result equals the REST answer |
| 3.2 | `updateLoggingProperties`: send the body as received, including `logPayload` as a list. No default for a missing field | The catalog stores the five fields ai-service sent |
| 3.3 | `getLibraryElement`: a wrapper on the catalog's `/v1/library/{name}`. Do not serve the schema-built `catalog://library/{name}` to ai-service | The result maps into `CatalogElementDescriptorDto` |
| 3.4 | `ready`, `activePackage`: wrappers on the sidecar (section 5.4), not the server's local package | The checksum equals the sidecar's |

### 5.4 Knowledge sidecar

| # | Change | Done when |
|---|---|---|
| 4.1 | One wrapper per `KnowledgeSidecarApi` method: health, package, the four queries and the three documentation calls. Pass the request body and the sidecar's answer unchanged. A sidecar error keeps its `{ code, message, retryable }` body and its status | The same request gives the same answer through MCP and over REST |
| 4.2 | Keep `knowledge_query` and `knowledge_get` out of the ai-service set. ai-service does not call them, and they read the server's local package with its access profiles | The ai-service tool list has no `knowledge_query` |

### 5.5 Deployment

ai-service deploys with plain calls and judges the status itself (section 2). The ai-service set needs only the wrappers
of 2.3 and 3.1. The IDE deploy tools (`import_chains`, `get_deployment_status`, `diagnose_deployment`) stay out of it:
they need a project folder, write files, and use another status rule (one `DEPLOYED` pod wins, and no runtime state
counts as `DEPLOYED`).

## 6. Logic in the server that must stay out of the ai-service set

| Where | What the server does | Why it stays out |
|---|---|---|
| Deploy target tools | Read the environment file, get a Keycloak token, resolve the tenant | ai-service sends a static bearer token and has no project folder |
| `get_deployment_status`, `diagnose_deployment` | Write probe notes and reports under `workspaceRoot`; `diagnose_deployment` POSTs a snapshot | A read must not write |
| `import_chains`, `create_chains_archive` | Refuse a chain without `PASS` evidence and a logged `knowledge_query` | These are IDE gates. ai-service has its own checks |
| `update_logging_properties` | Fills missing fields with defaults and sends the deprecated `logPayloadEnabled` | A silent change of the caller's data |
| `create_chain`, `create_element`, `update_element`, `update_chain`, `create_system` | Run generators and write files | They are not catalog calls |
| `catalog://library/{name}` | Builds the descriptor from the server's schemas | ai-service reads the catalog's own descriptor |
| `knowledge_query`, `knowledge_get` | Read the local package and withhold groups by `CIP_KB_PROFILE` or `forSkill` | ai-service reads the sidecar |

## 7. Verification

| Check | How |
|---|---|
| Contract | For every wrapper, a test sends the same input to the server and to the catalog or sidecar REST endpoint, and compares the status and body. Include one failing input per wrapper |
| Coverage | A test lists the ai-service tools and resources and maps each to one method of `CatalogRestClient`, `CatalogImportRestClient` or `KnowledgeSidecarApi`, with none left over on either side |
| Isolation | A test lists the ai-service set and finds no input named `workspaceRoot` and no IDE tool name |
| No hidden writes | A test counts the catalog calls of each write wrapper. Each makes exactly one |
| Imports | Upload a file with non-ASCII text and compare the stored bytes |
| Errors | A 400 from the catalog reaches the client with `httpStatus` 400 and the catalog's `{ errorMessage, details, … }` body, so ai-service can raise `CatalogNonRetryableResponseException` as it does now |
| IDE unchanged | The existing server suites pass without change (`npm test` in `cip-catalog-mcp`) |

## 8. Open points

| Point | Recommendation |
|---|---|
| Authentication of the HTTP entry point | A static key in a request header, as ai-service already sends `api-key` to the APIHub MCP server. Whether the sidecar wrappers use the same key is not decided |
| Import token | `CatalogImportRestClient` sends no token today. Decide whether the import wrappers send `CATALOG_TOKEN` |
| One package or two | The server's local knowledge package (product `CIP`) and the sidecar's package have the same format. Whether ai-service should move to the server's package, and then to `knowledge_query`, is a separate decision (`catalog-write-operations.md` section 11) |
| Tool names | Section 9.3 of `catalog-write-operations.md` is a proposal. Fix the names in one place before the wrappers are written |
| ai-service client | ai-service has no MCP client library. The client must support tools, resources and resource templates |
| Message size | Base64 specifications can exceed the message limit of the transport |
