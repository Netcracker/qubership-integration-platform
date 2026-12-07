# MCP tools and resources: the implemented interface

This file describes the MCP server that exists today: `cip-tools`, published as `@netcracker/catalog-mcp`, source
`git.netcracker.com/PROD.CCSM.CloudBSS/cip/ai-tools/cip-catalog-mcp`. It lists every tool and resource the server
registers, with its purpose, its inputs and its result. The facts come from the server source and from a
`tools/list`, `resources/list` and `resources/templates/list` call against it (Node 22, branch `feature/CIP-2955`,
commit `85e4e7c` with its working tree).

An earlier version of this file was a proposal for ai-service (43 tools, 30 resources). Section 8 maps each proposed
item to what the server has. [cip-catalog-mcp-alignment.md](cip-catalog-mcp-alignment.md) lists the server changes
that ai-service needs. [mcp-migration-task.md](mcp-migration-task.md) still describes the proposal and the old server
`product/old/cip-catalog-mcp`.

The server is built for an IDE agent that works in a project folder. Most tools read and write files under
`workspaceRoot`. The tools that reach a live platform read their connection from an environment file in that folder.

Totals: 53 tools, 3 resources and 4 resource templates.

| Group | Tools | Resources |
|---|---|---|
| Deploy target: catalog, runtime and stand (section 3) | 13 | 1 template |
| Element library (section 4) | none | 1 template |
| Knowledge base (section 5) | 2 | 2 |
| Project files (section 6) | 38 | none |
| Reference material (section 7) | none | 1 and 2 templates |
| Total | 53 | 3 and 4 templates |

## 1. Rules for every tool and resource

| Topic | Implementation |
|---|---|
| Server | Name `cip-tools`. Transport stdio only (`src/index.mjs`, `StdioServerTransport`). There is no network transport |
| Names | Tools are `snake_case`. Resource schemes: `knowledge://`, `catalog://`, `examples://`, `template://` |
| Input | A JSON object with `camelCase` fields. The input schema marks almost every field optional. The tool checks the fields it needs and fails with `INVALID_INPUT` or `WORKSPACE_REQUIRED`. "Required" in the tables below means the call fails without the field |
| `workspaceRoot` | The absolute path of the project folder, on the machine that runs the server. Every tool that reads or writes a project file or reaches a deploy target needs it |
| Result | A JSON object, returned as `structuredContent` and as the same JSON in one text block. Only `get_server_info` declares an `outputSchema` |
| Many results carry | `ok` (boolean), `findings` (list of `{ severity, code?, message }`, severity `error`, `warning` or `info`), `written` (files the call wrote) and `next` (the call to make next). A `validate_chain` finding also carries `path`, `scope`, `rule` and `fix` when it has them, and `elementId` when it is about one element |
| Annotations | Every tool carries `readOnlyHint`, `destructiveHint`, `idempotentHint` and `openWorldHint`. The values are listed per tool where they matter |
| Retries | The server does not retry a call. A tool that waits (`import_chains`, the chain tests) polls until its own time limit |
| Tool errors | `isError: true` with one text block holding `{ code, message, retryable, httpStatus?, body? }`. There is no `structuredContent` on an error |
| `httpStatus` and `body` | Present only when a backend answered with a body (`BACKEND_ERROR`). `body` is the backend's answer, parsed as JSON when it is JSON |
| Resource template errors | A protocol error `-32602` (invalid params). Its message is the same JSON error body |
| Fixed resource errors | A protocol error `-32603` with a plain message. `knowledge://health/ready` never fails: it answers `NOT_READY` |
| Removed tools | A call to a removed tool name (`create_build_plan`, `update_build_plan`, `check_assembly_input` and others) answers `isError: true` with code `TOOL_REMOVED` and the call to use instead. The name is not listed |
| Logging | The server logs every call. `knowledge_query` with `workspaceRoot` is also logged under `<workspaceRoot>/.tmp/cip/log`, where the build and deploy gates look for it |

### 1.1 Error codes

| Code | Raised when | `retryable` |
|---|---|---|
| `INVALID_INPUT` | A field is missing or has a wrong value | false |
| `WORKSPACE_REQUIRED` | `workspaceRoot` is missing | false |
| `ENVIRONMENT_INCOMPLETE` | The environment file is missing or lacks a value the call needs | false |
| `AUTH_FAILED` | The token request failed or answered without `access_token` | true when the token service answered 5xx |
| `BACKEND_ERROR` | The catalog or the gateway answered with an error status. Carries `httpStatus` and `body` | true for 429 and 5xx |
| `BACKEND_UNREACHABLE` | DNS, connection, timeout or certificate failure | true |
| `SERVER_DEFECT` | A JavaScript runtime error inside the server. The message names the source line | false |
| `TOOL_REMOVED` | The tool name was removed | false |

The knowledge tools have their own codes (section 5.4). Other tools add codes of their own, such as
`EVIDENCE_MISSING` or `PREFLIGHT_FAILED` in `findings`.

### 1.2 Connection to a deploy target

The tools of section 3 and the `catalog://chains` template take no credential in the call. They read
`<workspaceRoot>/.tmp/environments/<name>.yaml`. `environment` names the file; without it the server uses
`CIP_ENVIRONMENT`, else the only or active file. A server environment variable wins over the file.

| Setting | File key | Environment variable |
|---|---|---|
| Public gateway | `public-gateway-url` | `CIP_GATEWAY` |
| Keycloak realm | `domain` (or the `domain` input) | `CIP_LOGIN_DOMAIN` |
| Login and password | `credentials.login`, `credentials.password` | `CIP_LOGIN`, `CIP_PASSWORD` |
| Catalog tenant | `catalog-tenant` | `CIP_TENANT` |
| Read host (CIP UI) | `url` | `CIP_URL` |
| Private gateway | `private-gateway-url` | `CIP_PRIVATE_GATEWAY` |
| Kubernetes context | `cluster` | `CIP_CLUSTER` |

The server gets a token with the password grant (client `frontend`) at
`<gateway>/auth/realms/<domain>/protocol/openid-connect/token`. The `Tenant` header is the `tenant` input, else
`catalog-tenant`, else the token's `tenant-id` claim. Chain reads go to the public gateway; snapshot, deployment and
element reads go to the read host, else the gateway. `render_environment_file` writes the environment file from a
template of `${VAR}` references, so secrets are never tool inputs.

## 2. Shared input fields

| Field | Meaning |
|---|---|
| `workspaceRoot` | Absolute path of the project folder |
| `environment` | Environment file name in `.tmp/environments`; default the only or active one |
| `chainId` | A chain id: letters, digits, `.`, `_` and `-`, starting with a letter or digit |
| `tenant` | `Tenant` header; default as in section 1.2 |
| `languageVersion` | `YYYY.Q` or `latest`; default the project's environment file. `2024` family below 2025.4, `2026` family from 2025.4 |

## 3. Deploy target tools

These 13 tools reach a live platform. All need `workspaceRoot`. `openWorldHint` is true for all except
`render_environment_file`.

### 3.1 Environment

| Tool | Description | Input | Result |
|---|---|---|---|
| `render_environment_file` | Write `.tmp/environments/<name>.yaml` from a template of `${VAR}` references read from the server's environment. Missing variables are listed and nothing is written. An existing file is kept unless `force` | `template` (required, path under `workspaceRoot`), `name` (required), `force` (boolean) | `{ ok, missing, … }` |
| `check_environment` | Get a token, test the gateway and the read host with the `Tenant` header, and warn about project files that switch off certificate checks. Read-only. Returns no secrets | `environment` | `{ ok, checks, warnings, … }` |

### 3.2 Import, snapshot and deployment

The server has no tool that creates or deletes a deployment directly. A chain is deployed by importing an archive:
the catalog deploys what it imports.

| Tool | Description | Input | Result |
|---|---|---|---|
| `import_chains` | Upload `chains.zip` to the catalog. Every chain needs fresh `PASS` evidence from `validate_chain` and a recent `knowledge_query` in the log, else nothing is sent. With `waitSeconds` it waits until every chain is `DEPLOYED`, or one is `FAILED` or `ERROR`, or the time is up; a chain that does not get there comes back with catalog pod log lines (`podLogs`). `destructiveHint` true | `zipFile` or `contentBase64` (neither: the newest build under `.tmp/cip/*/builds`), `chainId` (import that chain's newest build, from `.tmp/cip/<chainId>/builds/`), `domain`, `chainsRoot` (default `chains`), `languageVersion`, `evidenceDir` (default `.tmp/cip/evidence`), `waitSeconds` (integer 0–300, default 0), `pollMs` (default 5000) | `{ ok, accepted, importId, chainIds, gate, tenant, requestedAtMs, deployments, podLogs?, written, findings }`. `gate` is `[{ chainId, ok, reason }]`. `deployments` is a list of deployment summaries (section 3.3), empty when `waitSeconds` is 0. A blocked or refused import gives `ok: false, accepted: false` and the reason in `findings` (`EVIDENCE_MISSING`, `PREFLIGHT_FAILED`, `IMPORT_NOT_ACCEPTED`). An HTTP status other than 202 is a `BACKEND_ERROR` |
| `import_services` | Upload `services.zip` (2024 family only) to the catalog. A zip of another family is refused. 202 means accepted, not deployed. `destructiveHint` true | `zipFile` or `contentBase64` (neither: the newest build), `chainId` (that chain's newest build), `domain` | `{ ok, accepted, importId, serviceIds, written, findings }` |
| `create_snapshot` | Save a chain's pending catalog changes as a snapshot (`POST …/chains/{chainId}/snapshots`). A chain that fails catalog verification is a `BACKEND_ERROR` with the catalog's status and body | `chainId` (required) | The catalog's answer, or `{}` |
| `get_deployment_status` | Report the deployment of a chain's snapshot. It does not wait. `readOnlyHint` false: it records the probe under the project | `chainId` (required), `snapshotAfter` (integer, epoch milliseconds: the first snapshot at or after it; default the newest snapshot) | `{ chainId, snapshotName, snapshotCreated, deploymentName, status, deployed, suspended, unsavedChanges, deployments, next? }`. `deployments` is the list of deployment names. `next` is present when `deployed` is false |
| `diagnose_deployment` | Collect why a chain is not deployed or cannot be called: its http triggers from the chain file and the catalog, each route, snapshot and deployments, the access verdict for the token, drift between the catalog and the chain file, unsaved changes, and catalog pod logs (through `kubectl`) matched to known patterns. It POSTs a snapshot unless `skipSnapshot`, and writes a report under `.tmp/` | `chainId` (required), `importId`, `skipSnapshot` (boolean), `cluster` (kubectl context), `logTail` (default 1000), `logSince` (default `30m`) | `{ ok, chainId, catalogBefore, catalogAfter, snapshotPost, chain, runtime, classifier, k8s, logExcerpts, suggestedFixes, findings, trace, written }` |
| `update_logging_properties` | Set a chain's logging properties in the catalog, or, with `inherit`, remove the chain's custom logging (the catalog's `DELETE`) so that the environment default applies again. Fields not sent get the defaults below, not the chain's current values: read `catalog://chains/{chainId}/logging` first to restore them. `destructiveHint` true | `chainId` (required), `sessionsLoggingLevel` (required unless `inherit`: `OFF`, `ERROR`, `WARN`, `INFO`, `DEBUG` or `TRACE`), `inherit` (boolean; refused together with any logging field), `logLoggingLevel` (same values, default `ERROR`), `logPayloadEnabled` (boolean, default false), `dptEventsEnabled` (default false), `maskingEnabled` (default false), `tenant` | `{ chainId, sent, tenant }`. `sent` is the body that was posted. With `inherit`: `{ chainId, inherit: true, tenant }` |

### 3.3 Deployment status

`get_deployment_status` and the summaries of `import_chains` compute `status` the same way, from the deployment whose
snapshot is the one asked about:

| `status` | When |
|---|---|
| `NOT_FOUND` | No snapshot, or no deployment of that snapshot |
| `FAILED` or `ERROR` | The first pod status is `FAILED` or `ERROR`, and no pod is `DEPLOYED` |
| `SUSPENDED` | The deployment is suspended and no pod reports `FAILED` or `ERROR` |
| `DEPLOYED` | At least one pod is `DEPLOYED`. Also when the deployment has no runtime state yet |
| Any other pod status | The first pod's status, for example `PROCESSING` |

`deployed` is true only when a deployment exists, is not suspended, and `status` is `DEPLOYED`. One `DEPLOYED` pod is
enough, even when another pod failed.

Deployment summary (in `import_chains`):

```json
{
  "chainId": "…",
  "snapshotName": "V3",
  "deploymentName": "V3",
  "status": "DEPLOYED",
  "deployed": true,
  "suspended": false,
  "unsavedChanges": false,
  "deployments": ["V3"]
}
```

### 3.4 Finding codes of `diagnose_deployment`

Raised from catalog pod log lines:

| Code | Log line matches |
|---|---|
| `ZIP_LAYOUT` | `chains were missing` |
| `SCRIPT_BEFORE_SQL` | `nextval` or `MissingMethodException` |
| `UNSAVED_CHANGES` | `unsaved`, `pending change` or `draft` |
| `MAPPER_PATH_EMPTY` | `Attribute reference path is empty` |
| `VERSION_CONFLICT` | `OptimisticLock`, `version conflict` or `409` |
| `CHAIN_VALIDATION` | `validation`, `schema` or `parse` |
| `MAAS_CLASSIFIER_MISSING` | `Failed to get classifier … from MaaS` |

`KUBECTL_FAILED` means the logs could not be read. `PROBE_NOT_RECORDED` means the probe note could not be written.

### 3.5 Runtime calls and tests

| Tool | Description | Input | Result |
|---|---|---|---|
| `invoke_http_chain` | Call one http-trigger chain and return the response. A status of 400 or more gives `ok: false`. `destructiveHint` true | `chainId` or `chainFile`, `chainsRoot`, `body` (object or text) or `bodyFile`, `triggerContextPath` (when the chain has several triggers), `pathParameters`, `query`, `correlationId` (default `CIP-TEST-<local time>`), `businessComponent` (default `SalesForce`), `routePrefix` (default `cip-routes` for an external trigger, `routes` for an internal one), `allowErrorStatus`, `tenant` | `{ ok, status, body, correlationId, url }` |
| `replay_gateway_request` | Send one read call from a session again through the gateway with the environment's token and `Tenant`. GET, or POST with `search: true`; a write is refused. Read-only | `path` (required), `method` (default GET), `search`, `query`, `body`, `headers`, `route` (`public` default, or `private`), `tenant` | `{ ok, status, headers, body, url, tenant }` |
| `run_http_chain_test` | Set DEBUG logging, invoke the chain, save its session, then restore the logging, also on failure. Only a session started after the test began counts: an older one is another run's. A chain that had no custom logging gets its custom layer removed again, not the old level written. `destructiveHint` true | `chainId` (required), `chainsRoot`, `body` or `bodyFile`, `triggerContextPath`, `pathParameters`, `query`, `businessComponent` (default `SalesForce`), `ticket` (default `runtime-test`), `snapshotName`, `sessionFile`, `backupDir`, `skipInvoke` (wait for a session started after this call), `skipSessionFetch`, `pollTimeoutSeconds` (default 300), `tenant` | `{ ok, reason?, invoke, correlationId, sessionId, startedAfter, session, restored, written }`. `ok` means a session of the run was found. `correlationId` is the one the call sent; `startedAfter` is when the test began |
| `test_scheduler_chain` | Deploy a copy of a quartz-scheduler chain with a short cron, read its session, restore cron and logging, write a report. Only a session started after the test cron was live counts. Logging is restored as `run_http_chain_test` restores it; the report's `logging-restored` line gives the level written back, `inherited (<level>)` or `not restored (was <level>)`. Takes two minutes or more | `chainId` (required), `chainsRoot`, `ticket` (default `scheduler-test`), `testCron` (default `0 * * * * ?`), `sessionId` or `sessionFile` (only read that session), `skipDeploy`, `initialWaitSeconds` (default 60), `pollSeconds` (default 10), `pollTimeoutSeconds` (default 300), `tenant` | `{ ok, verdict, sessionStatus, sessionId, startedAfter, originalCron, schedulerRestored, loggingRestored, written }`. `verdict` is `RESOLVED` or `FAILED`. `startedAfter` is null when `sessionId` or `sessionFile` named the session |
| `verify_on_stand` | Send each chain to the stand under a sandbox id, build a snapshot, read it back and compare, then delete the probes. `dryRun` lists the requests and sends nothing. `destructiveHint` true | `chainFiles`, `chains` (text) or `chainsRoot`, `languageVersion` (`2024` or `2026` only), `dryRun`, `domain`, `tenant` | A verdict per chain: `PROVEN`, `DIFFERS` or `SNAPSHOT FAILED` |

## 4. Catalog resources

Both are resource templates with MIME type `application/json`.

### 4.1 `catalog://chains/{+path}`

Reads the catalog state of one chain. Every URI needs `?workspaceRoot=<absolute path>`, and takes
`&environment=<name>` and `&tenant=<tenant>`.

| URI | Description | Result |
|---|---|---|
| `catalog://chains/{chainId}` | The chain as the gateway returns it | Catalog chain object: `currentSnapshot`, `unsavedChanges`, `deployments` and the rest |
| `catalog://chains/{chainId}/snapshots` | The snapshots of the chain | List of catalog snapshots |
| `catalog://chains/{chainId}/deployments` | The deployments, with `runtime.states` per pod (`status`, `error`) | List of catalog deployments |
| `catalog://chains/{chainId}/elements` | The elements of one snapshot. `&snapshotName=<name>` picks it, else the current snapshot. `&elementIds=<id>,<id>` keeps only those | `{ snapshotName, elements: [{ id, elementType, name }] }` |
| `catalog://chains/{chainId}/logging` | The logging properties, as the three catalog layers | `{ custom?, consulDefault?, fallbackDefault? }` |
| `catalog://chains/{chainId}/sessions` | The chain's sessions. Takes `&offset`, `&count`, `&maxPages`, `&snapshotName`, `&startedAfter=<time>`. Fails with `SESSIONS_LOGGING_NOT_DEBUG` (409) when DEBUG logging was not set before the run | `{ sessions, total, truncated, pageErrors? }` |
| `catalog://chains/{chainId}/sessions/{sessionId}` | One session in full | Catalog session object |

An unknown sub-path fails with `INVALID_INPUT`.

### 4.2 `catalog://library/{name}`

The descriptor of one element type, from the server's schemas, not from the catalog. It needs no `workspaceRoot`.
`?languageVersion=YYYY.Q` picks the schema set; without it the newest supported version is used.

| Field | Content |
|---|---|
| `name`, `known`, `languageVersion` | The type asked for, whether it exists, and the version used |
| `title`, `description` | Display name and description |
| `container`, `allowedChildren`, `deprecated`, `mayBeRoot` | Structure |
| `ownerGenerator`, `ownerBasis` | The generator that owns the type and why |
| `requiredProperties`, `optionalProperties` | Each `{ name, type, default?, enum?, basis, severity, set }` |
| `requiredWhen` | Properties required for a value, for example protocol `kafka` |
| `runtimeRequired`, `requiredFromCaller`, `derived`, `plan` | Values the runtime needs, values the caller must give, values the server derives, and planning hints |
| `nearestNames` | Only for an unknown type: the closest known names |

## 5. Knowledge base

Two tools and two resources, all read-only, over one knowledge package (objects such as patterns, rules, anti-patterns
and element contracts, with relations). Results use business ids such as `BP-02`; the technical id never leaves the
server.

### 5.1 Pinning and access

`expectedPackageChecksum` is optional. When it is sent and differs from the active package, the call fails with
`KNOWLEDGE_RUNTIME_CONTRACT_FAILURE`. The caller reads the checksum from `knowledge://package`.

`forSkill` names the calling skill, and the server environment variable `CIP_KB_PROFILE` names a profile. Both select
knowledge groups that the caller may not read. The results report this in `access`
(`{ forSkill, profile, withheldGroups }`) and list what was left out in `withheld`.

### 5.2 Tools

| Tool | Description | Input | Result |
|---|---|---|---|
| `knowledge_query` | Find the objects that apply to a request. It resolves the words of the request to capabilities and ranks the objects under them. Returns ids, titles and types, not bodies | `request` (string, required, the user's words unchanged), `expectedPackageChecksum`, `limit` (integer ≥ 1, default 5; the result holds up to `limit` × 4 objects), `types` (keep only these object types), `excludeTypes` (drop these), `areas` (only objects from these knowledge areas, such as `om`, `patterns`, `corporate`), `forSkill`, `why` (boolean), `rerank` (boolean, default true), `workspaceRoot` (logs the call in the project) | `{ packageRef, capabilities, objects, objectCount, objectsMatched, unmatchedTokens, access, withheld?, ranking, why? }` |
| `knowledge_get` | Get full objects by business id, or every object of an id family by prefix. An unknown id, or a prefix that matches no object, is listed in `missing` and does not fail the call | `ids` ([string], business ids such as `BP-02`), `prefixes` ([string], whole id segments ending in a hyphen such as `GRA-CP-` or `ADR-`; returns every object whose business id starts with one), `titles` ([string], prefixes like `prefixes`, whose objects come back as id, title and summary only), `expectedPackageChecksum`, `forSkill`. At least one of `ids`, `prefixes` and `titles`; no limit on how many | `{ packageRef, objects, titles?, missing, access, withheld? }` |

Result fields of `knowledge_query`:

| Field | Content |
|---|---|
| `packageRef` | `{ checksum, knowledgeVersion, objectCount }` |
| `capabilities` | The capabilities the request matched |
| `objects` | `[{ id, title, type }]`, ranked |
| `objectCount` | The number of objects returned |
| `objectsMatched` | The number of objects that matched before the limit |
| `unmatchedTokens` | Words of the request that matched nothing |
| `ranking` | `{ mode, model, note }`. `mode` says whether the vector re-rank ran or only the lexical ranking (`lexical only`) |
| `why` | Present when `why` is true: per capability the matching word and the kind of match, per object its score and the capabilities that produced it |

`types` and `excludeTypes` have no default. A caller that must not see anti-patterns sends
`excludeTypes: ["AntiPattern"]`.

With `prefixes`, the objects of each family follow the objects named in `ids`, in the order of the package; an object
named both ways is returned once. A withheld family member is listed in `withheld`, like a withheld id.

A knowledge object (in `knowledge_get`) has `ir_version`, `id`, `type`, `title`, `summary`, `metadata`, `relations`
(`[{ from, kind, to, attributes }]`, with business ids), `content` (with `body`), `version`, `status` and `source`.

### 5.3 Resources

| URI | Description | Result |
|---|---|---|
| `knowledge://package` | The active knowledge package | `{ packageRef, profile, withheldGroups, vectors }`. `vectors` is `{ file, count, dim, model }` |
| `knowledge://health/ready` | Whether the knowledge service can answer | `{ status, packageRef, details }`. `status` is `READY` or `NOT_READY`. `details` holds `objects`, `expectedObjects`, `vectors`, `certification`, `noMatchBelow`, `maxTopK`, and `problem` when not ready |

### 5.4 Error codes

A knowledge error body is `{ code, message, retryable }`. It carries no `httpStatus`.

| `code` | Meaning |
|---|---|
| `KNOWLEDGE_INVALID_REQUEST` | The input is not valid, for example an empty `request`, a `knowledge_get` with none of `ids`, `prefixes` and `titles`, or a prefix that does not end in a hyphen |
| `KNOWLEDGE_TEMPORARILY_UNAVAILABLE` | The package cannot be read now. `retryable` is true |
| `KNOWLEDGE_RUNTIME_CONTRACT_FAILURE` | The checksum is not the active one, the vector file is unusable, or the access table or profile is invalid |

## 6. Project file tools

These 38 tools work on files under `workspaceRoot` and never call the platform. Five of them carry names that the
earlier proposal used for catalog writes (`create_chain`, `update_chain`, `create_element`, `update_element`,
`create_system`): here they write chain and service files, not catalog records. A chain reaches the catalog only
through `create_chains_archive` and `import_chains`.

### 6.1 Planning

| Tool | Description |
|---|---|
| `read_design` | Read a design section by section and write its plan, `docs/plans/<chain>/build-plan.yaml`. `action` is `open`, `read`, `submit`, `record`, `status` or `get`; every action needs `chain` |
| `validate_design` | Check a Design Record: fields, nesting, names and mapping references |
| `list_candidate_elements` | List the element types a role (trigger, sender, transformation…) can use in a language version |
| `check_plan` | Check a build plan before approval: element types, schemas and catalog bindings against the project index |
| `approve_build_plan` | Record the user's approval of a checked plan. Required: `workspaceRoot`, `chain`, `by` |
| `create_approval_payload` | Collect what a plan needs for approval: catalog ids, element contracts, the generator of each element |
| `render_plan_diagram` | Draw a Design Record's steps as an HTML roadmap |
| `render_contract_specification` | Turn an Order Management integration contract into AsyncAPI 2.2.0 or OpenAPI 3.0.3 |
| `render_om_task_plan` | Write the Design Record draft of a chain that handles an Order Management task |

### 6.2 Chain and system files

| Tool | Description | Main input |
|---|---|---|
| `create_chain` | Start a new chain: a working copy built from the approved plan (it answers the owed element handles), else from the metadata passed. A chain already in `chains/` is refused | `name`, `description`, `businessDescription`, `assumptions`, `outOfScope`, `labels` (names or `{ name, technical }`), `languageVersion` |
| `create_element` | Create one element with the generator that owns its type. Without `chainId` it only validates. With `chainId`: `handle` for a plan-built chain, else one of `after`, `before`, `inside`; connections are computed. A chain already in `chains/` is changed in place. `next` is `validate_element` on the new element. `toConfirm` lists the retry, timeout, auth, access and masking values that come from defaults; on a placed chain `valuesToConfirm` lists every such value of the chain | `type`, `element`, `chainId`, `handle`, `after`, `before`, `inside`, `parentElementId`, `swimlaneId`, `dependsOn` |
| `update_element` | Change the name, description or properties of one element, or remove it (`remove: true`; neighbours are reconnected, a trigger is refused). The generator runs again; a placed chain is edited in place. `next` is `validate_element`; `toConfirm` and `valuesToConfirm` as in `create_element` | `chainId` (required), `elementId` (required), `body`, `remove` |
| `update_chain` | Finish a new chain: assemble, check the shape and copy it into `chains/<id>/` once. It does not validate the chain: `validate_chain` follows | `chainId` (required) |
| `create_system` | Create a system with its specification group and specification under the services folder, from an OpenAPI or AsyncAPI document. `type` `CONTEXT` creates a context service from name and description; `type` `MCP` an MCP service from name and identifier | `serviceSpec` or `serviceSpecFile` (one required), `source` or `sourceFile`, `name`, `type` (`INTERNAL`, `EXTERNAL`, `IMPLEMENTED`, `CONTEXT`, `MCP`), `identifier` and `instructions` (`MCP`), `description`, `labels`, `replace` |
| `validate_element` | Check one element against the schemas of a language version: inline, from a file, or as the build left it in a chain | `element`, `elementFile`, or `chainId` with `elementId`; `atRoot` |

### 6.3 Project lookups

| Tool | Description |
|---|---|
| `create_project_index` | Build or refresh the project index under `.custom-knowledge/cip/` |
| `find_project_entry` | Find chains, systems, scripts, elements, topics and channels in the project index by name or id |
| `find_callers` | List the chains that call a chain and every way it can be started |
| `find_system_usage` | List every chain element bound to a system id |
| `find_operation_usage` | List every chain element bound to an operation id |
| `list_chain_files` | List the files of a chain and what each is |
| `compare_specification` | Compare a system's specification with a new document: changed or removed operations and the elements using them |
| `draw_chain` | Draw a chain as a Mermaid flowchart |
| `update_exposed_endpoints` | Update the project's `ExposedEndpoints.md` |
| `resolve_config_roots` | Find, or create, the folders where the project keeps chains and services |

### 6.4 Checks

| Tool | Description |
|---|---|
| `validate_chain` | Validate chains, services, specification groups and specifications against the schemas of their language version. `evidenceOut` writes the evidence `import_chains` requires; the evidence names the language version it was written for |
| `check_gate_evidence` | Gate before a build or deploy: `PASS` evidence per document, matching its bytes and written for the project's language version, and a recent `knowledge_query`. Evidence of another version, or of none, is refused |
| `check_fix_preservation` | Compare a chain before and after a bugfix with the planned changes |
| `check_preflight` | Check a 2026-family configuration repository before a push deploys it: CI files, the chains git reports as changed, not the default branch. Refreshes `ExposedEndpoints.md` for the changed and deleted chains (a failed refresh is a warning) and pushes nothing |

### 6.5 Packaging

| Tool | Description |
|---|---|
| `create_chains_archive` | Pack chains into `chains.zip`. Each chain needs fresh `PASS` evidence. Refreshes `ExposedEndpoints.md` for the chains it packs |
| `create_services_archive` | Pack services, and those the chains use, into `services.zip` |
| `create_deployment_manifest` | Write the deployment manifest of the chains being shipped, with their Kafka topics |

### 6.6 Server and session

| Tool | Description |
|---|---|
| `get_server_info` | Server version, install path, data-file checksums and whether the installed skills match the server: by version, and by content digests when the package carries them (a skill edited in place is listed with a `reason`) |
| `list_skills` | List the skills installed for the project |
| `resolve_language_version` | Explain a language version: family, key names, file name patterns, schema set |
| `read_session_state`, `update_session_state` | Read or set one field of `.tmp/cip/session-state.md` |
| `analyze_session` | Analyse one agent session from the harness's own store |

## 7. Reference resources

All are read-only.

| URI | Description | MIME type |
|---|---|---|
| `examples://index` | The example corpus: its categories (`chains`, `services`, `snippets`, `variables`), each with its URI and file count, and every file | `application/json` |
| `examples://{+path}` | `examples://<category>`: the files of one category, grouped by language version. `examples://<category>/<version>/<path>`: one corpus file, unchanged (340 files) | `application/json` for a category, else by file type |
| `template://{name}` | A Markdown template to fill (IDS, defect, fix plan, reports). `template://index` lists them | `text/markdown` |

## 8. The earlier proposal against the implementation

Of the 43 proposed tools, 6 exist with catalog behaviour, 5 exist with the same name but write project files, and 32
do not exist. Of the 30 proposed resources, 8 exist.

### 8.1 Proposed tools

| Proposed | Implemented as | Difference |
|---|---|---|
| `create_snapshot` | `create_snapshot` | Needs `workspaceRoot` and an environment file. Returns the catalog's answer |
| `update_logging_properties` | `update_logging_properties` | `logPayloadEnabled` (boolean) instead of `logPayload` (list). Only `sessionsLoggingLevel` is required; the others default, they are not kept. Adds `inherit`, which removes the custom logging, and `tenant`. Result `{ chainId, sent, tenant }` instead of `{}` |
| `get_deployment_status` | `get_deployment_status` | Selects by snapshot (`snapshotAfter`), not by `deploymentId` or `domain`. No `waitSeconds`. Status values and rules differ (section 3.3). No per-pod list |
| `diagnose_deployment` | `diagnose_deployment` | Not read-only: it POSTs a snapshot unless `skipSnapshot` and writes a report. Reads pod logs through `kubectl`. Finding codes differ (section 3.4) |
| `knowledge_query` | `knowledge_query` | Adds `areas`, `forSkill`, `workspaceRoot`; the checksum is optional. Adds `access` and `withheld` to the result |
| `knowledge_get` | `knowledge_get` | Adds `prefixes` (every object of an id family, such as `GRA-CP-`) and `forSkill`; no limit on the number of ids; the checksum is optional. Adds `access` and `withheld` |
| `create_chain`, `update_chain` | Same names, project files | `create_chain` starts a working copy; `update_chain` finishes it into `chains/<id>/`. Neither touches the catalog |
| `create_element` | Same name, project files | Places by `handle`, `after`, `before` or `inside`, runs the type's generator. No `ChainDiff` result |
| `update_element` | Same name, project files | `remove: true` deletes one element and reconnects its neighbours |
| `create_system` | Same name, project files | Needs a service specification or a source document. Writes files under `services/` |
| `deploy_chain`, `create_deployment` | None | `import_chains` with `waitSeconds` uploads an archive, and the catalog deploys it |
| `delete_deployment` | None | |
| `delete_chain`, `copy_chain`, `duplicate_chain`, `move_chain` | None | |
| `create_folder`, `update_folder`, `delete_folder`, `move_folder` | None | |
| `delete_elements`, `transfer_elements`, `create_connection`, `delete_dependencies` | None | Connections come from `dependsOn` or the placement of `create_element` |
| `create_maas_kafka_topic` | None | `create_deployment_manifest` lists new topics; nothing creates them |
| `create_environment`, `update_environment`, `import_specification_group`, `import_specification`, `create_mcp_system` | None | `import_services` uploads a `services.zip` (2024 family) |
| `search_folder_items`, `filter_folder_items`, `list_folder`, `search_systems`, `filter_systems` | None | `find_project_entry` searches the project index, not the catalog |
| `query_exact`, `query_filter`, `query_relations`, `query_context`, `search_documentation`, `read_documentation` | None | |

### 8.2 Proposed resources

| Proposed | Implemented as |
|---|---|
| `catalog://chains/{chainId}`, `…/snapshots`, `…/deployments`, `…/logging` | `catalog://chains/{+path}`, with `?workspaceRoot=` |
| `catalog://chains/{chainId}/elements` | `catalog://chains/{chainId}/elements`: one snapshot, `{ id, elementType, name }` per element |
| `catalog://library/{name}` | `catalog://library/{name}`, from the server's schemas, with more fields (section 4.2) |
| `knowledge://package`, `knowledge://health/ready` | Same URIs, with more fields (section 5.3) |
| `catalog://chains/{chainId}/elements/{elementId}`, `…/elements/type/{type}`, `…/dependencies`, `…/deployments/{deploymentId}` | None |
| `catalog://domains`, `catalog://domains/{domainName}/engines`, `…/engines/{engineHost}/deployments`, `catalog://runtime-deployments` | None |
| `catalog://mcp-systems`, `catalog://systems/…`, `catalog://models/…`, `catalog://operations/…`, `catalog://imports/{importId}` | None |
| `knowledge://documentation/manifest` | None |

The server adds `catalog://chains/{chainId}/sessions` and `…/sessions/{sessionId}`, which the proposal did not have.

## 9. Open points for ai-service

| Point | Why it matters |
|---|---|
| Transport | The server speaks stdio only. ai-service runs in another process and needs a network transport, or must start the server as a child process |
| Project folder | Every catalog tool needs `workspaceRoot`, a folder on the server's disk with `.tmp/environments/<name>.yaml`. ai-service has no such folder |
| Authentication | The server gets its own token with a login and password from the environment file. ai-service sends a bearer token (`qip.ai.catalog.token`) today. There is no input for a caller's token |
| Missing tools | 32 proposed tools and 22 proposed resources do not exist (section 8). ai-service cannot move those calls to MCP |
| Same names, other meaning | `create_chain`, `update_chain`, `create_element`, `update_element` and `create_system` write files. A caller that expects catalog writes gets file writes |
| Result schemas | No tool except `get_server_info` declares an `outputSchema`. Results are as listed here, and the server may add fields |
| Deployment status | One `DEPLOYED` pod makes the chain `DEPLOYED`, and a deployment without runtime state counts as `DEPLOYED`. The proposal had `FAILED` win and such a deployment stay `PROCESSING` |
| Knowledge errors | The knowledge error body has no `httpStatus`, unlike the proposal |
| `waitSeconds` up to 300 | `import_chains` can hold a call for five minutes, which can exceed a transport timeout |
| Exposure to agents | Which of these tools a model may call directly is not decided |
