/**
 * The path lists of `support/pr-changes.mjs`, which decide the gated jobs of the PR workflow, and the
 * `changes` job that reads them.
 *
 * Shown failing: `*` translated to `.*` ("a change elsewhere skips the vscode job"); the
 * `e2e/pages/VsCodePage.ts` entry renamed to `e2e/pages/VSCodePage.ts` ("every path matches a
 * tracked file" and "a change under each path runs the vscode job"); the job output renamed to
 * `vs-code`, and the vscode job's `if` replaced by `always()` ("the workflow gates each job on its
 * output"); the printed value negated ("the script prints one output per job");
 * the `e2e/env/host.ts` entry removed ("a change to any file the vscode project loads runs its job");
 * `--no-renames` dropped from the workflow ("the workflow gates each job on its output");
 * `e2e/pages/**` mapped to `classic` only ("a change to any file a kind job loads runs that job");
 * the `help/docs/**` rule removed ("a change to a UI bundle input runs the ui job" and the samples);
 * `e2e/specs/seed-micro/**` mapped to `micro` only (the kind job closures and the samples);
 * `e2e/specs/harness/**` and `e2e/specs/schema/**` mapped to `classic` (the samples); the
 * `classic`, `ui`, or `micro` job ungated, and the `classic`, `ui`, or `micro` job removed ("the
 * workflow gates each job on its output"); `classic`, `ui`, or `micro` dropped from the needs of
 * `kind-result`, and `cancelled` from its check ("kind-result needs every kind job and fails on a
 * failure").
 */
import { execFileSync, spawnSync } from "node:child_process";
import fs from "node:fs";
import path from "node:path";
import yaml from "js-yaml";
import { test, expect } from "@playwright/test";
import { bashExecutable, repoRoot } from "../../env/host.js";
import { suiteProjects } from "../../playwright.config.js";
import { targetSetup, type SuiteProject } from "../../env/target-setup.js";
import { laneFlags } from "../../support/lanes.mjs";
import { BUNDLE_INPUTS } from "../../support/ui-server.js";
import { withEnv } from "../../support/with-env.js";
import { JOB_PATHS, KIND_JOBS, KIND_RULES, globRegExp, jobsFor } from "../../support/pr-changes.mjs";

const E2E = path.join(repoRoot(), "e2e");
const SCRIPT = path.join(E2E, "support", "pr-changes.mjs");
const WORKFLOW = path.join(repoRoot(), ".github", "workflows", "e2e-pr.yaml");

/** A runtime import or re-export, and a bare `import "…"`. A type-only import is erased, and `check-types` reads it. */
const IMPORT = /^\s*(?:import|export)\s+(?!type\s)(?:[^"';]*?\sfrom\s+)?["'](\.[^"']+)["']/gm;

/**
 * Every file `seeds` load, relative to the repository root. The config's own imports load in every
 * project, so the stack-free job's harness run reads them.
 */
function importClosure(seeds: string[]): string[] {
  const seen = new Set<string>();
  const visit = (file: string) => {
    if (seen.has(file)) return;
    seen.add(file);
    for (const [, specifier] of fs.readFileSync(file, "utf-8").matchAll(IMPORT)) {
      const target = path.resolve(path.dirname(file), specifier);
      const found = [target, target.replace(/\.js$/, ".ts")].find((each) => fs.existsSync(each));
      if (!found) throw new Error(`${path.relative(E2E, file)} imports ${specifier}, which resolves to no file`);
      visit(found);
    }
  };
  for (const seed of seeds) visit(seed);
  return [...seen].map((file) => path.relative(repoRoot(), file).split(path.sep).join("/")).sort();
}

/** The tracked files under `paths`, relative to `cwd`. */
const tracked = (cwd: string, ...paths: string[]) =>
  execFileSync("git", ["ls-files", "--", ...paths], { cwd, encoding: "utf-8" }).split("\n").filter(Boolean);

/** Playwright's default `testMatch`. */
const DEFAULT_TEST_MATCH = /\.(spec|test)\.[cm]?[jt]sx?$/;

/** The files of each project `lane` runs: its selection, their dependencies, and their teardowns. */
function laneFiles(lane: string): string[] {
  const all = withEnv({ E2E_BROKERS: undefined }, () => suiteProjects(targetSetup("k8s")));
  const byName = new Map(all.map((each) => [each.name, each]));
  const runs = new Set<SuiteProject>();
  const visit = (name: string) => {
    const project = byName.get(name);
    if (!project || runs.has(project)) return;
    runs.add(project);
    for (const next of [...(project.dependencies ?? []), ...(project.teardown ? [project.teardown] : [])]) visit(next);
  };
  for (const flag of laneFlags(lane)) visit(flag.replace("--project=", ""));
  const regExps = (value: unknown) => [value ?? []].flat().map((each) => {
    if (!(each instanceof RegExp)) throw new Error(`a testMatch or testIgnore of ${String(each)} is not a RegExp`);
    return each;
  });
  return [...runs].flatMap((project) => {
    const match = project.testMatch ? regExps(project.testMatch) : [DEFAULT_TEST_MATCH];
    const ignore = regExps(project.testIgnore);
    return tracked(E2E, project.testDir ?? "specs")
      .map((file) => path.join(E2E, file))
      .filter((file) => {
        const name = file.split(path.sep).join("/");
        return match.some((each) => each.test(name)) && !ignore.some((each) => each.test(name));
      });
  });
}

/** What every kind job loads besides its projects: the config, the global setup and teardown, and the scripts `_e2e-kind.yaml` runs. */
const KIND_ENTRY_POINTS = [
  "playwright.config.ts",
  "env/provision.ts",
  "support/fixtures.ts",
  "support/lanes.mjs",
  "support/email-recipients.mjs",
  "registry/reconcile.mjs",
  "support/run-summary.mjs",
  "support/run-page.mjs",
  "support/run-email.mjs",
].map((file) => path.join(E2E, file));

type Step = { if?: string; id?: string; run?: string; env?: Record<string, string> };
type Job = { strategy?: { matrix: { target: string[] } }; if?: string; needs?: string | string[]; outputs?: Record<string, string>; permissions?: Record<string, string>; steps?: Step[] };

function workflowJobs() {
  return (yaml.load(fs.readFileSync(WORKFLOW, "utf-8")) as { jobs: Record<string, Job> }).jobs;
}

function runChanges(files: string[], summary = "") {
  return spawnSync(process.execPath, [SCRIPT, "-z"], {
    input: files.map((file) => file + "\0").join(""),
    encoding: "utf-8",
    env: { ...process.env, GITHUB_STEP_SUMMARY: summary },
  });
}

test.describe("pr-changes", () => {
  test("every path matches a tracked file", () => {
    const files = tracked(repoRoot());
    const globs = [...Object.values(JOB_PATHS), ...KIND_RULES.map((rule) => rule.paths)];
    const unmatched = globs.flat().filter((glob) => !files.some((file) => globRegExp(glob).test(file)));
    expect(unmatched).toEqual([]);
  });

  test("a change to any file the vscode project loads runs its job", () => {
    const seeds = execFileSync("git", ["ls-files", "specs/vscode*", "specs/schemas-build"], { cwd: E2E, encoding: "utf-8" })
      .split("\n")
      .filter((file) => /\.(ts|mjs)$/.test(file))
      .map((file) => path.join(E2E, file));
    const loaded = importClosure([...seeds, path.join(E2E, "registry", "reconcile.mjs")]);
    // The closure reaches past the trees the project's own globs name.
    expect(loaded).toEqual(expect.arrayContaining(["e2e/pages/ChainGraphPage.ts", "e2e/registry/elements.ts", "e2e/env/host.ts"]));
    const packageFiles = ["e2e/package.json", "e2e/package-lock.json", "e2e/tsconfig.json"];
    expect([...loaded, ...packageFiles].filter((file) => !jobsFor([file]).vscode)).toEqual([]);
  });

  test("a change under each path runs the vscode job", () => {
    const changed = [
      "vscode-extension/src/web/extension.ts",
      "ui/src/api/api.ts",
      "schemas/src/main/resources/conf-model/element/script.schema.yaml",
      "package.json",
      "package-lock.json",
      "e2e/specs/vscode/smoke.spec.ts",
      "e2e/specs/vscode-server/vscode-server.setup.ts",
      "e2e/specs/schemas-build/schemas-build.setup.ts",
      "e2e/specs/harness/vscode-guard.spec.ts",
      "e2e/specs/harness/schemas-build.spec.ts",
      "e2e/pages/VsCodePage.ts",
      "e2e/support/vscode-server.ts",
      "e2e/support/schemas-build.ts",
      "e2e/registry/vscode-messages.ts",
      "e2e/fixtures/vscode/workspace/chains/a/a.chain.cip.yaml",
      "e2e/playwright.config.ts",
      ".github/workflows/e2e-pr.yaml",
    ];
    expect(changed.filter((file) => !jobsFor([file]).vscode)).toEqual([]);
  });

  test("a change elsewhere skips the vscode job", () => {
    const changed = [
      "docs/README.md",
      "help/docs/index.md",
      "engine/pom.xml",
      "vscode-extension-notes.md",
      "ui-old/index.ts",
      "packages/app/settings.json",
      "e2e/specs/ui/chains.spec.ts",
      "e2e/specs/harness/target.spec.ts",
      "e2e/specs/harness/nested/vscode-guard.spec.ts",
      "e2e/support/ui-server.ts",
      "e2e/support/nested/vscode-server.ts",
      "e2e/pages/ChainsPage.ts",
      "e2e/registry/operations.cache.json",
      ".github/workflows/e2e-k8s.yaml",
    ];
    expect(changed.filter((file) => jobsFor([file]).vscode)).toEqual([]);
    expect(jobsFor([])).toEqual({ host: false, vscode: false, classic: false, micro: false, ui: false });
  });

  test("a change to any file a kind job loads runs that job", () => {
    for (const job of KIND_JOBS) {
      const loaded = importClosure([...laneFiles(job), ...KIND_ENTRY_POINTS]);
      expect(loaded, job).toContain("e2e/env/provision.ts");
      expect(loaded.filter((file) => !jobsFor([file])[job]), job).toEqual([]);
    }
    // The closures reach the files the narrower rules map, so the check above is not vacuous.
    const ui = importClosure(laneFiles("ui"));
    expect(ui).toEqual(expect.arrayContaining(["e2e/specs/ui/doc.spec.ts", "e2e/pages/ChainsPage.ts"]));
    expect(importClosure(laneFiles("classic"))).toContain("e2e/specs/seed-micro/seed-micro.teardown.ts");
    expect(importClosure(laneFiles("micro"))).toEqual(expect.arrayContaining(["e2e/specs/seed-micro/seed-micro.setup.ts", "e2e/specs/k8s/discovery.spec.ts"]));
  });

  test("a change to a UI bundle input runs the ui job", () => {
    const inputs = tracked(path.join(repoRoot(), "ui"), ...BUNDLE_INPUTS);
    expect(inputs).toEqual(expect.arrayContaining(["../help/docs/00__Overview/0__Getting_Started/readme.md", "../package-lock.json"]));
    // The bundle serves the help pages; `ui/src/components/AGENTS.md` only changes its hash.
    const files = inputs
      .map((file) => path.relative(repoRoot(), path.join(repoRoot(), "ui", file)).split(path.sep).join("/"))
      .filter((file) => file.startsWith("help/docs/") || !file.endsWith(".md"));
    expect(files.filter((file) => !jobsFor([file]).ui)).toEqual([]);
  });

  test("sample diffs decide the kind jobs", () => {
    const decide = (files: string[]) => {
      const { classic, micro, ui } = jobsFor(files);
      return { classic, micro, ui };
    };
    const none = { classic: false, micro: false, ui: false };
    const all = { classic: true, micro: true, ui: true };
    expect(decide(["ui/src/pages/Chains.tsx", "package-lock.json"]), "ui only").toEqual({ ...none, ui: true });
    expect(decide(["micro-engine/src/main/java/App.java"]), "micro-engine only").toEqual({ ...none, micro: true });
    expect(decide(["vscode-extension/src/web/test/golden/a.chain.cip.yaml"]), "golden file").toEqual({ ...none, classic: true });
    expect(decide(["vscode-extension/src/web/test/workspace/chains/a/resources/a.groovy"]), "extension workspace").toEqual({ ...none, classic: true });
    expect(decide(["vscode-extension/src/web/extension.ts"]), "extension").toEqual(none);
    expect(decide(["docs/plans/x.md", "help/README.md", ".apm/instructions/e2e.instructions.md"]), "docs only").toEqual(none);
    expect(decide(["README.md"]), "root README.md").toEqual(none);
    expect(decide(["help/docs/00__Overview/0__Getting_Started/readme.md"]), "help page").toEqual({ ...none, ui: true });
    expect(decide([".github/workflows/ui-build.yaml"]), "other workflow").toEqual(none);
    expect(decide([".github/workflows/_e2e-kind.yaml"]), "kind workflow").toEqual(all);
    expect(decide(["e2e/specs/k8s/discovery.spec.ts"]), "k8s spec").toEqual({ ...none, micro: true });
    expect(decide(["e2e/specs/seed-micro/seed-micro.teardown.ts"]), "seed-micro").toEqual({ ...none, classic: true, micro: true });
    expect(decide(["e2e/specs/vscode/smoke.spec.ts"]), "vscode spec").toEqual(none);
    expect(decide(["e2e/specs/harness/pr-changes.spec.ts"]), "harness spec").toEqual(none);
    expect(decide(["e2e/specs/schema/frozen-corpus.spec.ts"]), "schema spec").toEqual(none);
    expect(decide(["e2e/support/catalog.ts"]), "e2e only").toEqual(all);
    expect(decide(["parents/spring/pom.xml"]), "parent").toEqual(all);
    expect(decide(["integration-build-pipeline/pom.xml"]), "build pipeline").toEqual(all);
    expect(decide([]), "no change").toEqual(none);
  });

  test("tool changes preserve checks for other files", () => {
    const tools = ["tools/autonomous-fixer/scripts/weekly_report.py", ".github/linters/actionlint.yml", ".codex/config.toml", "apm.lock.yaml"];
    const skipped = { vscode: false, classic: false, micro: false, ui: false, host: false };
    for (const file of tools) expect(jobsFor([file]), file).toEqual(skipped);
    expect(jobsFor(tools)).toEqual(skipped);
    for (const file of [".github/workflows/agent-ci.yaml", "ai-service/e2e/run.py", "e2e/specs/harness/example.spec.ts"]) {
      expect(jobsFor([...tools, file]), file).toEqual({ ...skipped, host: true });
    }
    for (const file of ["engine/src/test/java/ExampleTest.java", "tools/other/run.py", ".github/linters-old/check.yml", "apm.lock.yaml.bak"]) {
      expect(jobsFor([file, ...tools]), file).toEqual({ vscode: false, classic: true, micro: true, ui: true, host: true });
    }
    expect(jobsFor([...tools, "ui/src/index.ts"])).toEqual({ ...skipped, host: true, vscode: true, ui: true });
  });

  test("Git paths keep non-ASCII characters and line breaks", async ({}, testInfo) => {
    const summary = testInfo.outputPath("summary.md");
    const result = runChanges(["tools/autonomous-fixer/tests/café.json", ".codex/one\ntwo.toml"], summary);
    expect(result.status, result.stderr).toBe(0);
    expect(result.stdout).toBe("vscode=false\nclassic=false\nmicro=false\nui=false\nhost=false\n");
    const text = fs.readFileSync(summary, "utf8");
    expect(text).toContain("café.json");
    expect(text).toContain("one\\ntwo.toml");
  });

  test("the summary identifies separate kind and VS Code rules", async ({}, testInfo) => {
    const summary = testInfo.outputPath("summary.md");
    const result = runChanges(["e2e/specs/harness/vscode-messages.spec.ts"], summary);
    expect(result.status, result.stderr).toBe(0);
    const text = fs.readFileSync(summary, "utf8");
    expect(text).toContain("kind: e2e/specs/harness/** -> skip");
    expect(text).toContain("vscode: e2e/specs/harness/vscode-*.spec.ts");
    expect(text).toContain("host: run");
    expect(text).toContain("| vscode | run |");
    expect(text).toContain("| micro | skip |");
  });

  test("the summary explains the fallback outside job outputs", async ({}, testInfo) => {
    const summary = testInfo.outputPath("summary.md");
    const files = [".codex/config.toml", "ui/src/index.ts", ...Array.from({ length: 7 }, (_, i) => `new dir/file|${i}.ts`)];
    const result = runChanges(files, summary);
    expect(result.status, result.stderr).toBe(0);
    expect(result.stdout).toBe("vscode=true\nclassic=true\nmicro=true\nui=true\nhost=true\n");
    const text = fs.readFileSync(summary, "utf8");
    expect(text).toContain("Changed files: 9 · Selected kind jobs: 3");
    expect(text).toContain("host: skip (.codex/**)");
    expect(text).toContain("kind: ui/** -> ui");
    expect(text).toContain("Fallback ** -> classic, micro, ui");
    expect(text).toContain("new dir/file|0.ts");
    expect(text).toContain("2 more");
    expect(text).not.toContain("new dir/file|6.ts");
  });

  test("the script prints one output per job", () => {
    expect(runChanges(["docs/README.md", "ui/src/index.ts"])).toMatchObject({
      status: 0,
      stdout: "vscode=true\nclassic=false\nmicro=false\nui=true\nhost=true\n",
    });
    expect(runChanges(["docs/README.md"])).toMatchObject({
      status: 0,
      stdout: "vscode=false\nclassic=false\nmicro=false\nui=false\nhost=true\n",
    });
    expect(runChanges(["engine/pom.xml"])).toMatchObject({
      status: 0,
      stdout: "vscode=false\nclassic=true\nmicro=true\nui=true\nhost=true\n",
    });
  });

  test("the workflow gates each job on its output", () => {
    const jobs = workflowJobs();
    const changes = jobs["changes"];
    const step = changes.steps?.find((each) => each.run?.includes("support/pr-changes.mjs"));
    expect(step?.id, "the changes job runs the script in a step with an id").toBeTruthy();
    // With rename detection a file moved out of a watched tree lists only its new path.
    expect(step?.run).toMatch(/git diff --name-only -z --no-renames HEAD\^1 HEAD \| node support\/pr-changes\.mjs -z /);
    const names = [...Object.keys(JOB_PATHS), ...KIND_JOBS, "host"];
    const outputs = Object.fromEntries(names.map((name) => [name, `\${{ steps.${step?.id}.outputs.${name} }}`]));
    expect(changes.outputs).toEqual(outputs);
    expect(changes.permissions).toEqual({ contents: "read" });
    for (const name of names) {
      const job = name === "host" ? "host-platforms" : name;
      expect(jobs[job]?.needs, job).toContain("changes");
      expect(jobs[job]?.if, job).toBe(`needs.changes.outputs.${name} == 'true'`);
    }
    expect(jobs["stack-free"]?.needs, "stack-free runs on every pull request").toBeUndefined();
  });

  test("both targets run AI tests and only Compose runs Python", () => {
    const jobs = workflowJobs();
    expect(jobs["host-platforms"].strategy?.matrix.target).toEqual(["compose", "k8s"]);
    const steps = jobs["host-platforms"].steps ?? [];
    const commands = (target: string) => steps
      .filter((step) => !step.if || step.if === `matrix.target == '${target}'`)
      .map((step) => step.run)
      .filter((command) => command?.includes("--project=") || command?.includes("python -m unittest"));
    expect(commands("compose")).toEqual([
      expect.stringContaining("python -m unittest"),
      expect.stringContaining("npm run test:compose -- --project=ai-tests"),
    ]);
    expect(commands("k8s")).toEqual([
      expect.stringContaining("npm run test:k8s -- --project=schema --project=harness --project=ai-tests"),
    ]);
    expect(jobs["stack-free"].steps?.some((step) => step.run?.includes("--project=schema --project=harness"))).toBe(true);
  });

  test("the result gate checks host and kind failures", () => {
    const jobs = workflowJobs();
    const result = jobs["kind-result"];
    // A failed `changes` skips every kind job, and a skipped job passes.
    expect(result?.needs).toEqual(["changes", "host-platforms", ...KIND_JOBS]);
    expect(result?.if).toBe("always()");
    const [check] = result?.steps ?? [];
    expect(check?.env?.RESULTS).toBe("${{ join(needs.*.result, ' ') }}");
    const status = (results: string) => spawnSync(bashExecutable(), ["-e", "-c", check?.run ?? ""], { env: { ...process.env, RESULTS: results } }).status;
    expect(status("success success")).toBe(0);
    expect(status("success skipped")).toBe(0);
    expect(status("success failure")).toBe(1);
    expect(status("cancelled skipped")).toBe(1);
  });
});
