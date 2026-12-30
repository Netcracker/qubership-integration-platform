import { mkdirSync, writeFileSync } from "node:fs";
import path from "node:path";
import type { Reporter, TestCase, TestResult, FullResult, FullConfig, Suite, TestError } from "@playwright/test/reporter";
import { runFilters } from "../registry/elements.js";

const authorizationMessage = /^(?:(?:Aggregate)?Error: )?((?:API authorization failed for (?:runtime-catalog|engine|sessions-management|testing-service) during (?:test|setup|cleanup)(?: \(HTTP (?:401|403)\))?|UI authorization failed during (?:login|test \(HTTP (?:401|403)\)))\.)/;
const microCleanupMessage = /^(?:Error: )?(Cleanup failed for micro corpus\.(?: Could not verify domain and session cleanup\.| (?:Ownership mismatches|Unconfirmed imports|Failed removals) \(\d+\)\.){1,3})/;
const cleanupMessage = /^(?:(?:Aggregate)?Error: )?(Cleanup failed for [a-z-]+ [0-9a-z-]+\.|Endpoint mock cleanup failed for (?:[0-9a-f-]{36}(?: \(HTTP [1-5]\d\d\))?, )*[0-9a-f-]{36}(?: \(HTTP [1-5]\d\d\))?\.)/i;

const brokerMessage = /^(?:Error: )?(Cannot connect to the external (?:kafka|rabbitmq|pubsub|sftp) broker from the runner\. Check its host address and credentials\.)/;

const requirementMessage = /^(?:Error: )?(External project "[a-z0-9-]+" requires (?:sourceRoot|dedicatedStand: true|a stand adapter with a target\(\) implementation|adapter\.brokers\.restart|services\["[a-z-]+"\]|proxy or ui|a healthy [a-z-]+ service \((?:HTTP \d{3}|expected status UP)\))\.)/i;
const microMessage = /^(?:Error: )?(The "runtime-micro" suite could not read engine logs\. Check micro\.engineLogs and its permissions\.|The temporary micro domain already exists\. Reserve a new domain for this run\.|The borrowed micro domain is missing\. Set deployment\.domain to an existing micro domain\.)/;

const deploymentMessage = /^(?:(?:Aggregate)?Error: )?(Deployment cleanup is unconfirmed\. Check the deployment against the record in owned\/ before removing it\.)/;

const healthMessage = /^(?:Error: )?(Could not reach (?:runtime-catalog|engine|sessions-management|testing-service) for its health check\. Check the service URL and network access\.)/;
const routeMessage = /^(?:Error: )?(Micro routes did not become ready\. Check services\.engine, routePrefix and the engine logs for this run\.)/;

function summarize(errors: readonly TestError[], microJournal = "owned/.e2e-k8s-micro-corpus.json") {
  const authorization = new Set<string>();
  const cleanup = new Set<string>();
  const brokers = new Set<string>();
  const requirements = new Set<string>();
  for (const error of errors) {
    for (let current: TestError | undefined = error; current; current = current.cause) {
      const message = current.message ?? "";
      const requirement = requirementMessage.exec(message)?.[1] ?? microMessage.exec(message)?.[1]
        ?? healthMessage.exec(message)?.[1] ?? routeMessage.exec(message)?.[1];
      if (requirement) requirements.add(requirement);
      const denied = authorizationMessage.exec(message)?.[1];
      if (denied) authorization.add(denied);
      const broker = brokerMessage.exec(message)?.[1];
      if (broker) brokers.add(broker);
      const deployment = deploymentMessage.exec(message)?.[1];
      if (deployment) cleanup.add(deployment);
      const micro = microCleanupMessage.exec(message)?.[1];
      if (micro) {
        cleanup.add(`${micro} See ${microJournal}.`);
        continue;
      }
      const owned = cleanupMessage.exec(message)?.[1];
      if (owned) {
        const http = /^(?:Error: )?(?:GET|POST|PATCH|DELETE|PUT) https?:\/\/\S+ answered ([1-5]\d\d)[:.]/.exec(current.cause?.message ?? "");
        cleanup.add(http ? `${owned} HTTP ${http[1]}.` : owned);
      }
    }
  }
  return {
    authorization: [...authorization].join(" ") || undefined,
    cleanup: [...cleanup].join(" ") || undefined,
    broker: [...brokers].join(" ") || undefined,
    requirement: [...requirements].join(" ") || undefined,
  };
}

const coverageTypes = new Set(["covers", "reached", "struck", "vscode-message"]);

function coverageReport(config: FullConfig, suite: Suite, suiteDir: string) {
  const suites = new Map<string, { file: string; specs: object[] }>();
  for (const test of suite.allTests()) {
    const file = path.relative(suiteDir, test.location.file).split(path.sep).join("/");
    let entry = suites.get(file);
    if (!entry) {
      entry = { file, specs: [] };
      suites.set(file, entry);
    }
    const project = test.parent.project()!;
    entry.specs.push({
      id: test.id,
      file,
      line: test.location.line,
      title: test.titlePath().slice(3).join(" › "),
      tags: test.tags.map((tag) => tag.replace(/^@/, "")),
      tests: [{
        projectName: project.name,
        status: test.outcome(),
        expectedStatus: test.expectedStatus,
        annotations: test.annotations.filter(({ type }) => coverageTypes.has(type)),
        results: test.results.map(({ status, duration }) => ({ status, duration })),
      }],
    });
  }
  return {
    config: {
      metadata: { target: config.metadata.target },
      argv: runFilters({ config: { argv: config.argv } }).length ? ["test", "--grep", "<filtered>"] : [],
      projects: config.projects.map(({ name, metadata }) => ({ name, metadata: { group: metadata.group } })),
    },
    suites: [...suites.values()],
  };
}

export default class ProtectedReporter implements Reporter {
  private readonly outputFile: string;
  private readonly microJournal?: string;
  private readonly suiteDir: string | undefined;
  private started?: { config: FullConfig; suite: Suite };
  private readonly listOnly = process.argv.includes("--list");
  private readonly cases: Array<{ title: string[]; status: string; requirement?: string; authorization?: string; cleanup?: string; broker?: string }> = [];

  constructor(options: { outputFile: string; suiteDir?: string; microJournal?: string }) {
    this.outputFile = options.outputFile;
    this.microJournal = options.microJournal;
    this.suiteDir = options.suiteDir;
  }

  onBegin(config: FullConfig, suite: Suite): void {
    this.started = { config, suite };
    if (!this.listOnly) return;
    for (const test of suite.allTests()) console.log(test.titlePath().filter(Boolean).join(" › "));
  }

  onError(error: TestError): void {
    const { authorization, cleanup, broker, requirement } = summarize([error], this.microJournal);
    console.error([authorization, cleanup, requirement, broker].filter(Boolean).join(" ") || "External suite runner error.");
  }

  onTestEnd(test: TestCase, result: TestResult): void {
    const { authorization, cleanup, broker, requirement } = summarize(result.errors, this.microJournal);
    const entry = { title: test.titlePath().filter(Boolean), status: result.status, authorization, cleanup, broker, requirement };
    this.cases.push(entry);
    if (result.status !== test.expectedStatus) {
      const hint = cleanup && !cleanup.includes(".e2e-k8s-micro-corpus.json") && !cleanup.includes("owned/") ? " See the owned resource records." : "";
      console.error(`${entry.title.join(" › ")}: ${result.status}.${requirement ? ` ${requirement}` : ""}${authorization ? ` ${authorization}` : ""}${cleanup ? ` ${cleanup}${hint}` : ""}${broker ? ` ${broker}` : ""}`);
    }
  }

  onEnd(result: FullResult): void {
    if (this.listOnly) return;
    mkdirSync(path.dirname(this.outputFile), { recursive: true });
    const coverage = this.suiteDir && this.started
      ? coverageReport(this.started.config, this.started.suite, this.suiteDir)
      : undefined;
    writeFileSync(this.outputFile, JSON.stringify({ status: result.status, cases: this.cases, ...coverage }, null, 2) + "\n");
    console.log(`External suite ${result.status}. Report: ${this.outputFile}`);
  }

  printsToStdio(): boolean {
    return true;
  }
}
