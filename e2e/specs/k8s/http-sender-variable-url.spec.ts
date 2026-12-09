/**
 * External calls reach a receiver through the egress gateway with an address supplied by a variable.
 * The receiver reports its identity and the request it received.
 *
 * Shown failing: the base catalog returned 500 while creating snapshots for the classic HTTP and
 * GraphQL senders whose common variable supplied the whole base URL.
 */
import type { APIRequestContext } from "@playwright/test";
import { test, expect, type WorkerFolder } from "../../support/fixtures.js";
import { withBuilt, type Built } from "../../support/cleanup.js";
import {
  ENGINE_CASE_TIMEOUT,
  MICRO_READY_TIMEOUT,
  waitForDeployed,
  waitForRoutes,
  type SeedChain,
} from "../../support/corpus.js";
import {
  createStepsChain,
  deleteDomain,
  deployToDomain,
  tokenedDomain,
  type ChainStep,
  type TokenedDomain,
} from "../../support/deployable.js";
import { CLASSIC_ENGINE_SERVICE, microServiceOf } from "../../support/kube.js";
import { ensureSecretFixture } from "../../support/secret-fixture.js";
import { SECRET_FIXTURE_NAME, tokenized } from "../../support/run.js";
import { coversBehavior } from "../../registry/covers.js";
import type { Catalog } from "../../support/catalog.js";
import type { EngineKind, Env } from "../../env/index.js";

const ENGINE_HOST = `${CLASSIC_ENGINE_SERVICE}:8080`;
const ENGINE_ADDRESS = `http://${ENGINE_HOST}`;
const GATEWAY_TIMEOUT = 60_000;

interface CaseFixtures {
  catalog: Catalog;
  env: Env;
  folder: WorkerFolder;
  run: string;
}

interface ReceiverCase {
  deploy: (chains: SeedChain[]) => Promise<void>;
  outbound: Env;
  target: TokenedDomain | undefined;
  receiver: SeedChain;
  receiverPath: string;
  built: Built;
  what: string;
}

async function deployClassic(catalog: Catalog, env: Env, chains: SeedChain[]): Promise<void> {
  for (const chain of chains) await catalog.deploy(chain.id, (await catalog.createSnapshot(chain.id)).id);
  await waitForDeployed(catalog, chains);
  await waitForRoutes(env, chains);
}

async function receiverChain(
  { catalog, folder, run }: CaseFixtures,
  built: Built,
  what: string,
  target: "A" | "B",
  contextPath = tokenized(run, what),
): Promise<SeedChain> {
  const receiver = await createStepsChain(catalog, run, {
    what,
    parentId: folder.id,
    trigger: {
      name: "HTTP Trigger",
      type: "http-trigger",
      properties: {
        contextPath,
        httpMethodRestrict: "POST",
        accessControlType: "NONE",
        externalRoute: false,
        validateRequest: false,
      },
    },
    steps: [{
      name: "Describe Request",
      type: "script",
      properties: {
        script: `
          def message = exchange.getMessage()
          def body = message.getBody(String.class)
          def answer = [target: '${target}', query: message.getHeader('CamelHttpQuery', String.class),
                        body: body ? new groovy.json.JsonSlurper().parseText(body) : null]
          message.setHeader('Content-Type', 'application/json')
          message.setBody(groovy.json.JsonOutput.toJson(answer))
        `,
      },
    }],
    logging: {},
  }, built.chains);
  return { ...receiver, contextPath };
}

async function withReceiver(
  fixtures: CaseFixtures,
  engine: EngineKind,
  scenario: string,
  runCase: (setup: ReceiverCase) => Promise<void>,
): Promise<void> {
  const { catalog, env, run } = fixtures;
  const what = `url-${engine}-${scenario}`;
  await withBuilt(catalog, async (built) => {
    const receiver = await receiverChain(fixtures, built, `${what}-receiver`, "A");
    await deployClassic(catalog, env, [receiver]);
    const target = engine === "micro" ? tokenedDomain(run, what) : undefined;
    try {
      await runCase({
        deploy: (chains) => target ? deployToDomain(catalog, target, chains) : deployClassic(catalog, env, chains),
        outbound: target?.env ?? env,
        target,
        receiver,
        receiverPath: `/routes/${receiver.contextPath}`,
        built,
        what,
      });
    } catch (cause) {
      if (target) {
        for (const evidence of await target.env.engineEvidence()) {
          await test.info().attach(evidence.name, { body: evidence.body, contentType: "text/plain" });
        }
      }
      throw cause;
    } finally {
      if (target) await deleteDomain(catalog, target);
    }
  });
}

async function commonVariable(fixtures: CaseFixtures, setup: ReceiverCase, value: string): Promise<string> {
  const { catalog, run } = fixtures;
  const variable = tokenized(run, `${setup.what}-base`);
  await catalog.addCommonVariables({ [variable]: value });
  setup.built.services.push({ name: variable, remove: () => catalog.deleteCommonVariables([variable]) });
  return variable;
}

function callerChain(fixtures: CaseFixtures, setup: ReceiverCase, step: ChainStep): Promise<SeedChain> {
  const { catalog, run, folder } = fixtures;
  return createStepsChain(catalog, run, {
    what: `${setup.what}-caller`,
    parentId: folder.id,
    steps: [step],
    logging: {},
  }, setup.built.chains);
}

function httpCaller(fixtures: CaseFixtures, setup: ReceiverCase, uri: string): Promise<SeedChain> {
  return callerChain(fixtures, setup, {
    name: "HTTP Sender",
    type: "http-sender",
    properties: { uri, httpMethod: "POST", isExternalCall: true, propagateContext: false },
  });
}

async function serviceCall(fixtures: CaseFixtures, setup: ReceiverCase, address: string): Promise<SeedChain> {
  const { catalog, run } = fixtures;
  const name = tokenized(run, `${setup.what}-service`);
  const system = await catalog.createSystem(name, "EXTERNAL");
  setup.built.services.push({ name, remove: () => catalog.deleteSystem(system.id) });
  const environment = await catalog.createEnvironment(system.id, { name: "e2e", address });
  await catalog.activateEnvironment(system.id, environment.id);
  const specification = {
    name: "sender-receiver.openapi.yaml",
    mimeType: "application/yaml",
    buffer: Buffer.from(`openapi: 3.0.3
info:
  title: Sender receiver
  version: 1.0.0
paths:
  ${setup.receiverPath}:
    post:
      operationId: receive
      responses:
        "200":
          description: Request received
`),
  };
  const imported = await catalog.awaitSpecificationImport(
    await catalog.importSpecificationGroup(system.id, name, specification, "http"),
  );
  const operation = imported.operations.find((each) => each.name === "receive");
  expect(operation, "the specification has a receive operation").toBeDefined();
  return callerChain(fixtures, setup, {
    name: "Service Call",
    type: "service-call",
    properties: {
      systemType: "EXTERNAL",
      integrationSystemId: system.id,
      integrationSpecificationGroupId: `${system.id}-${name}`,
      integrationSpecificationId: operation!.modelId,
      integrationOperationId: operation!.id,
      integrationOperationPath: operation!.path,
      integrationOperationMethod: operation!.method,
      integrationOperationProtocolType: "http",
      retryCount: 0,
      retryDelay: 5000,
    },
  });
}

async function expectReceiver(
  request: APIRequestContext,
  env: Env,
  caller: SeedChain,
  expected: Record<string, unknown>,
): Promise<void> {
  await expect.poll(async () => {
    const response = await request.post(env.chainUrl(caller.contextPath), { data: {} });
    const status = response.status();
    const body = await response.text();
    return { status, body: status === 200 ? JSON.parse(body) : body };
  }, { timeout: GATEWAY_TIMEOUT, message: `the gateway did not route ${caller.name} to the expected receiver` })
    .toMatchObject({ status: 200, body: expected });
}

test.describe("external sender URL variables", { tag: ["@catalog", "@engine", "@infra", "@slow"] }, () => {
  test.describe.configure({ mode: "default" });
  for (const engine of ["classic", "micro"] as const) {
    test.describe(engine, () => {
      test.describe.configure({ timeout: engine === "classic" ? ENGINE_CASE_TIMEOUT : ENGINE_CASE_TIMEOUT + MICRO_READY_TIMEOUT });

      test("HTTP Sender routes a common base URL", async ({ request, catalog, env, folder, run }) => {
        const fixtures = { catalog, env, folder, run };
        await withReceiver(fixtures, engine, "common", async (setup) => {
          const variable = await commonVariable(fixtures, setup, ENGINE_ADDRESS);
          const caller = await httpCaller(fixtures, setup, `#{${variable}}${setup.receiverPath}?expand=items`);
          await setup.deploy([caller]);

          await expectReceiver(request, setup.outbound, caller, { target: "A", query: "expand=items" });
          coversBehavior("http-sender", "external-common-base-url-variable");
        });
      });

      test("HTTP Sender routes a secured base URL", async ({ request, catalog, env, folder, run }) => {
        const fixtures = { catalog, env, folder, run };
        await withReceiver(fixtures, engine, "secured", async (setup) => {
          await ensureSecretFixture(catalog);
          const variable = tokenized(run, `${setup.what}-base`);
          await catalog.addSecuredVariables(SECRET_FIXTURE_NAME, { [variable]: ENGINE_ADDRESS });
          setup.built.services.push({
            name: variable,
            remove: () => catalog.deleteSecuredVariablesFromSecret(SECRET_FIXTURE_NAME, [variable]),
          });
          const caller = await httpCaller(fixtures, setup, `#{${SECRET_FIXTURE_NAME}:${variable}}${setup.receiverPath}?visibility=secure`);
          await setup.deploy([caller]);

          await expectReceiver(request, setup.outbound, caller, { target: "A", query: "visibility=secure" });
          coversBehavior("http-sender", "external-secured-base-url-variable");
        });
      });

      test("HTTP Sender routes a host variable after a literal scheme", async ({ request, catalog, env, folder, run }) => {
        const fixtures = { catalog, env, folder, run };
        await withReceiver(fixtures, engine, "literal", async (setup) => {
          const variable = await commonVariable(fixtures, setup, ENGINE_HOST);
          const caller = await httpCaller(fixtures, setup, `http://#{${variable}}${setup.receiverPath}?control=literal`);
          await setup.deploy([caller]);

          await expectReceiver(request, setup.outbound, caller, { target: "A", query: "control=literal" });
        });
      });

      test("GraphQL Sender routes a common base URL", async ({ request, catalog, env, folder, run }) => {
        const fixtures = { catalog, env, folder, run };
        await withReceiver(fixtures, engine, "graphql", async (setup) => {
          const variable = await commonVariable(fixtures, setup, ENGINE_ADDRESS);
          const caller = await callerChain(fixtures, setup, {
            name: "GraphQL Sender",
            type: "graphql-sender",
            properties: {
              uri: `#{${variable}}${setup.receiverPath}`,
              query: "query { e2e }",
              isExternalCall: true,
            },
          });
          await setup.deploy([caller]);

          await expectReceiver(request, setup.outbound, caller, {
            target: "A",
            body: { query: "query { e2e }" },
          });
          coversBehavior("graphql-sender", "external-common-base-url-variable");
        });
      });

      test("Service Call routes an environment address variable", async ({ request, catalog, env, folder, run }) => {
        const fixtures = { catalog, env, folder, run };
        await withReceiver(fixtures, engine, "service", async (setup) => {
          const variable = await commonVariable(fixtures, setup, ENGINE_ADDRESS);
          const caller = await serviceCall(fixtures, setup, `#{${variable}}`);
          await setup.deploy([caller]);

          await expectReceiver(request, setup.outbound, caller, { target: "A", body: {} });
          coversBehavior("service-call", "http-environment-url-variable");
        });
      });
    });
  }

  test("micro HTTP Sender switches URL on redeploy", async ({ request, catalog, env, folder, run }) => {
    test.setTimeout(ENGINE_CASE_TIMEOUT + 3 * MICRO_READY_TIMEOUT);
    const fixtures = { catalog, env, folder, run };
    await withReceiver(fixtures, "micro", "refresh", async (setup) => {
      const { target } = setup;
      if (!target) throw new Error("This case needs an isolated micro domain.");
      const variable = await commonVariable(fixtures, setup, ENGINE_ADDRESS);
      const caller = await httpCaller(fixtures, setup, `#{${variable}}${setup.receiverPath}?expand=items`);
      const other = await receiverChain(fixtures, setup.built, `${setup.what}-alternate`, "B", setup.receiver.contextPath);
      await setup.deploy([caller, other]);

      await test.step("Route to the original address", async () => {
        await expectReceiver(request, setup.outbound, caller, { target: "A", query: "expand=items" });
      });
      // The catalog programs the micro domain's egress routes when it deploys the chains.
      await test.step("Keep the original address after pod replacement", async () => {
        await catalog.updateCommonVariable(variable, `http://${microServiceOf(target.domain)}:8080`);
        await target.env.restart("engine");
        await expectReceiver(request, setup.outbound, caller, { target: "A", query: "expand=items" });
      });
      await test.step("Route to the new address after redeploy", async () => {
        await setup.deploy([caller, other]);
        await expectReceiver(request, setup.outbound, caller, { target: "B", query: "expand=items" });
      });
    });
  });
});
