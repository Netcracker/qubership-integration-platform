/**
 * Exercises full URL variables and a variable environment address in a micro domain of its own.
 *
 * Shown failing: the base catalog returned 500 from `POST /v2/catalog/chains/deployments/bulk` while building the snapshots, and its log recorded `Invalid URI format.`
 */
import { test, expect } from "../../support/fixtures.js";
import { withBuilt, type Built } from "../../support/cleanup.js";
import { ENGINE_CASE_TIMEOUT, MICRO_READY_TIMEOUT, SEED_LOGGING, type DeployedChain, type SeedChain } from "../../support/corpus.js";
import { createStepsChain, deleteDomain, deployToDomain, tokenedDomain, type TokenedDomain } from "../../support/deployable.js";
import { ensureSecretFixture } from "../../support/secret-fixture.js";
import { SECRET_FIXTURE_NAME, tokenized } from "../../support/run.js";
import { callChain, elementNames, HTTP_TRIGGER_STEPS } from "../../support/sessions.js";
import type { MockDefinition } from "../../support/testing-service.js";
import { coversBehavior } from "../../registry/covers.js";
import type { Catalog } from "../../support/catalog.js";

const MOCK_BODY = JSON.stringify({ "mocked-url": true });

async function createServiceCallChain(
  catalog: Catalog,
  run: string,
  parentId: string,
  baseVariable: string,
  built: Built,
): Promise<SeedChain> {
  const system = await catalog.createSystem(tokenized(run, "sender-url-micro-service"), "EXTERNAL");
  built.services.push({ name: `the external service ${system.name}`, remove: () => catalog.deleteSystem(system.id) });
  const environment = await catalog.createEnvironment(system.id, { name: "e2e", address: `#{${baseVariable}}` });
  await catalog.activateEnvironment(system.id, environment.id);

  const group = tokenized(run, "sender-url-micro-specification");
  const specification = {
    name: "sender-url.openapi.yaml",
    mimeType: "application/yaml",
    buffer: Buffer.from([
      "openapi: 3.0.3",
      "info:",
      "  title: E2E Sender URL",
      "  version: 1.0.0",
      "paths:",
      "  /orders:",
      "    post:",
      "      operationId: echo",
      "      responses:",
      '        "200":',
      '          description: "echoed"',
    ].join("\n")),
  };
  const imported = await catalog.awaitSpecificationImport(
    await catalog.importSpecificationGroup(system.id, group, specification, "http"),
  );
  const operation = imported.operations.find((each) => each.name === "echo");
  expect(operation, "the OpenAPI specification has no echo operation").toBeDefined();

  return await createStepsChain(catalog, run, {
    what: "sender-url-micro-service-call",
    parentId,
    logging: SEED_LOGGING,
    steps: [{
      name: "Service Call",
      type: "service-call",
      properties: {
        systemType: "EXTERNAL",
        integrationSystemId: system.id,
        integrationSpecificationGroupId: `${system.id}-${group}`,
        integrationSpecificationId: operation!.modelId,
        integrationOperationId: operation!.id,
        integrationOperationPath: operation!.path,
        integrationOperationMethod: operation!.method,
        integrationOperationProtocolType: "http",
        retryCount: 0,
        retryDelay: 5000,
      },
    }],
  }, built.chains);
}

test.describe("external sender URL variables on the micro engine", { tag: ["@catalog", "@engine", "@infra", "@slow"] }, () => {
  test("resolves common and secured URL references", async ({ request, catalog, folder, run, sessions, testingService, microDomainState }) => {
    test.setTimeout(ENGINE_CASE_TIMEOUT + MICRO_READY_TIMEOUT);

    await withBuilt(catalog, async (built) => {
      const hostVariable = tokenized(run, "sender-url-micro-host");
      const baseVariable = tokenized(run, "sender-url-micro-base");
      const serviceBaseVariable = tokenized(run, "sender-url-micro-service-base");
      const securedVariable = tokenized(run, "sender-url-micro-secured");
      const fullUrl = "https://e2e-uri-variant-micro.invalid:9443";
      const securedUrl = "http://e2e-secured-url-micro.invalid:8080";

      await catalog.addCommonVariables({
        [hostVariable]: "localhost",
        [baseVariable]: fullUrl,
        [serviceBaseVariable]: "https://e2e-service-url-micro.invalid:9443",
      });
      built.services.push({
        name: `the common sender URL variables for ${run}`,
        remove: () => catalog.deleteCommonVariables([hostVariable, baseVariable, serviceBaseVariable]),
      });
      await ensureSecretFixture(catalog);
      await catalog.addSecuredVariables(SECRET_FIXTURE_NAME, { [securedVariable]: securedUrl });
      built.services.push({
        name: `the secured sender URL variable for ${run}`,
        remove: () => catalog.deleteSecuredVariablesFromSecret(SECRET_FIXTURE_NAME, [securedVariable]),
      });

      const httpChain = await createStepsChain(catalog, run, {
        what: "sender-url-http-micro",
        parentId: folder.id,
        logging: SEED_LOGGING,
        steps: [
          {
            name: "Literal Scheme Control",
            type: "http-sender",
            properties: {
              uri: `http://#{${hostVariable}}/test?control=literal`,
              httpMethod: "GET",
              isExternalCall: true,
              propagateContext: false,
            },
          },
          {
            name: "Common URL",
            type: "http-sender",
            properties: {
              uri: `#{${baseVariable}}/v2/orders?expand=items`,
              httpMethod: "GET",
              isExternalCall: true,
              propagateContext: false,
            },
          },
          {
            name: "Secured URL",
            type: "http-sender",
            properties: {
              uri: `#{${SECRET_FIXTURE_NAME}:${securedVariable}}/private?visibility=secure`,
              httpMethod: "GET",
              isExternalCall: true,
              propagateContext: false,
            },
          },
        ],
      }, built.chains);

      const graphqlChain = await createStepsChain(catalog, run, {
        what: "sender-url-graphql-micro",
        parentId: folder.id,
        logging: SEED_LOGGING,
        steps: [{
          name: "GraphQL Sender",
          type: "graphql-sender",
          properties: {
            uri: `#{${baseVariable}}/graphql?source=sender`,
            query: "query { e2e }",
            isExternalCall: true,
          },
        }],
      }, built.chains);
      // This chain verifies resource generation without sending a request to its synthetic service host.
      const serviceCall = await createServiceCallChain(catalog, run, folder.id, serviceBaseVariable, built);
      const chains: DeployedChain[] = [httpChain, graphqlChain, serviceCall];
      const target: TokenedDomain = tokenedDomain(run, "sender-url", microDomainState);

      try {
        await deployToDomain(catalog, target, chains);
        const compiledXml = await Promise.all(chains.map(async (chain) => {
          const snapshot = (await catalog.listSnapshots(chain.id))[0];
          expect(snapshot, `${chain.name} has no snapshot after deployment`).toBeDefined();
          return (await catalog.getSnapshot(chain.id, snapshot!.id)).xmlDefinition ?? "";
        }));
        expect(compiledXml[0]).toContain("/v2/orders?expand=items");
        expect(compiledXml[1]).toContain("/graphql?source=sender");
        coversBehavior("http-sender", "external-url-variable");
        coversBehavior("graphql-sender", "external-url-variable");
        coversBehavior("service-call", "environment-url-variable");

        const mocks: MockDefinition[] = [
          {
            name: tokenized(run, "sender-url-micro-literal-control"),
            reference: { chainId: httpChain.id, elementId: httpChain.elements["Literal Scheme Control"] },
            response: { status: 200, body: MOCK_BODY },
            matchers: [{ type: "equal", entityType: "query_parameter", entityName: "control", value: "literal" }],
          },
          {
            name: tokenized(run, "sender-url-micro-common"),
            reference: { chainId: httpChain.id, elementId: httpChain.elements["Common URL"] },
            response: { status: 200, body: MOCK_BODY },
            matchers: [{ type: "equal", entityType: "query_parameter", entityName: "expand", value: "items" }],
          },
          {
            name: tokenized(run, "sender-url-micro-secured"),
            reference: { chainId: httpChain.id, elementId: httpChain.elements["Secured URL"] },
            response: { status: 200, body: MOCK_BODY },
            matchers: [{ type: "equal", entityType: "query_parameter", entityName: "visibility", value: "secure" }],
          },
        ];

        await testingService.withMock(mocks[0], async () =>
          await testingService.withMock(mocks[1], async () =>
            await testingService.withMock(mocks[2], async () => {
              const call = await callChain(request, target.env.chainUrl(httpChain.contextPath), { data: {} });
              const body = await call.response.text();
              expect(call.response.status(), body).toBe(200);
              expect(body).toBe(MOCK_BODY);
              expect(elementNames(await sessions.byExternalId(call.token, { elements: 5 }))).toEqual([
                ...HTTP_TRIGGER_STEPS,
                "Literal Scheme Control",
                "Common URL",
                "Secured URL",
              ]);
            }),
          ),
        );
      } catch (cause) {
        for (const evidence of await target.env.engineEvidence()) {
          await test.info().attach(evidence.name, { body: evidence.body, contentType: "text/plain" });
        }
        throw cause;
      } finally {
        await deleteDomain(catalog, target);
      }
    });
  });
});
