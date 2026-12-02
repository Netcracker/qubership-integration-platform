# Task: move ai-service from direct catalog and sidecar REST calls to MCP

You are changing `ai-service` so that every call it makes to the runtime catalog and to the knowledge sidecar goes
through MCP tools and resources. The change moves transport only. No chain, prompt, answer or decision of ai-service
may change.

## Read first

Read these three files in `ai-service/docs/` before you write code. They are the specification.

| File | What it gives you |
|---|---|
| `mcp-tools-interface.md` | The contract: every tool and resource, its inputs and its result |
| `catalog-write-operations.md` | The REST call behind each tool (sections 9.3 to 9.5, 10, 12), what stays in ai-service (9.2, 10.5, 12.5), the error rules (9.7), and the plan (9.8, 10.7, 12.6) |
| `cip-catalog-mcp-alignment.md` | The separate task that builds the server. Read it to know what the server will and will not do |

## Scope

In scope: the ai-service side only. A gateway that calls the MCP server, the move of every caller onto it, and the
removal of the REST clients.

Out of scope:

- The MCP server itself and the new sidecar endpoints. They are built by another task. If a tool you need does not
  exist yet, stop that group and report which tool is missing. Do not add REST calls as a workaround.
- Using `knowledge_query` or `knowledge_get` in place of `query_context` (plan section 11). The gateway exposes them.
  No caller moves to them in this task.
- Giving MCP tools to agents directly. Agents keep their current tools, backed by the gateway.
- Any change to prompts, scenario text, retry counts of the repair loop, or lookup budgets.

## Working rules

- Work on the checked-out branch. Do not create a branch or a worktree. Do not commit. Leave the changes in the
  working tree.
- Do not write issue-tracker keys into source, comments, test names or messages.
- Match the comment density of the surrounding code. Load the `english-developer-style` skill before you write
  comments, log messages or error messages.
- Do not add a guard for a failure that nobody has hit. The only error handling this task adds is the mapping in
  step 2.
- The wrapper is 1:1. If a caller does something extra today (a merge, a retry, a check), it keeps doing it in
  ai-service.

## Facts about the code today

Counts come from a text search for the type names. Repeat the search before you rely on them.

| Topic | Fact |
|---|---|
| Catalog clients | `CatalogRestClient` (JSON, 26 nested DTO records) and `CatalogImportRestClient` (multipart). Both use `configKey = "catalog-api"` and live in `integration/catalog/client/` |
| Users | About 50 main classes and 81 test files reference the two clients |
| Fault tolerance | The interface-level `@Timeout` is 10 seconds. `@Retry` is 2 retries, 200 ms apart, on connection and timeout exceptions, and it aborts on `CatalogNonRetryableResponseException`. A `@CircuitBreaker` (4 requests, 0.5 failure ratio, 2 second delay) wraps the client. Several writes override the retry with `@Retry(maxRetries = 0)`. `CatalogImportRestClient` has its own `@Timeout` and `@Retry` |
| Error mapping | `CatalogResponseExceptionMapper` turns a 4xx other than 429 into `CatalogNonRetryableResponseException` (with the body and `catalogErrorMessage()`) and everything else into `WebApplicationException` |
| Authentication | `CatalogBearerTokenFilter` adds `Authorization: Bearer <qip.ai.catalog.token>`. The import client sends no token |
| Sidecar client | `KnowledgeSidecarApi` (`knowledge-sidecar` config key). Callers: `SidecarKnowledgeClient`, `DefaultKnowledgeContextProvider`, `KnowledgeSidecarReadinessCheck`, `DocumentationTools` |
| MCP in ai-service | No MCP client library is in `pom.xml`. `ApiHubMcpClient` posts raw JSON-RPC through a REST client and is the only precedent. It sends `Mcp-Session-Id` and has no resource support |
| Name clash | `CatalogMutationGateway` already exists (pipeline entry point). Name the new class `CatalogMcpGateway` |

## Steps

Do the steps in order. Each step leaves the build green and ai-service working.

### Step 0: prerequisites and two decisions

1. Confirm the MCP server runs and lists the tools and resources of `mcp-tools-interface.md`. Note which are missing.
2. Choose the client. It must support tools, resources and resource templates over the server's transport. Check
   `quarkus-langchain4j-mcp` (the BOM in `pom.xml` is `quarkus-langchain4j` 1.12.2) against that list. If it cannot
   read resources, write a small JSON-RPC client in the style of `ApiHubMcpClient`. Record the choice and the reason
   in this file under "Decisions".
3. Authentication is not decided. The plan says the client sends the static key and the server forwards it. The
   alignment file says the server holds its own catalog token and checks an `MCP_API_KEY`. Do not pick one. Ask the
   user, and until then make the header name and value configuration properties.

### Step 1: free the DTOs and add an interface

1. Move the 26 records nested in `CatalogRestClient` to their own files in the same package. Change imports only.
2. Add one interface with every method of the two clients, under the same names and signatures. Add an adapter class
   that implements it and delegates to the two REST clients. Callers keep their current injection until step 5.

Done when: the full unit test run passes and no behavior changed.

### Step 2: the MCP client layer

Build the part that every gateway call shares.

| Concern | Rule |
|---|---|
| Call shape | A tool call sends the arguments under the field names of the interface. A resource read fills the URI template |
| Success | The result is the JSON of `structuredContent`, or of the resource content. Deserialize it into the same records the REST client returned |
| Tool failure | `isError=true` with `{ "httpStatus", "body" }` becomes the exception `CatalogResponseExceptionMapper` produces today for that status and body. Reuse the mapper's logic, do not copy it |
| Resource failure | A protocol error whose `data` is `{ "httpStatus", "body" }` is mapped the same way |
| No `httpStatus` | A connection or timeout failure. Raise the exception types the retry list names today, so the retry still applies |
| Fault tolerance | Carry over the timeout, the retry list, the `maxRetries = 0` writes and the circuit breaker, method by method. Imports keep their own timeout and retry |
| Token | Send what Step 0 decides |
| Logging | Keep the outbound logging and the `qip.ai.catalog.log-response-body` setting |

Done when: `CatalogResponseExceptionMapperTest` and `RestClientTimeoutContractTest` have a version that runs against
the new layer and passes with the same expectations.

### Step 3: the catalog gateway

Add `CatalogMcpGateway` implementing the interface of step 1. The mapping from each method to a tool or resource is
in plan sections 9.3 to 9.6. Notes that the plan does not repeat:

- `contentBase64` replaces the multipart body. Base64-encode the bytes the caller passes, and keep `fileName`.
- Query parameters of the old `elementsIds` and `dependenciesIds` calls are arrays in the tool input.
- A method that returned `void` returns on `{}`.
- Every resource that has optional template variables must omit an unset variable, not send an empty one.

Done when: every one of the 55 methods has a gateway test against a fake MCP server, including a failing input.

### Step 4: contract tests against a real server

For each tool and resource, run one input through the existing REST client and through the gateway against the same
catalog, and compare the status and the body. Include one failing input per tool. These tests need a running catalog
and server, so keep them in a JUnit group that the default build skips, the way `server-restart` is skipped in
`pom.xml`.

Done when: all pass, and the `filter_*` test sends the JSON field `column`.

### Step 5: switch the catalog callers

Move the callers to the interface, bound to the gateway, one group per change:

1. Element and connection materializers and `ChainPatchWriter`.
2. `CatalogChainPublicationService` and `CatalogFolders`.
3. The chain list and deploy scenarios (the logic stays, see step 7).
4. The system, environment and import classes.
5. The read-only callers: `CatalogSystemFinder`, `ChainCatalogFactsService`, `OpenChainTurnContextFactory`,
   `CatalogOperationsReadCache`, `CatalogElementDescriptorLoader`, `WorkContractMaterial`, and the rest the search
   finds.

Move each class's tests with it. After each group, run the unit tests, and run the cases of the ai-service end-to-end
suite that exercise the group (`ai-service/e2e/README.md` lists the commands). A group that changes any produced chain
is wrong: stop and find out why.

### Step 6: the knowledge sidecar

Repeat steps 2 to 5 for `KnowledgeSidecarApi`: 9 operations, mapped by plan section 10.6. Differences:

- The error body is `{ code, message, retryable }`. `SidecarKnowledgeClient.mapFailure` keeps its logic and receives
  the same exceptions as before. `verifyIdentity` and `verifyDocumentationChecksum` stay in ai-service.
- Add `knowledge_query` and `knowledge_get` to the gateway and test them. Do not call them from production code.
- The readiness probe reads `knowledge://health/ready`. `/q/health/ready` must keep its current answer when the server
  is down.

### Step 7: deployment (needs the user's go-ahead)

This step changes behavior: the tools take over the status rule and the polling from `DeployChainScenario`. Do not
start it until the user confirms the decisions in plan section 12.7 (polling in the tool, `stacktrace` in results,
exposure to agents). Then follow plan section 12.6, phases 0 to 5. Phase 0 needs a failing deployment on a real
stack, with the raw responses saved as fixtures.

Until then, `DeployChainScenario` keeps its own polling and calls the gateway for the plain operations only
(`create_snapshot`, `create_deployment`, the deployment reads).

### Step 8: remove REST

When a search finds no `@RestClient CatalogRestClient`, `@RestClient CatalogImportRestClient` or
`@RestClient KnowledgeSidecarApi` in main code:

- Delete the three clients, `CatalogBearerTokenFilter` and the `catalog-api` and `knowledge-sidecar` REST client
  settings, plus the test settings that point at them.
- Delete the REST adapter of the step 1 interface. Fold the interface into the gateway if nothing else
  implements it.
- Update `quickstart.md` and the docs that name the removed settings.

## Verification

Run these before you report the task done, and paste the results.

| Check | Command or method |
|---|---|
| Unit tests | `cd ai-service && ./mvnw test` |
| No REST left | Search `src/main` for `CatalogRestClient`, `CatalogImportRestClient`, `KnowledgeSidecarApi` |
| Contract tests | The group from step 4, against a running catalog, sidecar and server |
| End-to-end | `python3 ai-service/e2e/run.py run core-regression`, then the live quality gate and the deployment and logging smoke test from `ai-service/e2e/README.md`, on a running stack. This task adds no end-to-end case, because it refactors without changing behavior |
| Same output | For a fixed set of requests, the chain a run produces is identical before and after the switch. Name the requests you used |

## Report back

At the end, give the user:

- the files you changed, grouped by step;
- the decisions you made in step 0, and the one you left open;
- every tool or resource the server was missing;
- any caller you could not move, with the reason;
- the results of the verification table.

## Decisions

Fill in during step 0.

| Decision | Choice | Reason |
|---|---|---|
| MCP client | not decided | |
| Authentication | not decided, ask the user | |
