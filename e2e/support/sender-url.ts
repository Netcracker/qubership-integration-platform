import type { APIRequestContext } from "@playwright/test";
import { test, expect, type WorkerFolder } from "./fixtures.js";
import { withBuilt, type Built } from "./cleanup.js";
import {
  ENGINE_CASE_TIMEOUT,
  MICRO_READY_TIMEOUT,
  waitForDeployed,
  waitForRoutes,
  type SeedChain,
} from "./corpus.js";
import {
  createStepsChain,
  deleteDomain,
  deployToDomain,
  tokenedDomain,
  type ChainStep,
  type TokenedDomain,
} from "./deployable.js";
import { CLASSIC_ENGINE_SERVICE, microServiceOf } from "./kube.js";
import { ensureSecretFixture } from "./secret-fixture.js";
import { SECRET_FIXTURE_NAME, tokenized } from "./run.js";
import { coversBehavior } from "../registry/covers.js";
import type { Catalog } from "./catalog.js";
import { deploymentOf } from "../env/k8s.js";
import type { EngineKind, Env } from "../env/index.js";

const ENGINE_HOST = `${CLASSIC_ENGINE_SERVICE}:8080`;
const ENGINE_ADDRESS = `http://${ENGINE_HOST}`;
const GATEWAY_TIMEOUT = 60_000;

interface CaseFixtures {
  catalog: Catalog;
  env: Env;
  microDomainState: string;
  folder: WorkerFolder;
  run: string;
}

interface SenderFixtures extends CaseFixtures {
  request: APIRequestContext;
  engineKind: EngineKind;
}

// Playwright reads the destructured parameter names to select fixtures for each test.
export function senderCase(scenario: (fixtures: SenderFixtures) => Promise<void>) {
  return async ({ request, engineKind, catalog, env, microDomainState, folder, run }: SenderFixtures) => {
    await scenario({ request, engineKind, catalog, env, microDomainState, folder, run });
  };
}

interface ReceiverCase {
  deploy: (chains: SeedChain[]) => Promise<void>;
  commonVariable: (value: string) => Promise<string>;
  callerChain: (step: ChainStep, role?: string) => Promise<SeedChain>;
  httpCaller: (uri: string) => Promise<SeedChain>;
  serviceCall: (address: string) => Promise<SeedChain>;
  outbound: Env;
  target: TokenedDomain | undefined;
  receiver: SeedChain;
  receiverPath: string;
  built: Built;
  what: string;
}

async function deployClassic(catalog: Catalog, chains: SeedChain[], env?: Env): Promise<void> {
  for (const chain of chains) await catalog.deploy(chain.id, (await catalog.createSnapshot(chain.id)).id);
  await waitForDeployed(catalog, chains);
  if (env) await waitForRoutes(env, chains);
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
  const { catalog, env, folder, run } = fixtures;
  const what = `url-${engine}-${scenario}`;
  await withBuilt(catalog, async (built) => {
    const receiver = await receiverChain(fixtures, built, `${what}-receiver`, "A");
    await deployClassic(catalog, [receiver], engine === "classic" ? env : undefined);
    const target = engine === "micro" ? tokenedDomain(run, what, fixtures.microDomainState) : undefined;
    const receiverPath = `/routes/${receiver.contextPath}`;
    const callerChain = (step: ChainStep, role = "caller"): Promise<SeedChain> => createStepsChain(catalog, run, {
      what: `${what}-${role}`,
      parentId: folder.id,
      steps: [step],
      logging: {},
    }, built.chains);
    const setup: ReceiverCase = {
      deploy: (chains) => target ? deployToDomain(catalog, target, chains) : deployClassic(catalog, chains, env),
      commonVariable: async (value) => {
        const variable = tokenized(run, `${what}-base`);
        await catalog.addCommonVariables({ [variable]: value });
        built.services.push({ name: variable, remove: () => catalog.deleteCommonVariables([variable]) });
        return variable;
      },
      callerChain,
      httpCaller: (uri) => callerChain({
        name: "HTTP Sender",
        type: "http-sender",
        properties: { uri, httpMethod: "POST", isExternalCall: true, propagateContext: false },
      }),
      serviceCall: async (address) => {
        const name = tokenized(run, `${what}-service`);
        const system = await catalog.createSystem(name, "EXTERNAL");
        built.services.push({ name, remove: () => catalog.deleteSystem(system.id) });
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
  ${receiverPath}:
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
        return callerChain({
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
      },
      outbound: target?.env ?? env,
      target,
      receiver,
      receiverPath,
      built,
      what,
    };
    try {
      await runCase(setup);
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

export async function routesCommonBaseUrl(fixtures: SenderFixtures): Promise<void> {
  await withReceiver(fixtures, fixtures.engineKind, "common", async (setup) => {
    const variable = await setup.commonVariable(ENGINE_ADDRESS);
    const caller = await setup.httpCaller(`#{${variable}}${setup.receiverPath}?expand=items`);
    await setup.deploy([caller]);

    await expectReceiver(fixtures.request, setup.outbound, caller, { target: "A", query: "expand=items" });
    coversBehavior("http-sender", "external-common-base-url-variable");
  });
}

export async function routesSecuredBaseUrl(fixtures: SenderFixtures): Promise<void> {
  const { catalog, request } = fixtures;
  await withReceiver(fixtures, fixtures.engineKind, "secured", async (setup) => {
    await ensureSecretFixture(catalog);
    // The same key in the common store points to a different service.
    const variable = await setup.commonVariable(`http://${deploymentOf("runtime-catalog")}:8080`);
    await catalog.addSecuredVariables(SECRET_FIXTURE_NAME, { [variable]: ENGINE_ADDRESS });
    setup.built.services.push({
      name: variable,
      remove: () => catalog.deleteSecuredVariablesFromSecret(SECRET_FIXTURE_NAME, [variable]),
    });
    const caller = await setup.httpCaller(`#{${SECRET_FIXTURE_NAME}:${variable}}${setup.receiverPath}?visibility=secure`);
    await setup.deploy([caller]);

    await expectReceiver(request, setup.outbound, caller, { target: "A", query: "visibility=secure" });
    coversBehavior("http-sender", "external-secured-base-url-variable");
  });
}

export async function routesVariableHost(fixtures: SenderFixtures): Promise<void> {
  await withReceiver(fixtures, fixtures.engineKind, "literal", async (setup) => {
    const variable = await setup.commonVariable(ENGINE_HOST);
    const caller = await setup.httpCaller(`http://#{${variable}}${setup.receiverPath}?control=literal`);
    await setup.deploy([caller]);

    await expectReceiver(fixtures.request, setup.outbound, caller, { target: "A", query: "control=literal" });
  });
}

export async function routesGraphqlBaseUrl(fixtures: SenderFixtures): Promise<void> {
  await withReceiver(fixtures, fixtures.engineKind, "graphql", async (setup) => {
    const variable = await setup.commonVariable(ENGINE_ADDRESS);
    const uri = `#{${variable}}${setup.receiverPath}`;
    const namedQuery = "query GetTicket { ticket } query GetOwner { owner }";
    const singleQuery = "query { ticket }";
    const namedCaller = await setup.callerChain({
      name: "GraphQL Sender",
      type: "graphql-sender",
      properties: {
        uri: `${uri}?tenant=blue`,
        query: namedQuery,
        operationName: "GetTicket",
        isExternalCall: true,
      },
    });
    const singleCaller = await setup.callerChain({
      name: "GraphQL Sender",
      type: "graphql-sender",
      properties: {
        uri: `${uri}?include=owner`,
        query: singleQuery,
        isExternalCall: true,
      },
    }, "single-caller");
    await setup.deploy([namedCaller, singleCaller]);

    await expectReceiver(fixtures.request, setup.outbound, namedCaller, {
      target: "A",
      query: "tenant=blue",
      body: { query: namedQuery, operationName: "GetTicket" },
    });
    await expectReceiver(fixtures.request, setup.outbound, singleCaller, {
      target: "A",
      query: "include=owner",
      body: { query: singleQuery, operationName: null },
    });
    coversBehavior("graphql-sender", "external-common-base-url-variable");
  });
}

export async function routesServiceEnvironment(fixtures: SenderFixtures): Promise<void> {
  await withReceiver(fixtures, fixtures.engineKind, "service", async (setup) => {
    const variable = await setup.commonVariable(ENGINE_ADDRESS);
    const caller = await setup.serviceCall(`#{${variable}}`);
    await setup.deploy([caller]);

    await expectReceiver(fixtures.request, setup.outbound, caller, { target: "A", body: {} });
    coversBehavior("service-call", "http-environment-url-variable");
  });
}

export async function switchesOnRedeploy(fixtures: SenderFixtures): Promise<void> {
  await checkRedeploy(fixtures, "refresh", (setup, reference) =>
    setup.httpCaller(`${reference}${setup.receiverPath}?expand=items`), { query: "expand=items" });
}

export async function serviceCallSwitchesOnRedeploy(fixtures: SenderFixtures): Promise<void> {
  await checkRedeploy(fixtures, "service", (setup, reference) => setup.serviceCall(reference), { body: {} });
  coversBehavior("service-call", "http-environment-url-variable");
}

async function checkRedeploy(
  fixtures: SenderFixtures,
  scenario: string,
  createCaller: (setup: ReceiverCase, reference: string) => Promise<SeedChain>,
  expected: Record<string, unknown>,
): Promise<void> {
  test.setTimeout(ENGINE_CASE_TIMEOUT + 3 * MICRO_READY_TIMEOUT);
  await withReceiver(fixtures, "micro", scenario, async (setup) => {
    const { target } = setup;
    if (!target) throw new Error("This case needs an isolated micro domain.");
    const variable = await setup.commonVariable(ENGINE_ADDRESS);
    const caller = await createCaller(setup, `#{${variable}}`);
    const other = await receiverChain(fixtures, setup.built, `${setup.what}-alternate`, "B", setup.receiver.contextPath);
    await setup.deploy([caller, other]);

    await test.step("Route to the original address", async () => {
      await expectReceiver(fixtures.request, setup.outbound, caller, { ...expected, target: "A" });
    });
    // The catalog programs the micro domain's egress routes when it deploys the chains.
    await test.step("Keep the original address after pod replacement", async () => {
      await fixtures.catalog.updateCommonVariable(variable, `http://${microServiceOf(target.domain)}:8080`);
      await target.env.restart("engine");
      await expectReceiver(fixtures.request, setup.outbound, caller, { ...expected, target: "A" });
    });
    await test.step("Route to the new address after redeploy", async () => {
      await setup.deploy([caller, other]);
      await expectReceiver(fixtures.request, setup.outbound, caller, { ...expected, target: "B" });
    });
  });
}
