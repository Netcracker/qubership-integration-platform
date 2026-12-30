import { externalRunStateDir, externalSettings, runStateFile } from "../env/external-settings.js";
import { platformFetch as fetch } from "../env/platform-http.js";
/**
 * The shared fixture corpus: imported once, deployed once, read by every runtime spec.
 *
 * One assembler, called by every seed project there will ever be. Three producers feed it —
 * `fixtures/chains/` here, the script corpus, and the axis generator's output — and letting each
 * of them deploy its own chains would pay the engine's deployment pickup once per chain instead of
 * once per corpus. That pickup is not a 2.5 s tick — the e2e instruction owns the measurement and
 * what to size a poll on. Measured on this stack: ~2 s per chain deployed on its own against 0.49 s
 * each inside a batch.
 *
 * Three things happen in an order that is not negotiable:
 *
 * 1. **Delete before importing.** An import over a live id is an update, so an assertion that the
 *    chains are present passes whether the import created them or found them already there. The
 *    fixture documents carry fixed ids, so the previous run's corpus is exactly what would be
 *    updated.
 * 2. **Raise the session logging level.** `DeploymentRuntimeProperties` defaults to
 *    `SessionsLoggingLevel.OFF` and `SessionsService` writes nothing at that level, so a corpus
 *    deployed without this step records no trace at all — and every trace assertion in the suite
 *    reads that trace. The level is **not** part of the deployment: the
 *    deployment carries `maskedFields` and no runtime properties, and the engine resolves the
 *    properties per exchange out of a live Consul-backed `AtomicReference`
 *    (`CamelDebuggerProperties.getRuntimeProperties`), so a change takes effect on a running route.
 *    That is what makes the level dangerous rather than ordering-sensitive: it is one setting
 *    shared by every spec on a seed chain, and lowering it mid-run silences their trace assertions
 *    along with the one doing the lowering. A spec that needs a different level builds its own
 *    chain.
 * 3. **Gate on the route, not on the status.** `DEPLOYED` means the catalog accepted and dispatched
 *    the deployment; it is not a readiness signal. A chain whose listener never connects reports
 *    `DEPLOYED` indefinitely, and even a healthy one serves seconds after the status flips. So the
 *    status poll is followed by a poll of the routes themselves.
 */
import { expect, test, type APIResponse } from "@playwright/test";
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { Catalog, DEFAULT_DOMAIN, fail, type LoggingProperties } from "./catalog.js";
import type { Named } from "./catalog-types.js";
import {
  assembleCorpus,
  assembleTrees,
  CHAIN_FIXTURE_DIR,
  chainFixtureNames,
  corpusFixtureNames,
  corpusFixtures,
  elementsOf,
  microCopy,
  readFixtureDocument,
  renderFixture,
  SCRIPT_FIXTURE_DIR,
  SERVICE_FIXTURE_DIR,
  type DocumentKind,
  type FixtureDocument,
  type RenderedTree,
} from "../fixtures/templating.js";
import { axisFixtureName, axisFixtures, renderAxisFixtures } from "../fixtures/axis-generator.js";
import type { Env } from "../env/index.js";
import type { SuiteWorkerOptions } from "../env/target-setup.js";
import { MICRO_CORPUS_STATE_FILE, MICRO_REDEPLOY_STATE_FILE } from "../env/k8s.js";
import { microCaseFailed, noteChain } from "./diagnostics.js";
import { deleteSessionsOfChains, keepEntities, sessionsOfRun } from "./fixtures.js";
import { ApiAuthorizationError, assertExternalAuthorized } from "../env/external-auth.js";
import { tokenized } from "./run.js";
import type { EndpointMockReference } from "./testing-service.js";
import { readStateFile, writeStateFile } from "./state-file.js";
import { stateFileName } from "../env/target.js";

const HERE = path.dirname(fileURLToPath(import.meta.url));

/**
 * Where the seed leaves what it imported, for the projects that depend on it.
 *
 * A file rather than a fixture because the readers are other processes: Playwright runs each
 * project in its own workers, so the only thing a setup project can hand a dependent one is
 * something on disk.
 *
 * Outside `test-results/`, which Playwright clears at the start of every run — measured, and
 * before `globalSetup` runs. A corpus kept with `E2E_KEEP=1` exists to be re-run against with
 * `--no-deps`, and a state file the next run deletes makes that impossible. Each target has a file
 * of its own, so a Compose corpus is never read or discarded by a run against the cluster.
 */
export const CORPUS_STATE_FILE = runStateFile(path.join(HERE, "..", stateFileName(".e2e-corpus.json")));

/** Measured over 15 deploys: median 2.165 s, max 3.113 s. The route lags the status by seconds. */
export const DEPLOY_TIMEOUT = 60_000;

/**
 * What `waitForDeployed` adds per chain on top of `DEPLOY_TIMEOUT`, because the engine deploys one
 * chain at a time: the 71 corpus chains and the 21 broker chains, seeded side by side, took 61 s.
 */
export const DEPLOY_TIMEOUT_PER_CHAIN = 1_000;

/**
 * The timeout of one import or deploy request that carries `chains` chains: the default 30 s plus
 * 1 s per chain. On CI the corpus and its micro copy, 114 chains each and imported side by side,
 * took 32 s per import (run 38535157816), and on DD k8s both seed deploys once ran past 30 s.
 */
export function corpusRequestTimeout(chains: number): number {
  return 30_000 + chains * 1_000;
}

/** `cip.deployments.retry-delay` in the engine's `application.yml`: a parked deployment waits this long. */
export const RETRY_DELAY = 30_000;

/**
 * What a case gets instead of the suite's 120 s default when it waits on the engine rather than on
 * the catalog.
 *
 * Building a chain, snapshotting it, deploying it and polling its route spends most of a default
 * budget before the first assertion, and a Prometheus counter is locked for its first 30 s on top
 * of that. Three chains, or one lock read twice, put a case past 120 s. Three minutes is that with
 * room for a loaded stack; a case whose budget is decided by something else says so at its own
 * `test.setTimeout`.
 */
export const ENGINE_CASE_TIMEOUT = 180_000;

/**
 * A deployed chain as the two waiters below read one: an id to look up, a name to fail by, and a
 * route to call.
 *
 * Narrower than `SeedChain` on purpose. A spec that builds its own chain and then waits for it used
 * to hand these a `SeedChain` literal, which meant inventing a `fixture` that named no fixture
 * directory and an empty `elements` map — two padded fields, at four sites, to satisfy a type
 * neither waiter reads that far into.
 */
export interface DeployedChain {
  id: string;
  name: string;
  /**
   * The HTTP trigger's `contextPath`, or the operation path of a trigger that implements a service,
   * already carrying the run token; `""` for a chain with no HTTP trigger.
   */
  contextPath: string;
}

/** One imported and deployed fixture chain, in the form a spec addresses it by. */
export interface SeedChain extends DeployedChain {
  /** The fixture directory it came from, which is how a spec asks for one by name. */
  fixture: string;
  /** Design-time element ids by element name — what an endpoint mock's reference takes. */
  elements: Record<string, string>;
}

/** One imported service fixture, which the corpus chains call. */
export interface SeededService {
  /** `service`, `context-service` or `mcp-service`: each kind has an import and a delete of its own. */
  kind: DocumentKind;
  id: string;
  name: string;
}

/** The import of each service kind. */
export const SERVICE_IMPORTS: Partial<Record<DocumentKind, string>> = {
  service: "/v1/import/system",
  "context-service": "/v1/catalog/context-system/import",
  "mcp-service": "/v1/catalog/mcp-system/import",
};

/** Deletes a seeded service through the delete of its kind. */
export async function deleteService(catalog: Catalog, kind: DocumentKind, id: string): Promise<void> {
  if (kind === "context-service") await catalog.deleteContextSystem(id);
  else if (kind === "mcp-service") await catalog.deleteMcpSystem(id);
  else await catalog.deleteSystem(id);
}

/** The raw answer of `deleteService`'s delete, for a caller that reads a 404 as a service never imported. */
export function deleteServiceRaw(catalog: Catalog, kind: DocumentKind, id: string): Promise<APIResponse> {
  if (kind === "context-service") return catalog.raw("delete", `/v1/catalog/context-system/${id}`);
  if (kind === "mcp-service") return catalog.raw("delete", `/v1/catalog/mcp-system/${id}`);
  return catalog.raw("delete", `/v1/systems/${id}`);
}

export interface SeededCorpus {
  run: string;
  chains: SeedChain[];
  services: SeededService[];
}

/**
 * The session logging the corpus deploys with. `DEBUG` is the level that records a payload.
 *
 * `maskingEnabled` is on for the whole corpus rather than for the one chain that has a masked
 * field, because the flag only decides whether the chain's **own** set of masked fields is applied
 * and every other fixture's set is empty. `PayloadExtractor.extractBodyForLogging` short-circuits
 * on an empty set, so this costs the other fourteen chains nothing.
 */
export const SEED_LOGGING: LoggingProperties = {
  sessionsLoggingLevel: "DEBUG",
  logLoggingLevel: "INFO",
  logPayload: ["HEADERS", "PROPERTIES", "BODY"],
  logPayloadEnabled: false,
  dptEventsEnabled: false,
  maskingEnabled: true,
  sessionLogDetails: "OFF",
};

/**
 * The fixtures the seed deploys with session logging `OFF`. A session at `DEBUG` records the body of
 * every step, and the 8 MiB bodies of `specs/runtime/large-body.spec.ts` ran the chart's OpenSearch
 * (512 MiB heap) out of memory, then into a crash loop while it replayed them from its translog.
 */
export const UNRECORDED_FIXTURES: ReadonlySet<string> = new Set(["large-body-echo", "script-large-body.yaml"]);

/** The session logging the seed deploys fixture `fixture` with. */
export function seedLogging(fixture: string): LoggingProperties {
  return UNRECORDED_FIXTURES.has(fixture) ? { ...SEED_LOGGING, sessionsLoggingLevel: "OFF" } : SEED_LOGGING;
}

/**
 * The one fixture that deploys with a masked field, and the field it masks.
 *
 * The field is created between the import and the deploy for the same reason the logging level is:
 * masked fields travel to the engine inside the deployment (`IntegrationRuntimeService:428` reads
 * `deployment.getMaskedFields()`), so a field added after the deploy would not reach the running
 * route. The runtime masking spec calls this chain with a body carrying the field.
 */
export const MASKED_FIXTURE = "masking";
export const MASKED_FIELD = "cardNumber";

/** `CamelConstants.MASKING_TEMPLATE` (`CamelConstants.java:40`), copied literally. */
export const MASKING_MARKER = "******";

/**
 * The one fixture whose element property is a `#{variable}` placeholder, and the common variable
 * it names.
 *
 * Created between the import and the deploy for the reason the masked field is: the engine
 * substitutes placeholders into the route XML when it deploys (`IntegrationRuntimeService` calls
 * `VariablesService.injectVariables`), and a variable missing at that moment parks the deployment
 * in `PROCESSING` rather than letting it go live.
 */
export const PLACEHOLDER_FIXTURE = "placeholder-resolution";

/** The variable the fixture's `#{e2e-{{RUN}}-placeholder}` resolves to, named off the corpus token. */
export function placeholderVariable(run: string): string {
  return tokenized(run, "placeholder");
}

/** What the seed writes into it. Carries the token, so a value from another run cannot pass. */
export function placeholderValue(run: string): string {
  return `resolved-${run}`;
}

/**
 * Reads the fixture document for what a spec needs to address the chain it becomes.
 *
 * `elements` descends into `children`, because a container's branch is where the addressable
 * elements of half the fixtures sit — `split` keeps its two scripts one and two levels down — and a
 * name that resolves to `undefined` produces an endpoint mock keyed on nothing, which simply does
 * not apply and reads as the platform ignoring the mock.
 *
 * Two elements sharing a name is refused rather than silently resolved. `fixtures/templating.ts`
 * makes the same refusal for ids and for context paths; this is the third collision a fixture edit
 * can introduce, and the map it corrupts is what a mock and a trace assertion are keyed on.
 */
function describe(fixture: string, document: Record<string, unknown>): SeedChain {
  const elements = elementsOf(document);
  const trigger = elements.find((each) => each.type === "http-trigger");
  const contextPath = (trigger?.properties?.contextPath ?? trigger?.properties?.integrationOperationPath ?? "") as string;

  // A `Map` rather than an object: the keys are fixture-supplied names, and a plain object answers
  // `constructor` and `toString` out of its prototype, which reads as a duplicate that is not one.
  const byName = new Map<string, string>();
  for (const element of elements) {
    if (typeof element.name !== "string" || typeof element.id !== "string") continue;
    const already = byName.get(element.name);
    if (already !== undefined) {
      throw new Error(
        `fixture ${fixture} names two elements ${JSON.stringify(element.name)} ` +
          `(${already} and ${element.id}): a spec addresses an element by name, so only one of ` +
          `them would ever be reachable`,
      );
    }
    byName.set(element.name, element.id);
  }

  return {
    fixture,
    id: String(document.id),
    name: String(document.name),
    contextPath,
    elements: Object.fromEntries(byName),
  };
}

/** Every service fixture rendered with `run`, by name. */
export function serviceTrees(run: string): Array<[string, RenderedTree]> {
  return chainFixtureNames(SERVICE_FIXTURE_DIR).map((name) => [name, renderFixture(SERVICE_FIXTURE_DIR, name, run)]);
}

type ImportProgress = (state: Pick<MicroCorpus, "services" | "chains" | "pendingImport" | "importInFlight">) => void;

type ImportRow = { id: string; status: string };

async function importBatch<T extends Named>(
  items: T[],
  submit: () => Promise<APIResponse>,
  rowsOf: (response: APIResponse) => Promise<ImportRow[]>,
  record?: (created: T[], pending: T[], inFlight?: true) => void,
): Promise<ImportRow[]> {
  record?.([], items, true);
  let response: APIResponse;
  try {
    response = await submit();
    if (record) assertExternalAuthorized(response.status(), "runtime-catalog");
  } catch (error) {
    if (error instanceof ApiAuthorizationError) record?.([], []);
    throw error;
  }
  // HTTP 207 carries a receipt for each item, even though setup must fail.
  if (response.status() !== 200 && response.status() !== 207) await fail(response, "POST", response.url());
  const rows = await rowsOf(response);
  if (record) {
    const ids = new Set(rows.filter((row) => row.status === "CREATED").map((row) => row.id));
    record(items.filter(({ id }) => ids.has(id)), items.filter(({ id }) => !ids.has(id)));
  }
  expect(response.status(), "Every fixture must import successfully").toBe(200);
  return rows;
}

async function requireRemoved(response: APIResponse): Promise<void> {
  if (response.status() !== 404 && !response.ok()) await fail(response, "DELETE", response.url());
}

/** Imports the services, one archive per kind through that kind's import, and asserts it created each of them. */
export async function importServices(
  catalog: Catalog,
  trees: ReadonlyArray<readonly [string, RenderedTree]>,
  archiveName: string,
  progress?: ImportProgress,
): Promise<SeededService[]> {
  const seeded: SeededService[] = [];
  for (const [kind, path] of Object.entries(SERVICE_IMPORTS) as Array<[DocumentKind, string]>) {
    const ofKind = trees.filter(([name, tree]) => readFixtureDocument(name, tree).kind === kind);
    if (ofKind.length === 0) continue;
    const assembled = await assembleTrees(ofKind);
    const services = assembled.documents.map((each) => ({
      kind,
      id: each.id,
      name: String(each.document.name),
    }));
    const rows = await importBatch(
      services,
      () => catalog.importArchive(path, assembled.archive, `${kind}-${archiveName}`),
      (response) => response.json(),
      progress && ((created, pendingImport, importInFlight) =>
        progress({ services: [...seeded, ...created], chains: [], pendingImport, importInFlight })),
    );
    expect(
      rows.map((row) => `${row.id} ${row.status}`).sort(),
      `the delete before the import is what makes every row CREATED: ${JSON.stringify(rows)}`,
    ).toEqual(services.map((each) => `${each.id} CREATED`).sort());
    seeded.push(...services);
  }
  return seeded;
}

/**
 * Deletes the chains an assembled corpus declares and the services they call, imports the services
 * and then the chains, and asserts the imports created each of them.
 */
async function importCorpus(
  catalog: Catalog,
  assembled: { archive: Buffer; documents: FixtureDocument[] },
  fixtures: readonly string[],
  services: ReadonlyArray<readonly [string, RenderedTree]>,
  archiveName: string,
  progress?: ImportProgress,
): Promise<{ chains: SeedChain[]; services: SeededService[] }> {
  const chains = assembled.documents.map((each, index) => describe(fixtures[index], each.document));

  // Rule 5 of the spec rules, applied to the seed: the ids are fixed, so an import over yesterday's
  // corpus is an update and every assertion below would hold without anything having been created.
  // The chains go first, since they call the services.
  for (const chain of chains) {
    if (progress) await requireRemoved(await catalog.raw("delete", `/v1/chains/${chain.id}`));
    else await catalog.deleteChain(chain.id).catch(() => {});
  }
  for (const [name, tree] of services) {
    const { kind, id } = readFixtureDocument(name, tree);
    if (progress) await requireRemoved(await deleteServiceRaw(catalog, kind, id));
    else await deleteService(catalog, kind, id).catch(() => {});
  }
  const seeded = await importServices(catalog, services, `services-${archiveName}`, progress);

  const rows = await importBatch(
    chains,
    () => catalog.importChains(assembled.archive, archiveName, { timeout: corpusRequestTimeout(chains.length) }),
    async (response) => (await response.json()).chains,
    progress && ((created, pendingImport, importInFlight) =>
      progress({ services: seeded, chains: created, pendingImport, importInFlight })),
  );

  expect(
    rows.map((each) => each.id).sort(),
    "the import wrote a different set of chains than the corpus declares",
  ).toEqual(chains.map((each) => each.id).sort());
  expect(
    rows.filter((each) => each.status !== "CREATED"),
    "the delete before the import is what makes every row CREATED",
  ).toEqual([]);
  return { chains, services: seeded };
}

/**
 * Imports the named fixture directories, raises their logging, deploys them in one batch, and
 * returns once every route answers.
 *
 * `expected` is asserted before anything is polled: "every route is live" is satisfied by zero
 * routes, and an import that imported nothing answers 200 with an empty `chains` array.
 */
export async function seedCorpus(
  catalog: Catalog,
  env: Env,
  run: string,
  fixtures: readonly string[] = corpusFixtureNames(),
): Promise<SeededCorpus> {
  const { chains, services } = await importCorpus(
    catalog,
    await assembleCorpus(fixtures, run),
    fixtures,
    serviceTrees(run),
    `seed-${run}.zip`,
  );

  for (const chain of chains) await catalog.saveLoggingProperties(chain.id, seedLogging(chain.fixture));

  const masked = chains.find((each) => each.fixture === MASKED_FIXTURE);
  if (masked) await catalog.createMaskedField(masked.id, MASKED_FIELD);

  await catalog.addCommonVariables({ [placeholderVariable(run)]: placeholderValue(run) });

  await deployCorpus(catalog, chains);

  await waitForDeployed(catalog, chains);
  await waitForRoutes(env, chains);

  return { run, chains, services };
}

/** Deploys the whole corpus in one bulk call, which moves Consul's `deployments-update` key once. */
export async function deployCorpus(catalog: Catalog, chains: readonly SeedChain[]): Promise<void> {
  if (chains.length === 0) {
    throw new Error("deployCorpus was given no chains, so nothing downstream would come up");
  }
  const { status, rows } = await catalog.bulkDeploy(chains.map((each) => each.id), {
    timeout: corpusRequestTimeout(chains.length),
  });
  expect(status, `the corpus deploy answered ${status}: ${JSON.stringify(rows)}`).toBe(200);
  expect(
    rows.filter((row) => row.status !== "CREATED").map((row) => `${row.chainName}: ${row.status}`),
    "a chain the batch could not deploy",
  ).toEqual([]);
}

/** Deploys `chains` to the micro domain `domain` in one call, and returns once the catalog has accepted every one. */
export async function deployToMicroDomain(
  catalog: Catalog,
  domain: string,
  chains: readonly DeployedChain[],
  recordCreated?: (ids: string[]) => void,
): Promise<void> {
  const rows = await catalog.deployChains(chains.map((each) => each.id), [domain], {
    timeout: corpusRequestTimeout(chains.length),
  });
  recordCreated?.(rows.filter((row) => row.status === "CREATED").map((row) => row.chainId));
  expect(
    rows.map((row) => `${row.chainId} ${row.status}${row.errorMessage ? `: ${row.errorMessage}` : ""}`).sort(),
    "v2 /bulk drops an unknown id silently, so every chain needs one CREATED row",
  ).toEqual(chains.map((each) => `${each.id} CREATED`).sort());
}

/** Polls until every seeded chain is keyed in the runtime view, failing with the set difference. */
export async function waitForDeployed(
  catalog: Catalog,
  chains: readonly DeployedChain[],
  timeout = DEPLOY_TIMEOUT + chains.length * DEPLOY_TIMEOUT_PER_CHAIN,
): Promise<void> {
  const byId = new Map(chains.map((each) => [each.id, each.name]));
  await expect
    .poll(
      async () => {
        const reported = await catalog.runtimeDeployments();
        const missing: string[] = [];
        for (const [id, name] of byId) {
          const rows = reported[id] ?? [];
          if (rows.some((row) => row.status === "DEPLOYED")) continue;
          // The catalog sets `errorMessage` on exactly the case worth reporting: a chain the engine
          // refused sits at FAILED for the whole budget, and without this the seed spends 60 s to
          // report "never reported DEPLOYED" over a response that named the reason.
          const why = rows
            .map((row) => (row.errorMessage ? `${row.status}: ${row.errorMessage}` : row.status))
            .join("; ");
          missing.push(why ? `${name} (${why})` : `${name} (no runtime state at all)`);
        }
        return missing.sort();
      },
      {
        timeout,
        message: "seed chains the engine never reported DEPLOYED",
      },
    )
    .toEqual([]);
}

/**
 * Polls until the engine reports none of `chains` deployed, failing with the ones it still runs.
 *
 * `undeployAll` answers once the catalog has dropped the deployments; the engine stops each context
 * later, one at a time. The runtime view is the engine's own report, so a chain leaves it only after
 * its context, and every consumer in it, has stopped.
 */
export async function waitForUndeployed(catalog: Catalog, chains: readonly DeployedChain[]): Promise<void> {
  await expect
    .poll(
      async () => {
        const reported = await catalog.runtimeDeployments();
        return chains.filter((each) => (reported[each.id] ?? []).length > 0).map((each) => each.name).sort();
      },
      {
        timeout: DEPLOY_TIMEOUT + chains.length * DEPLOY_TIMEOUT_PER_CHAIN,
        message: "chains the engine still runs after their undeploy",
      },
    )
    .toEqual([]);
}

/**
 * Polls the routes themselves, which is the seed's real gate.
 *
 * A `GET` is enough and is deliberately not a `POST`: the triggers restrict the method, so a live
 * route answers **405** and a route that is not there answers **404**. That distinction is the
 * whole reading — it separates "deployed" from "serving" without running the chain once. A trigger
 * that does allow `GET` answers **200**, so both count as serving and nothing else does: a 500 or a
 * 401 is a route that is up and broken, and passing it through the gate hands every downstream spec
 * a failure that reads as its own. A chain with no HTTP trigger has no route to poll, so the status
 * poll before this one is its only gate.
 *
 * `timeout` is a parameter because the seed is not the only caller: the restart spec waits for the
 * same routes to come back after the engine has been recreated, and that budget is a different
 * measured number from the one a fresh deploy takes.
 *
 * A failure adds what each route still failing answered over the whole wait (`routeHistory`).
 */
export async function waitForRoutes(
  env: Env,
  chains: readonly DeployedChain[],
  timeout: number = DEPLOY_TIMEOUT,
  message = "seed chains whose route never began to answer",
): Promise<void> {
  const routed = chains.filter((each) => each.contextPath !== "");
  const portableMicro = externalSettings()?.micro;
  const history = new Map<string, number[]>(routed.map((each) => [each.name, []]));
  let missing: string[] = [];
  try {
    await expect
      .poll(
        async () => {
          const failing: string[] = [];
          for (const chain of routed) {
            const status = await fetch(env.chainUrl(chain.contextPath), { method: "GET" })
              .then((response) => response.status)
              .catch((cause: unknown) => {
                if (cause instanceof ApiAuthorizationError) throw cause;
                return 0;
              });
            if (portableMicro) assertExternalAuthorized(status, "engine");
            history.get(chain.name)?.push(status);
            if (status !== 200 && status !== 405) failing.push(chain.name);
          }
          // Set once the poll is complete, because the timeout can fire while a poll is in flight.
          missing = failing;
          return failing.map((name) => `${name} (${statusName(history.get(name)?.at(-1) ?? 0)})`).sort();
        },
        { timeout, message },
      )
      .toEqual([]);
  } catch (cause) {
    const text = cause instanceof Error ? cause.message : String(cause);
    throw new Error(`${text}\n\n${routeHistory(history, missing)}`, { cause });
  }
}

function statusName(status: number): string {
  return status === 0 ? "no response" : String(status);
}

/**
 * What each of `names` answered over a `waitForRoutes` poll, one route a line: each status with its
 * count, in the order the statuses first appeared. A route that flips between a serving and a
 * failing status shows both, where the last poll alone shows only one.
 */
export function routeHistory(history: ReadonlyMap<string, readonly number[]>, names: readonly string[]): string {
  const lines = [...names].sort().map((name) => {
    const counts = new Map<number, number>();
    for (const status of history.get(name) ?? []) counts.set(status, (counts.get(status) ?? 0) + 1);
    const each = [...counts].map(([status, count]) => `${statusName(status)} x${count}`).join(", ");
    return `${name}: ${each}`;
  });
  return [`what each of those routes answered over the wait, by count:`, ...lines].join("\n");
}

/**
 * Writes what the seed imported where the dependent projects read it.
 *
 * Through a temporary file and a rename, which is atomic on one filesystem: a `kill -9` partway
 * through a direct write leaves a truncated document, and every later run then fails in
 * `globalSetup` until somebody deletes the file by hand.
 */
export function writeCorpusState(corpus: SeededCorpus): void {
  writeStateFile(CORPUS_STATE_FILE, corpus);
}

/**
 * What the seed imported, or a failure naming the seed rather than the spec that asked.
 *
 * The message matters: a seed project whose `testMatch` collects nothing runs zero tests, reports
 * success, and satisfies the dependency, so every spec downstream fails for want of a corpus and
 * the diagnosis lands on the wrong file.
 */
export function readClassicCorpusState(): SeededCorpus {
  const corpus = readStateFile<SeededCorpus>(CORPUS_STATE_FILE);
  if (!corpus) {
    throw new Error(
      `no readable seeded corpus at ${CORPUS_STATE_FILE}: the seed project did not run, ran no ` +
        `tests, or was killed partway through writing the file`,
    );
  }
  return corpus;
}

/**
 * Drops the classic and the micro state files when the corpus or the domain each names belonged to
 * a run that has just been swept.
 *
 * Without it the file outlives the chains it points at, and the next `--no-deps` run addresses
 * deleted ids and fails with 404s rather than with "the seed did not run". The broker state files
 * stay: the sweep leaves a run's topics, queues, and SFTP tree, and the file is their only record.
 */
export function discardCorpusStateOf(runs: readonly string[]): void {
  const files = [CORPUS_STATE_FILE, MICRO_CORPUS_STATE_FILE, MICRO_REDEPLOY_STATE_FILE];
  const standDir = externalSettings()?.full?.standDir;
  const sweptFiles = standDir
    ? runs.flatMap((run) => files.map((file) => path.join(externalRunStateDir(standDir, run), path.basename(file))))
    : files;
  for (const file of sweptFiles) {
    const corpus = readStateFile<SeededCorpus>(file);
    if (corpus && runs.includes(corpus.run)) fs.rmSync(file, { force: true });
  }
}

/** The worker options of the current project, which a project sets with `use`. */
export type ProjectUse = Partial<SuiteWorkerOptions>;

/** The current project's `use`, which the corpus readers default to. */
export function projectUse(): ProjectUse {
  return test.info().project.use as ProjectUse;
}

export function readCorpusState(use: ProjectUse = projectUse()): SeededCorpus & { domain: string } {
  if (use.engineKind !== "micro") return { ...readClassicCorpusState(), domain: DEFAULT_DOMAIN };

  const corpus = readMicroCorpusState(use.microDomainState);
  // Local --no-deps runs can reuse a kept seed. External runs have a directory per token.
  const settings = externalSettings();
  const expected = settings?.full?.runToken ?? settings?.micro?.runToken ?? settings?.run;
  if (expected && corpus.run !== expected) {
    throw new Error(`The micro corpus belongs to run ${corpus.run}. Expected run ${expected}.`);
  }
  return corpus;
}

/** The corpus copy a project's engine runs, and the fixture names that copy has to hold. */
export interface ProjectCorpus {
  chains: SeedChain[];
  /** Sorted, to compare with the sorted `fixture` names of `chains`. */
  fixtures: string[];
  /** The domain the catalog lists the copy's engine pods under. */
  domain: string;
}

/**
 * The classic corpus, or on a micro project the micro copy its `microDomainState` names, so a spec
 * that lists the corpus reads the engine kind nowhere else. Both copies hold every corpus fixture.
 */
export function projectCorpus(use: ProjectUse = projectUse()): ProjectCorpus {
  const { chains, domain } = readCorpusState(use);
  return { chains, domain, fixtures: corpusFixtureNames().sort() };
}

/**
 * One seeded chain by the fixture directory it came from.
 *
 * Asking for a chain is also how a spec says which chain it is about, so the lookup records it: a
 * failed spec attaches the engine's lines for that chain, and no spec has to remember to declare
 * anything for that to happen.
 */
export function seedChain(corpus: SeededCorpus, fixture: string): SeedChain {
  const found = corpus.chains.find((each) => each.fixture === fixture);
  if (!found) {
    throw new Error(`The corpus for run ${corpus.run} has no chain for fixture ${fixture}.`);
  }
  noteChain({ id: found.id, name: found.name, contextPath: found.contextPath });
  return found;
}

/** A seeded chain's HTTP trigger, by the design-time ids a test case or a mock references. */
export function triggerOf(fixture: string): EndpointMockReference {
  const chain = seedChain(readCorpusState(), fixture);
  return { chainId: chain.id, elementId: chain.elements["HTTP Trigger"] };
}

/**
 * Deletes each chain's logging properties, then each chain whose properties went, and adds a line
 * to `failures` for everything left behind.
 *
 * `undeployFirst` undeploys each chain before its delete, which undeploys it anyway: the friendlier
 * order for the classic engine, logged rather than reported when it fails.
 */
async function deleteSeedChains(
  catalog: Catalog,
  chains: readonly { id: string; name: string }[],
  failures: Error[],
  options: { undeployFirst: boolean; loggingStarted?: number },
): Promise<void> {
  // Chain ids whose Consul key survived, and which are therefore not deleted below.
  const kept = new Set<string>();
  for (const chain of chains.slice(0, options.loggingStarted)) {
    // The key first, the way `releaseChains` in `support/cleanup.ts` orders the same two hops.
    // `ChainRuntimePropertiesService.deleteCustomRuntimeProperties` has exactly one caller, the
    // controller: neither a chain delete nor a folder delete removes what `saveLoggingProperties`
    // wrote, so every seeded chain would otherwise leave a Consul key under an id that no longer
    // exists — fifteen of them per run, and the run would report a clean stack over all of them.
    await catalog.deleteLoggingProperties(chain.id).catch((cause: unknown) => {
      failures.push(new Error(`${chain.name} (${chain.id}) kept its logging properties, so it was kept: ${String(cause)}`, { cause }));
      kept.add(chain.id);
    });
    if (!options.undeployFirst) continue;
    await catalog.undeployAll(chain.id).catch((cause: unknown) => {
      console.error(
        `[teardown] ${chain.name} (${chain.id}) was not undeployed before its delete, which ` +
          `undeploys it anyway: ${String(cause)}`,
      );
    });
  }
  await deleteImportedChains(catalog, chains.filter(({ id }) => !kept.has(id)), failures);
}

async function deleteImportedChains(catalog: Catalog, chains: readonly Named[], failures: Error[]): Promise<void> {
  // One call per chain rather than `POST /v1/chains/bulk-delete`, which deletes each id inside
  // `try { … } catch (Exception e) { log.error(…) }` and answers 204 whatever happened
  // (`ChainController.java:273`). A chain it could not delete would pass for deleted, the state
  // file naming it would go, and the next run would find fifteen chains nothing points at.
  for (const chain of chains) {
    await catalog.deleteChain(chain.id).catch((cause: unknown) => {
      failures.push(new Error(`${chain.name} (${chain.id}) was not deleted: ${String(cause)}`, { cause }));
    });
  }
}

/** Deletes the services the corpus chains call, after the chains, and adds a line to `failures` for each one left. */
async function deleteSeedServices(catalog: Catalog, services: readonly SeededService[], failures: Error[]): Promise<void> {
  for (const service of services) {
    await deleteService(catalog, service.kind, service.id).catch((cause: unknown) => {
      failures.push(new Error(`the service ${service.name} (${service.id}) was not deleted: ${String(cause)}`, { cause }));
    });
  }
}

/**
 * Undeploys and deletes the corpus. `E2E_KEEP=1` leaves it and says where it is.
 *
 * A failure is reported rather than swallowed, and the state file survives it. A chain that is
 * still deployed while the teardown reports green holds its route on a shared stack, and the state
 * file is the only thing left naming it.
 *
 * A chain whose **Consul key** survived is kept, the way `sweepRunToken` keeps one: the key is
 * filed under the chain id, and deleting the chain leaves it under an id nothing can address. A
 * kept chain still carries the run token in its name, so the next run's sweep finds it and tries
 * again. A failed **undeploy** keeps nothing, because the chain delete undeploys on its own —
 * `ChainService.deleteByIdIfExists` calls `deploymentService.deleteAllByChainId` before it touches
 * the row (`ChainService.java:190`) — so keeping the chain would block the call that removes the
 * route rather than protect it.
 */
export async function teardownCorpus(catalog: Catalog, corpus: SeededCorpus): Promise<void> {
  if (keepEntities()) {
    console.log(`[keep] ${corpus.chains.length} seed chains left behind for run ${corpus.run}`);
    for (const chain of corpus.chains) console.log(`[keep]   chain ${chain.name} (${chain.id})`);
    for (const service of corpus.services) console.log(`[keep]   service ${service.name} (${service.id})`);
    return;
  }

  const failures: Error[] = [];
  await deleteSeedChains(catalog, corpus.chains, failures, { undeployFirst: true });
  await deleteSeedServices(catalog, corpus.services, failures);

  await catalog.deleteCommonVariables([placeholderVariable(corpus.run)]).catch((cause: unknown) => {
    failures.push(new Error(`the variable ${placeholderVariable(corpus.run)} was not deleted: ${String(cause)}`, { cause }));
  });

  if (failures.length === 0) {
    fs.rmSync(CORPUS_STATE_FILE, { force: true });
    return;
  }
  throw new Error(
    `the seed teardown left chains of run ${corpus.run} on the stack: ${failures.map((error) => error.message).join("; ")}. ` +
      `${CORPUS_STATE_FILE} is kept, because it is what still names them.`,
  );
}

// ---------------------------------------------------------------------------
// The micro copy
// ---------------------------------------------------------------------------

/** The micro copy of the corpus, and the micro domain it is deployed to. */
export interface MicroCorpus extends SeededCorpus {
  domain: string;
  // Present until all imports pass, even between requests when no reply is pending.
  pendingImport?: Named[];
  importInFlight?: true;
  // Logging writes run in chain order. The last request can lose its response.
  loggingStarted?: number;
  variableStarted?: true;
  bulk?: { created?: string[] };
}

/** The micro domain of a run. It carries the run token, so the sweep finds a domain a run left. */
function microDomainName(run: string): string {
  return tokenized(run, "micro");
}

/**
 * How long the micro routes get to answer after `v2 /bulk`: the operator creates the pod, and
 * the engine loads every chain before it serves one.
 *
 * Measured on Docker Desktop's Kubernetes: 63 to 73 s for the 48 chains, in the seed's log line.
 */
export const MICRO_READY_TIMEOUT = 180_000;

/**
 * The named fixtures rendered with `run`, from `fixtures/chains/`, `fixtures/script/`, or the axis
 * generator's in-memory output.
 */
export async function fixtureTrees(
  names: readonly string[],
  run: string,
): Promise<Array<[string, RenderedTree]>> {
  const located = corpusFixtures([CHAIN_FIXTURE_DIR, SCRIPT_FIXTURE_DIR]);
  const generated = await renderAxisFixtures(run);
  return names.map((name) => {
    const dir = located.get(name);
    const tree = dir === undefined ? generated.get(name) : renderFixture(dir, name, run);
    if (tree === undefined) throw new Error(`no fixture directory or axis declaration holds ${name}`);
    return [name, tree];
  });
}

/**
 * Every chain fixture of the corpus, the generated axis chains named by the generator rather than
 * read off `fixtures/axes/`, which `seed` deletes and rewrites while `seed-micro` runs beside it.
 */
export function corpusChainNames(): string[] {
  return [
    ...corpusFixtureNames([CHAIN_FIXTURE_DIR, SCRIPT_FIXTURE_DIR]),
    ...axisFixtures.filter((each) => !each.handWritten).map(axisFixtureName),
  ];
}

/** Every chain fixture of the corpus, rendered with `run` and turned into the micro copy. */
export async function microCorpusTrees(run: string): Promise<Array<[string, RenderedTree]>> {
  const catalogUrl = externalSettings()?.micro?.catalogUrl;
  return (await fixtureTrees(corpusChainNames(), run)).map(([name, tree]) => [name, microCopy(name, tree, catalogUrl)]);
}

/** Every service fixture rendered with `run` and turned into the micro copy, which the micro chains call. */
export function microServiceTrees(run: string): Array<[string, RenderedTree]> {
  return serviceTrees(run).map(([name, tree]) => [name, microCopy(name, tree)]);
}

/**
 * Imports the micro copy, raises its logging, deploys it to the run's micro domain, and returns once
 * every route answers.
 *
 * The reference adapter reads the domain from the state file. External callers must point
 * services.engine at the domain they reserve for this run.
 */
export async function seedMicroCorpus(
  catalog: Catalog,
  env: Env,
  run: string,
  domain = microDomainName(run),
  file = MICRO_CORPUS_STATE_FILE,
): Promise<{ corpus: MicroCorpus; readyMs: number }> {
  const portable = externalSettings()?.micro;
  const trees = await microCorpusTrees(run);
  const fixtures = trees.map(([name]) => name);
  const { chains, services } = await importCorpus(
    catalog,
    await assembleTrees(trees),
    fixtures,
    microServiceTrees(run),
    `seed-micro-${run}.zip`,
    portable ? ({ services, chains, pendingImport = [], importInFlight }) => writeStateFile(file, {
      run, domain, services, chains, importInFlight, pendingImport: pendingImport.map(({ id, name }) => ({ id, name })),
    }) : undefined,
  );
  const corpus: MicroCorpus = { run, domain, chains, services };
  const record = (update: Pick<MicroCorpus, "loggingStarted" | "variableStarted" | "bulk">) => {
    if (portable) writeStateFile(file, Object.assign(corpus, update));
  };
  if (!portable) writeStateFile(file, corpus);

  for (const [index, chain] of chains.entries()) {
    record({ loggingStarted: index + 1 });
    await catalog.saveLoggingProperties(chain.id, seedLogging(chain.fixture));
  }
  // The build compiles the masked fields into the Integration, so the field exists before the deploy.
  const masked = chains.find((each) => each.fixture === MASKED_FIXTURE);
  if (masked) await catalog.createMaskedField(masked.id, MASKED_FIELD);
  // The micro engine substitutes placeholders once, when the domain loads its routes. `seed` writes
  // the same variable, and runs in parallel, so this seed cannot rely on it.
  record({ variableStarted: true });
  await catalog.addCommonVariables({ [placeholderVariable(run)]: placeholderValue(run) });

  record({ bulk: {} });
  const deployedAt = Date.now();
  await deployToMicroDomain(catalog, corpus.domain, chains, (created) => record({ bulk: { created } }));

  await waitForRoutes(
    env,
    chains,
    MICRO_READY_TIMEOUT,
    portable ? "Micro routes did not become ready. Check services.engine, routePrefix and the engine logs for this run."
      : `micro chains whose route never began to answer on ${corpus.domain}. The case attaches the pod's ` +
      `log, its description, and the Integration; if no pod started, read the camel-k operator log ` +
      `(e2e/k8s/README.md, camel-k)`,
  );
  return { corpus, readyMs: Date.now() - deployedAt };
}

/** The micro copy `file` records, or a failure naming its seed rather than the spec that asked. */
export function readMicroCorpusState(file: string = MICRO_CORPUS_STATE_FILE): MicroCorpus {
  const corpus = readStateFile<MicroCorpus>(file);
  if (!corpus) {
    throw new Error(
      `no readable micro corpus at ${file}: the seed project that writes it (seed-micro for the ` +
        `shared domain) did not run, ran no tests, or was killed partway through writing the file`,
    );
  }
  return corpus;
}

async function checkMicroOwnership(catalog: Catalog, corpus: MicroCorpus): Promise<Named[]> {
  const groups = await Promise.all([
    catalog.listChains(), catalog.listSystems(), catalog.listContextSystems(), catalog.listMcpSystems(),
  ]);
  const names = new Map(groups.flat().map(({ id, name }) => [id, name]));
  const mismatches = [...corpus.chains, ...corpus.services].filter(({ id, name }) => names.get(id) !== name);
  if (mismatches.length) {
    const details = mismatches.map(({ name, id }) => `${name} (${id})`).join(", ");
    throw new Error(`Cleanup failed for micro corpus. Ownership mismatches (${mismatches.length}). Check ownership of ${details}.`);
  }
  // The catalog can still commit an uploaded archive after the runner loses the connection.
  if (corpus.importInFlight) return corpus.pendingImport ?? [];
  return corpus.pendingImport?.filter(({ id }) => names.has(id)) ?? [];
}

/**
 * Deletes the micro copy's logging properties, its chains, the services they call, the placeholder
 * variable, and then its domain. Only the reference suite keeps them for E2E_KEEP or a failed
 * micro case. Standalone runs always attempt cleanup using the recorded progress.
 *
 * A chain whose logging properties survived is kept, for the reason `teardownCorpus` keeps one. The
 * domain goes last, with `DELETE /v1/catalog/domains/{domainName}`, and the state file only once
 * nothing failed.
 */
export async function teardownMicroCorpus(catalog: Catalog, corpus: MicroCorpus, file = MICRO_CORPUS_STATE_FILE): Promise<void> {
  const portable = externalSettings()?.micro;
  if (!portable && keepEntities()) {
    console.log(
      `[keep] ${corpus.chains.length} micro chains and domain ${corpus.domain} left behind for run ` +
        `${corpus.run}`,
    );
    return;
  }
  if (!portable && microCaseFailed(corpus.run)) {
    console.log(`[keep] a micro case of run ${corpus.run} failed, so domain ${corpus.domain} stays for the cluster dump`);
    return;
  }

  const unconfirmed = portable ? await checkMicroOwnership(catalog, corpus) : [];
  const failures: Error[] = [];
  await deleteSeedChains(catalog, corpus.chains, failures, {
    undeployFirst: false, loggingStarted: portable ? corpus.loggingStarted ?? 0 : undefined,
  });
  await deleteSeedServices(catalog, corpus.services, failures);
  if (!portable || corpus.variableStarted) {
    await catalog.deleteCommonVariables([placeholderVariable(corpus.run)]).catch((cause: unknown) => {
      failures.push(new Error(`the variable ${placeholderVariable(corpus.run)} was not deleted: ${String(cause)}`, { cause }));
    });
  }
  // The operator can create the domain even if the runner loses the bulk response.
  if (!portable || corpus.bulk) {
    await catalog.deleteCustomResource(corpus.domain).catch((cause: unknown) => {
      failures.push(new Error(`the micro domain ${corpus.domain} was not deleted: ${String(cause)}`, { cause }));
    });
  }

  let verification: Error | undefined;
  if (portable && corpus.bulk) {
    try {
      await verifyMicroCleanup(catalog, corpus);
    } catch (cause) {
      verification = new Error("Could not verify domain and session cleanup.", { cause });
    }
  }

  if (unconfirmed.length || failures.length || verification) {
    const summary = [
      unconfirmed.length && `Unconfirmed imports (${unconfirmed.length}).`,
      failures.length && `Failed removals (${failures.length}).`,
      verification?.message,
    ].filter(Boolean).join(" ");
    const details = unconfirmed.map(({ name, id }) => `unconfirmed import of ${name} (${id})`);
    const reason = [...details, ...failures.map((error) => error.message)].join("; ");
    throw new Error(`Cleanup failed for micro corpus. ${summary}${reason ? ` ${reason}.` : ""} See ${file}.`, {
      cause: failures.find((error) => error.cause instanceof ApiAuthorizationError)?.cause ?? verification?.cause,
    });
  }
  fs.rmSync(file, { force: true });
}

async function verifyMicroCleanup(catalog: Catalog, corpus: MicroCorpus): Promise<void> {
  await expect.poll(async () => (await catalog.listDomains()).map(({ name }) => name), {
    timeout: DEPLOY_TIMEOUT,
  }).not.toContain(corpus.domain);
  await waitForUndeployed(catalog, corpus.chains);
  const recorded = await sessionsOfRun(corpus.run);
  const ids = new Set(corpus.chains.map(({ id }) => id));
  const owned = recorded.filter(({ id }) => ids.has(id));
  if (owned.length) await deleteSessionsOfChains(owned.map(({ id }) => id));
  expect(await sessionsOfRun(corpus.run)).toEqual([]);
}
