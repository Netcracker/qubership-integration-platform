import fs from "node:fs";
import { mock } from "node:test";
import { expect, type APIRequestContext, type TestInfo } from "@playwright/test";
import { platformTest as test } from "./platform-test.js";
import type { Env } from "../../env/index.js";
import { assertExternalAuthorized, inAuthPhase } from "../../env/external-auth.js";
import type { FullResult, TestCase, TestResult } from "@playwright/test/reporter";
import ProtectedReporter from "../../portable/external-reporter.js";
import { Catalog, type Named } from "../../support/catalog.js";
import { SERVICE_IMPORTS, readMicroCorpusState, seedMicroCorpus, teardownMicroCorpus } from "../../support/corpus.js";
import { EXAMPLE_RUN_TOKEN as run } from "../../support/run.js";

const domain = "test-micro";
const journalHint = "See owned/.e2e-k8s-micro-corpus.json.";

function protectedFailure(info: TestInfo, error: Error) {
  const outputFile = info.outputPath("report.json");
  const reporter = new ProtectedReporter({ outputFile });
  const messages: string[] = [];
  const stderr = mock.method(console, "error", (message: string) => messages.push(message));
  const stdout = mock.method(console, "log", (message: string) => messages.push(message));
  try {
    reporter.onTestEnd({ titlePath: () => [info.title], expectedStatus: "passed" } as TestCase,
      { status: "failed", errors: [error] } as unknown as TestResult);
    reporter.onEnd({ status: "failed" } as FullResult);
  } finally {
    stderr.mock.restore();
    stdout.mock.restore();
  }
  const raw = fs.readFileSync(outputFile, "utf8");
  expect(raw + messages.join(" ")).not.toContain("private");
  const entry = JSON.parse(raw).cases[0];
  for (const field of [entry.cleanup, entry.authorization]) {
    if (field) expect(messages.join(" ")).toContain(field);
  }
  return entry;
}

function scenario(request: APIRequestContext, info: TestInfo) {
  const file = info.outputPath("corpus.json");
  process.env.QIP_E2E_EXTERNAL = JSON.stringify({
    run, micro: { domain, catalogUrl: "http://catalog.invalid" },
    services: { "sessions-management": "http://sessions.invalid" },
  });
  const read = () => readMicroCorpusState(file);
  const catalog = new Catalog(request, "http://catalog.invalid");
  const imported: Named[] = [];
  const byKind = new Map<string, Named[]>();
  const deleted: string[] = [];
  const variables: string[] = [];
  const domains: string[] = [];
  const logged: string[] = [];
  const cleared: string[] = [];
  const events: string[] = [];
  const receipt = (path: string, first = "CREATED") => {
    const chains = path === "chains";
    const items = read().pendingImport!;
    const saved = first === "ERROR" ? items.slice(1) : items;
    byKind.set(path, saved);
    imported.push(...saved);
    const rows = items.map(({ id }, index) => ({ id, status: index ? "CREATED" : first }));
    return { status: () => first === "ERROR" ? 207 : 200, text: async () => "", json: async () => chains ? { chains: rows } : rows };
  };
  const remove = async (id: string) => { deleted.push(id); };
  Object.assign(catalog, {
    raw: async () => ({ status: () => 404 }),
    importArchive: async (path: string) => receipt(path),
    importChains: async () => receipt("chains"),
    saveLoggingProperties: async (id: string) => logged.push(id),
    createMaskedField: async () => {},
    addCommonVariables: async () => [],
    deployChains: async () => { events.push("bulk"); throw new Error("lost reply"); },
    listChains: async () => byKind.get("chains") ?? [],
    listSystems: async () => byKind.get(SERVICE_IMPORTS.service!) ?? [],
    listContextSystems: async () => byKind.get(SERVICE_IMPORTS["context-service"]!) ?? [],
    listMcpSystems: async () => byKind.get(SERVICE_IMPORTS["mcp-service"]!) ?? [],
    deleteChain: remove, deleteSystem: remove, deleteContextSystem: remove, deleteMcpSystem: remove,
    deleteLoggingProperties: async (id: string) => cleared.push(id),
    deleteCommonVariables: async (keys: string[]) => { variables.push(...keys); events.push("variable"); },
    deleteCustomResource: async (name: string) => { domains.push(name); events.push("domain"); },
    listDomains: async () => [],
    runtimeDeployments: async () => { events.push("runtime"); return {}; },
  });
  const seed = () => inAuthPhase("setup", () => seedMicroCorpus(catalog, {} as Env, run, domain, file));
  const cleanup = async (sessions: typeof fetch = async () => Response.json({ sessions: [] })) => {
    const original = globalThis.fetch;
    globalThis.fetch = async (url, init) => {
      events.push(init?.method === "DELETE" ? "delete sessions" : "search");
      return sessions(url, init);
    };
    try {
      await teardownMicroCorpus(catalog, read(), file);
    } finally {
      globalThis.fetch = original;
    }
  };
  const report = async () => {
    const error = await cleanup().then(() => null, (cause: Error) => cause);
    expect(error).toBeInstanceOf(Error);
    expect(fs.existsSync(file)).toBe(true);
    return protectedFailure(info, error!).cleanup;
  };
  return { file, catalog, seed, read, receipt, cleanup, report, imported, byKind, variables, domains, deleted, logged, cleared, events };
}

async function lostImport(request: APIRequestContext, info: TestInfo) {
  const s = scenario(request, info);
  const first = s.catalog.importArchive;
  s.catalog.importArchive = async (...args) => {
    if (args[0] === "/v1/import/system") return first(...args);
    const items = s.read().pendingImport!;
    s.byKind.set(args[0], items);
    s.imported.push(...items);
    throw new Error("Lost import response");
  };
  await expect(s.seed()).rejects.toThrow("Lost import response");
  expect(s.read().pendingImport).toHaveLength(1);
  return s;
}

test.describe("micro lifecycle", () => {
  test("keeps a service without an import receipt", async ({ request }, info) => {
    const s = await lostImport(request, info);
    expect(await s.report()).toBe(`Cleanup failed for micro corpus. Unconfirmed imports (1). ${journalHint}`);
    expect(s.deleted).toEqual(s.imported.slice(0, -1).map(({ id }) => id));
  });

  test("reports unconfirmed imports and failed removals", async ({ request }, info) => {
    const s = await lostImport(request, info);
    s.catalog.deleteSystem = async () => { throw new Error("private response"); };
    expect(await s.report()).toBe(
      `Cleanup failed for micro corpus. Unconfirmed imports (1). Failed removals (${s.imported.length - 1}). ${journalHint}`,
    );
    expect(s.deleted).toEqual([]);
  });

  test("keeps imports when their names change", async ({ request }, info) => {
    const s = await lostImport(request, info);
    for (const item of s.imported) item.name = "another run";
    expect(await s.report()).toBe(
      `Cleanup failed for micro corpus. Ownership mismatches (${s.imported.length - 1}). ${journalHint}`,
    );
    expect(s.deleted).toEqual([]);
  });

  for (const kind of ["service", "chain"] as const) {
    test(`stops before import after a denied ${kind} delete`, async ({ request }, info) => {
      const s = scenario(request, info);
      Object.assign(s.catalog, {
        raw: async (_method: string, url: string) => ({
          status: () => url.startsWith("/v1/chains/") === (kind === "chain") ? 403 : 404,
          ok: () => false,
          url: () => url,
        }),
      });
      await expect(s.seed()).rejects.toThrow("API authorization failed for runtime-catalog during setup (HTTP 403)");
      expect(s.imported).toEqual([]);
      expect(fs.existsSync(s.file)).toBe(false);
    });

    const key = kind === "chain" ? "chains" : "/v1/import/system";
    const operation = kind === "chain" ? "importChains" : "importArchive";

    test(`removes confirmed ${kind} rows after HTTP 207`, async ({ request }, info) => {
      const s = scenario(request, info);
      Object.assign(s.catalog, { [operation]: async () => s.receipt(key, "ERROR") });
      await expect(s.seed()).rejects.toThrow(/207/);
      expect(s.byKind.get(key)!.length).toBeGreaterThan(0);
      await s.cleanup();
      expect(s.deleted.sort()).toEqual(s.imported.map(({ id }) => id).sort());
      expect(fs.existsSync(s.file)).toBe(false);
    });

    test(`keeps the journal while a ${kind} import may still commit`, async ({ request }, info) => {
      const s = scenario(request, info);
      Object.assign(s.catalog, { [operation]: async () => { throw new Error("lost receipt"); } });
      await expect(s.seed()).rejects.toThrow("lost receipt");
      const pending = s.read().pendingImport!;
      expect(await s.report()).toContain(`Unconfirmed imports (${pending.length}).`);
      expect(s.deleted.sort()).toEqual(s.imported.map(({ id }) => id).sort());
      expect(s.read().pendingImport).toEqual(pending);
    });

    test(`reports a denied ${kind} import`, async ({ request }, info) => {
      const s = scenario(request, info);
      Object.assign(s.catalog, { [operation]: async () => ({ status: () => 403, text: async () => "private" }) });
      const failure = await s.seed().then(() => null, (error: Error) => error);
      expect(protectedFailure(info, failure!).authorization).toContain("runtime-catalog during setup (HTTP 403)");
      await s.cleanup();
      expect(fs.existsSync(s.file)).toBe(false);
    });

    test(`keeps an updated ${kind} from a mixed receipt`, async ({ request }, info) => {
      const s = scenario(request, info);
      let updated: Named;
      const mixed = async () => {
        updated = s.read().pendingImport![0];
        return s.receipt(key, "UPDATED");
      };
      Object.assign(s.catalog, { [operation]: mixed });
      await expect(s.seed()).rejects.toThrow(/UPDATED/);
      expect(s.read().pendingImport).toEqual([updated!]);
      expect(await s.report()).toBe(`Cleanup failed for micro corpus. Unconfirmed imports (1). ${journalHint}`);
      expect(s.deleted.sort()).toEqual(s.imported.map(({ id }) => id).filter((id) => id !== updated.id).sort());
    });
  }

  test("clears only the logging writes that started", async ({ request }, info) => {
    const s = scenario(request, info);
    s.catalog.saveLoggingProperties = async (id) => { s.logged.push(id); throw new Error("logging"); };
    await expect(s.seed()).rejects.toThrow("logging");
    await s.cleanup();
    expect(s.logged).toHaveLength(1);
    expect(s.cleared).toEqual(s.logged);
    expect(s.events).toEqual([]);
    expect(s.deleted.sort()).toEqual(s.imported.map(({ id }) => id).sort());
    expect(fs.existsSync(s.file)).toBe(false);
  });

  test("skips domain removal after a failed variable write", async ({ request }, info) => {
    const s = scenario(request, info);
    s.catalog.addCommonVariables = async () => { throw new Error("variable"); };
    await expect(s.seed()).rejects.toThrow("variable");
    await s.cleanup();
    expect(s.cleared).toEqual(s.logged);
    expect(s.events).toEqual(["variable"]);
    expect(s.variables).toEqual([`e2e-${run}-placeholder`]);
    expect(s.domains).toEqual([]);
    expect(fs.existsSync(s.file)).toBe(false);
  });

  test("stops all cleanup when a chain changes owner", async ({ request }, info) => {
    const s = scenario(request, info);
    await expect(s.seed()).rejects.toThrow("lost reply");
    s.byKind.get("chains")![0].name = "another run";
    await expect(s.cleanup()).rejects.toThrow("Check ownership");
    expect(s.events).toEqual(["bulk"]);
    expect(s.deleted).toEqual([]);
    expect(s.cleared).toEqual([]);
    expect(fs.existsSync(s.file)).toBe(true);
  });

  test("retains confirmed deployments from a mixed bulk", async ({ request }, info) => {
    const s = scenario(request, info);
    Object.assign(s.catalog, {
      deployChains: async (ids: string[]) => {
        s.events.push("bulk");
        return ids.map((chainId, index) => ({ chainId, status: index ? "CREATED" : "FAILED_SNAPSHOT" }));
      },
    });
    await expect(s.seed()).rejects.toThrow("FAILED_SNAPSHOT");
    const corpus = s.read();
    expect(corpus.bulk?.created).toEqual(corpus.chains.slice(1).map(({ id }) => id));
    await s.cleanup();
    expect(s.events).toEqual(["bulk", "variable", "domain", "runtime", "search", "search"]);
    expect(fs.existsSync(s.file)).toBe(false);
  });

  test("waits for runtime removal before deleting sessions", async ({ request }, info) => {
    const s = scenario(request, info);
    await expect(s.seed()).rejects.toThrow("lost reply");
    const corpus = s.read();
    expect(corpus.bulk).toEqual({});
    const chain = corpus.chains[0];
    let running = true;
    Object.assign(s.catalog, {
      runtimeDeployments: async () => {
        s.events.push("runtime");
        if (!running) return {};
        running = false;
        return { [chain.id]: [{}] };
      },
    });
    const removed: string[] = [];
    let first = true;
    await s.cleanup(async (url, init) => {
      if (init?.method === "DELETE") {
        removed.push(...new URL(String(url)).searchParams.getAll("chainIds"));
        return new Response(null, { status: 204 });
      }
      const sessions = first ? [{ chainId: chain.id, chainName: chain.name }, { chainId: "foreign", chainName: chain.name }] : [];
      first = false;
      return Response.json({ sessions });
    });
    expect(s.events).toEqual(["bulk", "variable", "domain", "runtime", "runtime", "search", "search", "delete sessions", "search"]);
    expect(removed).toEqual([chain.id]);
    expect(s.domains).toEqual([domain]);
    expect(s.variables).toEqual([`e2e-${run}-placeholder`]);
    expect(s.deleted.sort()).toEqual(s.imported.map(({ id }) => id).sort());
    expect(s.cleared).toEqual(s.logged);
    expect(fs.existsSync(s.file)).toBe(false);
  });

  test("keeps the journal if sessions remain", async ({ request }, info) => {
    const s = scenario(request, info);
    await expect(s.seed()).rejects.toThrow("lost reply");
    const chain = s.read().chains[0];
    await expect(s.cleanup(async (url) => Response.json({
      sessions: String(url).endsWith("offset=0") ? [{ chainId: "foreign", chainName: chain.name }] : [],
    }))).rejects.toThrow("Could not verify domain and session cleanup");
    expect(s.events).not.toContain("delete sessions");
    expect(fs.existsSync(s.file)).toBe(true);
  });

  test("reports a denied removal and failed verification", async ({ request }, info) => {
    const s = scenario(request, info);
    await expect(s.seed()).rejects.toThrow("lost reply");
    s.catalog.deleteCustomResource = async () => assertExternalAuthorized(403, "runtime-catalog");
    s.catalog.listDomains = async () => { throw new Error("private verification detail"); };
    const error = await inAuthPhase("cleanup", () => s.cleanup()).then(() => null, (cause: Error) => cause);
    const entry = protectedFailure(info, error!);
    expect(entry.authorization).toContain("runtime-catalog during cleanup (HTTP 403)");
    expect(entry.cleanup).toBe(
      `Cleanup failed for micro corpus. Failed removals (1). Could not verify domain and session cleanup. ${journalHint}`,
    );
    expect(fs.existsSync(s.file)).toBe(true);
  });

  test("keeps removal counts when verification also fails", async ({ request }, info) => {
    const s = scenario(request, info);
    await expect(s.seed()).rejects.toThrow("lost reply");
    s.catalog.deleteCustomResource = async () => { throw new Error("private removal detail"); };
    s.catalog.listDomains = async () => { throw new Error("private verification detail"); };
    expect(await s.report()).toBe(
      `Cleanup failed for micro corpus. Failed removals (1). Could not verify domain and session cleanup. ${journalHint}`,
    );
  });
});
