/**
 * Which gated jobs of `.github/workflows/e2e-pr.yaml` a pull request needs, from the paths it
 * changes. The `changes` job pipes the diff in and appends the output to `$GITHUB_OUTPUT`:
 *
 *     git diff --name-only -z --no-renames HEAD^1 HEAD | node support/pr-changes.mjs -z
 *
 * With `-z`, the script reads NUL-separated paths. Otherwise it reads one path per line.
 * It prints one `<job>=true` or `<job>=false` line per job including the host matrix.
 */
import fs from "node:fs";
import { fileURLToPath } from "node:url";

/**
 * The paths, relative to the repository root, whose change runs each job. `**` matches any run of
 * characters, `/` included, and `*` any run without a `/`. The `vscode` list holds every file the
 * project's specs and setups import, which `specs/harness/pr-changes.spec.ts` checks.
 *
 * @type {Record<string, string[]>}
 */
export const JOB_PATHS = {
  vscode: [
    "vscode-extension/**",
    "ui/**",
    "schemas/**",
    "package*.json",
    "e2e/specs/vscode*/**",
    "e2e/specs/schemas-build/**",
    "e2e/specs/harness/vscode-*.spec.ts",
    "e2e/specs/harness/schemas-build.spec.ts",
    "e2e/pages/VsCodePage.ts",
    "e2e/pages/ChainGraphPage.ts",
    "e2e/pages/TableView.ts",
    "e2e/support/vscode-*",
    "e2e/support/schemas-build.ts",
    "e2e/support/absent.ts",
    "e2e/support/build-*.ts",
    "e2e/support/colors.ts",
    "e2e/support/dialog-ready.ts",
    "e2e/support/known-defect.ts",
    "e2e/support/pick-option.ts",
    "e2e/support/poll.ts",
    "e2e/support/process-group.ts",
    "e2e/support/report.ts",
    "e2e/support/run.ts",
    "e2e/support/run-token.ts",
    "e2e/support/run-history.mjs",
    "e2e/support/run-model.mjs",
    "e2e/support/run-report.mjs",
    "e2e/support/run-summary.mjs",
    "e2e/support/state-file.ts",
    "e2e/support/suite-expect.ts",
    "e2e/support/zip.ts",
    "e2e/env/compose-containers.ts",
    "e2e/env/containers.ts",
    "e2e/env/host.ts",
    "e2e/env/index.ts",
    "e2e/env/target.ts",
    "e2e/env/suite-extension.ts",
    "e2e/env/platform-http.ts",
    "e2e/env/external-*.ts",
    "e2e/registry/vscode-messages.ts",
    "e2e/registry/discriminators.ts",
    "e2e/registry/elements.ts",
    "e2e/registry/operations.ts",
    "e2e/registry/reconcile.mjs",
    "e2e/fixtures/vscode/**",
    "e2e/fixtures/templating.ts",
    "e2e/playwright.config.ts",
    "e2e/package.json",
    "e2e/package-lock.json",
    "e2e/tsconfig.json",
    ".github/workflows/e2e-pr.yaml",
  ],
};

/** The jobs that call `_e2e-kind.yaml`, each with the lane of its name in `support/lanes.mjs`. */
export const KIND_JOBS = ["classic", "micro", "ui"];

// Host checks read files outside e2e/, including workflows and schema samples.
const TOOL_PATHS = ["tools/autonomous-fixer/**", ".github/linters/**", ".codex/**", "apm.lock.yaml"];

/**
 * The kind jobs a changed path runs. The first rule with a matching path decides, and the last
 * matches every path. `specs/harness/pr-changes.spec.ts` checks that a rule naming fewer jobs than
 * all three leaves out no job whose specs and setups import the file. A file a job reads without
 * importing it needs a rule of its own, as the first two show.
 *
 * @type {{ paths: string[]; jobs: string[] }[]}
 */
export const KIND_RULES = [
  { paths: TOOL_PATHS, jobs: [] },
  // `specs/api/extension-output.spec.ts` reads the extension's goldens and its test workspace.
  { paths: ["vscode-extension/src/web/test/golden/**", "vscode-extension/src/web/test/workspace/**"], jobs: ["classic"] },
  // The UI bundle copies the help pages, and `specs/ui/doc.spec.ts` reads their headings. They are
  // Markdown, so this rule comes before the documentation rule.
  { paths: ["help/docs/**"], jobs: ["ui"] },
  {
    paths: [
      "help/**",
      "*.md",
      "**/*.md",
      "ai-service/**",
      "checkstyle/**",
      "integration-build-maven-plugin/**",
      ".agents/**",
      ".apm/**",
      ".claude/**",
      ".cursor/**",
    ],
    jobs: [],
  },
  { paths: [".github/workflows/e2e-*.yaml", ".github/workflows/_e2e-kind.yaml"], jobs: KIND_JOBS },
  { paths: [".github/workflows/**"], jobs: [] },
  { paths: ["ui/**", "package-lock.json"], jobs: ["ui"] },
  { paths: ["vscode-extension/**"], jobs: [] },
  { paths: ["micro-engine/**"], jobs: ["micro"] },
  { paths: ["e2e/specs/ui/**", "e2e/pages/**", "e2e/support/dialog-ready.ts"], jobs: ["ui"] },
  { paths: ["e2e/specs/vscode*/**"], jobs: [] },
  { paths: ["e2e/specs/k8s/**"], jobs: ["micro"] },
  // Its teardown runs in `classic` too, through `suite-teardown`, the teardown of `brokers-seed`.
  { paths: ["e2e/specs/seed-micro/**"], jobs: ["classic", "micro"] },
  // The `stack-free` job runs these specs on every pull request.
  { paths: ["e2e/specs/harness/**", "e2e/specs/schema/**"], jobs: [] },
  { paths: ["**"], jobs: KIND_JOBS },
];

/** @param {string} glob */
export function globRegExp(glob) {
  const source = glob
    .split("**")
    .map((part) =>
      part
        .split("*")
        .map((literal) => literal.replace(/[.+?^${}()|[\]\\]/g, "\\$&"))
        .join("[^/]*"),
    )
    .join(".*");
  return new RegExp(`^${source}$`, "s");
}

const rules = KIND_RULES.flatMap(({ paths, jobs }) =>
  paths.map((glob) => ({ glob, pattern: globRegExp(glob), jobs })),
);
const toolRule = firstMatch(TOOL_PATHS);
const selectors = Object.entries(JOB_PATHS).map(([job, paths]) => ({ job, match: firstMatch(paths) }));

/** @param {string[]} files paths relative to the repository root */
function decide(files) {
  const selected = new Set();
  /** @type {Map<string, string[]>} */
  const groups = new Map();
  for (const file of files) {
    const rule = rules.find(({ pattern }) => pattern.test(file));
    if (!rule) throw new Error(`No kind rule matches ${file}`);
    for (const job of rule.jobs) selected.add(job);
    const kind = rule.glob === "**" ? "Fallback **" : rule.glob;
    const tool = toolRule(file);
    if (!tool) selected.add("host");
    const reasons = [
      `kind: ${kind} -> ${rule.jobs.join(", ") || "skip"}`,
      `host: ${tool ? `skip (${tool})` : "run (outside tooling exclusions)"}`,
    ];
    for (const { job, match } of selectors) {
      const glob = match(file);
      if (glob) selected.add(job);
      reasons.push(`${job}: ${glob ?? "skip"}`);
    }
    const label = reasons.join(" | ");
    const examples = groups.get(label) ?? [];
    examples.push(file);
    groups.set(label, examples);
  }
  const names = [...Object.keys(JOB_PATHS), ...KIND_JOBS, "host"];
  const jobs = Object.fromEntries(names.map((name) => [name, selected.has(name)]));
  return { jobs, groups };
}

/** @param {string[]} files paths relative to the repository root */
export function jobsFor(files) {
  return decide(files).jobs;
}

/** @param {string[]} globs */
function firstMatch(globs) {
  const patterns = globs.map((glob) => ({ glob, pattern: globRegExp(glob) }));
  return (/** @type {string} */ file) => patterns.find(({ pattern }) => pattern.test(file))?.glob;
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const separator = process.argv.includes("-z") ? "\0" : "\n";
  const files = fs.readFileSync(0, "utf-8").split(separator).filter(Boolean);
  const { jobs, groups } = decide(files);
  for (const [job, runs] of Object.entries(jobs)) console.log(`${job}=${runs}`);

  if (process.env.GITHUB_STEP_SUMMARY) {
    const kind = KIND_JOBS.filter((job) => jobs[job]);
    const lines = [
      "## Changed paths",
      "",
      `Changed files: ${files.length} · Selected kind jobs: ${kind.length}`,
      "",
      "| Job | Decision |",
      "| --- | --- |",
      ...Object.entries(jobs).map(([name, runs]) => `| ${name} | ${runs ? "run" : "skip"} |`),
      "",
      "Matching rules and sample paths",
      "",
    ];
    // Keep file names inside an indented Markdown code block.
    for (const [label, paths] of groups) {
      lines.push(`    ${label}`, ...paths.slice(0, 5).map((file) => `      ${JSON.stringify(file)}`));
      if (paths.length > 5) lines.push(`      ${paths.length - 5} more`);
    }
    fs.appendFileSync(process.env.GITHUB_STEP_SUMMARY, lines.join("\n") + "\n");
  }
}
