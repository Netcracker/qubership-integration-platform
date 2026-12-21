/**
 * Specification groups, the specifications imported into them, and the operations that produces.
 *
 * The import is the reason this file exists. Everything else in the catalog's service surface is a
 * row written and read back; here a document is parsed and something new appears, so the case that
 * matters asserts what the parse produced — three operations across two paths, each with its
 * method and its path — rather than that the call answered.
 *
 * Four shapes measured rather than assumed:
 *
 * - **These fixtures have free IDs.** The preferred group ID is `{systemId}-{name}` and a specification is
 *   `{groupId}-{version}`, where the version comes from the document's own `info.version`. That is
 *   why the fixtures differ in `info.version`: two imports of one version into one group are the
 *   same specification.
 * - **The import is asynchronous.** `POST /v1/specificationGroups/import` answers **202** with an
 *   `importId` and `done: false`; the specification and its operations appear once
 *   `GET /v1/import/{importId}` reports `done`. Reading the group before that is a race, and it is
 *   the kind that passes on a quiet stack. The wait is `Catalog.awaitSpecificationImport`, which
 *   stops on the specifications and their operations rather than on the flag: an import that
 *   answers `done: true` having produced nothing is a shape this product has shipped twice.
 * - **`POST /v1/models/deprecated` takes the bare model id as `text/plain`**, not as JSON. Sent as
 *   JSON it arrives quoted and matches no specification.
 * - **A specification cannot be deleted until it is deprecated.** `DELETE /v1/models/{id}` on a
 *   live one answers `400 Specification must be deprecated`, which is what ties the two halves of
 *   this file’s version-deletion cases together. Chain references block deletion of a group.
 *   Deleting an unused group removes its specifications regardless of deprecation. Deleting the
 *   last specification leaves the group in place.
 *
 * Shown failing: skip the API version reference check. REST deletion returns 204 while a chain still uses that version.
 */
import path from "node:path";
import { test, expect } from "../../support/fixtures.js";
import type { Catalog, SpecificationImportView } from "../../support/catalog.js";
import {
  BROKER_SERVICE_FIXTURE_DIR,
  readServiceFixture,
  readSpecificationFixture,
  renderFixture,
} from "../../fixtures/templating.js";
import { tokenized } from "../../support/run.js";

async function serviceWithSpecification(
  catalog: Catalog,
  run: string,
  what: string,
  file = "widgets.openapi.yaml",
  protocol = "http",
): Promise<{ systemId: string; groupId: string; modelId: string; imported: SpecificationImportView }> {
  const service = await catalog.createSystem(tokenized(run, `spec-${what}`), "EXTERNAL");
  const groupName = tokenized(run, `group-${what}`);
  // The service exists from here on, and `awaitSpecificationImport` throws on a done-but-empty
  // import — the failure it exists for. The caller's `finally` cannot clean up an id the helper
  // never returned, so the helper cleans up after itself and rethrows.
  try {
    const imported = await catalog.importSpecificationGroup(
      service.id,
      groupName,
      readSpecificationFixture(file),
      protocol,
    );
    await catalog.awaitSpecificationImport(imported);
    return {
      systemId: service.id,
      groupId: `${service.id}-${groupName}`,
      modelId: `${service.id}-${groupName}-1.0.0`,
      imported,
    };
  } catch (cause) {
    await catalog.deleteSystem(service.id).catch(() => {});
    throw cause;
  }
}

test.describe("specifications", { tag: ["@catalog"] }, () => {
  test("an import produces the operations the document declares", async ({ catalog, run }) => {
    const service = await catalog.createSystem(tokenized(run, "spec-import"), "EXTERNAL");
    const groupName = tokenized(run, "group-import");
    try {
      const started = await catalog.importSpecificationGroup(
        service.id,
        groupName,
        readSpecificationFixture("widgets.openapi.yaml"),
        "http",
      );
      // The group exists immediately and the specification does not: the id comes back on the 202,
      // and `done` is false.
      expect(started.specificationGroupId).toBe(`${service.id}-${groupName}`);
      expect(started.done).toBe(false);

      await catalog.awaitSpecificationImport(started);

      const groups = await catalog.listSpecificationGroups(service.id);
      expect(groups.map((each) => each.id)).toEqual([`${service.id}-${groupName}`]);
      expect(groups[0].name).toBe(groupName);

      const models = await catalog.listModels(groups[0].id);
      expect(models.map((each) => each.name)).toEqual(["1.0.0"]);
      // The version is the document's `info.version`, and the id is built from it.
      expect(models[0].id).toBe(`${service.id}-${groupName}-1.0.0`);
      expect(models[0]).toMatchObject({ version: "1.0.0", deprecated: false, systemId: service.id });

      // What the import actually produced. A count alone would pass on one operation per path, or
      // one per file, so each operation is named with its method and its path.
      const operations = await catalog.listOperations(models[0].id);
      expect(
        operations.map((each) => `${each.method} ${each.path}`).sort(),
        "three operations across two paths, as the document declares them",
      ).toEqual(["GET /widgets", "GET /widgets/{id}", "POST /widgets"]);
      expect(operations.map((each) => each.name).sort()).toEqual([
        "createWidget",
        "getWidget",
        "listWidgets",
      ]);
      for (const operation of operations) expect(operation.modelId).toBe(models[0].id);

      // And the same operations are reachable through the specification itself, which is the shape
      // the UI reads.
      const model = await catalog.getModel(models[0].id);
      expect(model.operations?.map((each) => each.name).sort()).toEqual([
        "createWidget",
        "getWidget",
        "listWidgets",
      ]);
    } finally {
      await catalog.deleteSystem(service.id).catch(() => {});
    }
  });

  const ASYNC_API_V3_SERVICE = "async-api-v3-amqp";

  // The document is the source of the broker service fixture whose receive operation
  // `specs/brokers/async-api.spec.ts` triggers on, so the case also holds that fixture to what the
  // import gives.
  test("an AsyncAPI 3.0 import gives the broker fixture's operations", async ({ catalog, run }) => {
    const tree = renderFixture(BROKER_SERVICE_FIXTURE_DIR, ASYNC_API_V3_SERVICE, run);
    const [[source, document]] = [...tree].filter(([rel]) => rel.startsWith("resources/"));
    const service = await catalog.createSystem(tokenized(run, "spec-asyncapi-v3"), "EXTERNAL");
    try {
      const { operations } = await catalog.awaitSpecificationImport(
        await catalog.importSpecificationGroup(service.id, tokenized(run, "group-asyncapi-v3"), {
          name: path.basename(source),
          mimeType: "application/yaml",
          buffer: Buffer.from(document),
        }),
      );
      const shape = (each: { method: string; name: string; path: string }) => `${each.method} ${each.name} ${each.path}`;
      expect(operations.map((each) => each.method).sort()).toEqual(["receive", "send"]);
      expect(operations.map(shape).sort()).toEqual(readServiceFixture(ASYNC_API_V3_SERVICE, tree).operations.map(shape).sort());
    } finally {
      await catalog.deleteSystem(service.id).catch(() => {});
    }
  });

  // The new version joins the group instead of a second group beside it.
  test("a second version imports into the existing group", async ({ catalog, run }) => {
    const fixture = await serviceWithSpecification(catalog, run, "versions");
    try {
      const second = await catalog.importSpecification(
        fixture.groupId,
        readSpecificationFixture("widgets-v2.openapi.yaml"),
      );
      expect(second.specificationGroupId).toBe(fixture.groupId);
      await catalog.awaitSpecificationImport(second);

      const groups = await catalog.listSpecificationGroups(fixture.systemId);
      expect(groups.map((each) => each.id), "one group, two versions").toEqual([fixture.groupId]);

      const models = await catalog.listModels(fixture.groupId);
      expect(models.map((each) => each.name).sort()).toEqual(["1.0.0", "2.0.0"]);
      // The two versions are told apart by what they produced, not only by their names: the second
      // fixture declares one operation where the first declares three.
      const byVersion = Object.fromEntries(models.map((each) => [each.version, each.id]));
      expect(await catalog.listOperations(byVersion["1.0.0"])).toHaveLength(3);
      expect((await catalog.listOperations(byVersion["2.0.0"])).map((each) => each.name)).toEqual([
        "listWidgets",
      ]);
    } finally {
      await catalog.deleteSystem(fixture.systemId).catch(() => {});
    }
  });

  test("an empty group is created, patched, and deleted", async ({ catalog, run }) => {
    const service = await catalog.createSystem(tokenized(run, "spec-group"), "EXTERNAL");
    const groupName = tokenized(run, "group-empty");
    try {
      const created = await catalog.createSpecificationGroup(service.id, groupName, {
        description: "the original",
      });
      // Derived rather than generated, which is what makes a group addressable before it is read.
      expect(created.id).toBe(`${service.id}-${groupName}`);
      expect(created).toMatchObject({ name: groupName, systemId: service.id, synchronization: false });
      expect(created.specifications ?? []).toEqual([]);

      const patched = await catalog.patchSpecificationGroup(created.id, { synchronization: true });
      expect(patched.synchronization).toBe(true);
      expect((await catalog.listSpecificationGroups(service.id))[0].synchronization).toBe(true);

      await catalog.deleteSpecificationGroup(created.id);
      expect(await catalog.listSpecificationGroups(service.id)).toEqual([]);
    } finally {
      await catalog.deleteSystem(service.id).catch(() => {});
    }
  });

  test("a specification is deprecated in place and stays readable", async ({ catalog, run }) => {
    const fixture = await serviceWithSpecification(catalog, run, "deprecate");
    try {
      expect((await catalog.getModel(fixture.modelId)).deprecated).toBe(false);

      const deprecated = await catalog.deprecateModel(fixture.modelId);
      expect(deprecated.id).toBe(fixture.modelId);
      expect(deprecated.deprecated).toBe(true);

      // Re-read rather than taken from the response: an endpoint echoing its request body passes the
      // shallower assertion having written nothing.
      const reread = await catalog.getModel(fixture.modelId);
      expect(reread.deprecated).toBe(true);
      // Deprecation hides nothing — the specification keeps its operations and its group.
      expect(await catalog.listOperations(fixture.modelId)).toHaveLength(3);
      expect((await catalog.listModels(fixture.groupId)).map((each) => each.id)).toEqual([
        fixture.modelId,
      ]);
    } finally {
      await catalog.deleteSystem(fixture.systemId).catch(() => {});
    }
  });

  test("the group survives a specification delete and takes the rest", async ({ catalog, run }) => {
    const fixture = await serviceWithSpecification(catalog, run, "delete");
    try {
      const second = await catalog.importSpecification(
        fixture.groupId,
        readSpecificationFixture("widgets-v2.openapi.yaml"),
      );
      await catalog.awaitSpecificationImport(second);
      const secondId = `${fixture.groupId}-2.0.0`;

      // Deprecation is not decoration: `SystemModelService.deleteSystemModel` refuses a
      // specification that is not deprecated, so the delete has a precondition and this is it.
      const premature = await catalog.raw("delete", `/v1/models/${fixture.modelId}`);
      expect(premature.status()).toBe(400);
      expect(await premature.text()).toContain("Specification must be deprecated");
      expect((await catalog.raw("get", `/v1/models/${fixture.modelId}`)).status()).toBe(200);

      await catalog.deprecateModel(fixture.modelId);
      expect((await catalog.raw("delete", `/v1/models/${fixture.modelId}`)).status()).toBe(204);
      expect((await catalog.raw("get", `/v1/models/${fixture.modelId}`)).status()).toBe(404);
      expect((await catalog.raw("delete", `/v1/models/${fixture.modelId}`)).status()).toBe(404);
      // The group survives its specification, and the other version is untouched.
      expect((await catalog.listSpecificationGroups(fixture.systemId)).map((each) => each.id)).toEqual([
        fixture.groupId,
      ]);
      expect((await catalog.listModels(fixture.groupId)).map((each) => each.id)).toEqual([secondId]);

      await catalog.deleteSpecificationGroup(fixture.groupId);
      expect(await catalog.listSpecificationGroups(fixture.systemId)).toEqual([]);
      expect(
        (await catalog.raw("get", `/v1/models/${secondId}`)).status(),
        "the group takes its remaining specifications with it",
      ).toBe(404);
    } finally {
      await catalog.deleteSystem(fixture.systemId).catch(() => {});
    }
  });
  for (const entryPoint of ["REST", "import instructions"] as const) {
    test(`${entryPoint} preserves an API group while a chain uses an operation`, async ({ catalog, folder, run }) => {
      const { systemId, groupId, modelId } = await serviceWithSpecification(catalog, run, "delete-used");
      let chainId: string | undefined;
      const instructions = `specificationGroups:\n  delete: [${JSON.stringify(groupId)}]\n`;

      try {
        const { chain, caller, operation } = await test.step("Link a chain to the API operation", async () => {
          const chain = await catalog.createChain(tokenized(run, "delete-used-caller"), folder.id);
          chainId = chain.id;
          const caller = await catalog.createElement(chain.id, "service-call");
          const operations = await catalog.listOperations(modelId);
          const operation = operations.find((item) => item.name === "getWidget")!;
          await catalog.patchElementProperties(chain.id, caller.id, {
            systemType: "EXTERNAL",
            integrationSystemId: systemId,
            integrationSpecificationGroupId: groupId,
            integrationSpecificationId: modelId,
            integrationOperationId: operation.id,
            integrationOperationPath: operation.path,
            integrationOperationMethod: operation.method,
          });
          expect((await catalog.getElement(chain.id, caller.id)).properties).toMatchObject({
            integrationSpecificationGroupId: groupId,
            integrationSpecificationId: modelId,
            integrationOperationId: operation.id,
          });
          return { chain, caller, operation };
        });

        await test.step("Reject deletion and preserve the group and operations", async () => {
          if (entryPoint === "REST") {
            const result = await catalog.raw("delete", `/v1/specificationGroups/${groupId}`);
            expect(result.status()).toBe(400);
            expect(await result.text()).toContain("used by one or more chains");
          } else {
            const [result] = await catalog.uploadImportInstructions(instructions);
            expect(result).toMatchObject({
              id: groupId,
              status: "ERROR_ON_DELETE",
              errorMessage: expect.stringContaining("used by one or more chains"),
            });
          }
          expect((await catalog.listSpecificationGroups(systemId)).map(({ id }) => id)).toEqual([groupId]);
          expect((await catalog.getModel(modelId)).id).toBe(modelId);
          expect((await catalog.getOperation(operation.id)).id).toBe(operation.id);
        });

        await test.step("Remove the reference and delete the group", async () => {
          await catalog.deleteElement(chain.id, caller.id);
          if (entryPoint === "REST") {
            await catalog.deleteSpecificationGroup(groupId);
          } else {
            const [result] = await catalog.uploadImportInstructions(instructions);
            expect(result).toMatchObject({ id: groupId, status: "DELETED" });
          }
          expect(await catalog.listSpecificationGroups(systemId)).toEqual([]);
          expect((await catalog.raw("get", `/v1/models/${modelId}`)).status()).toBe(404);
          expect((await catalog.raw("get", `/v1/operations/${operation.id}`)).status()).toBe(404);
        });
      } finally {
        if (chainId) await catalog.deleteChain(chainId).catch(() => {});
        await catalog.deleteSystem(systemId).catch(() => {});
      }
    });
  }

  for (const reference of ["operation", "version"] as const) {
    test(`an API ${reference} reference blocks version deletion`, async ({ catalog, folder, run }) => {
      const { systemId, groupId, modelId } = reference === "operation"
        ? await serviceWithSpecification(catalog, run, "delete-used-operation")
        : await serviceWithSpecification(catalog, run, "delete-used-version", "widgets.graphql", "graphql");
      let chainId: string | undefined;
      const config = `specifications:\n  delete: [${JSON.stringify(modelId)}]\n`;
      try {
        const { chain, caller, operation } = await test.step("Link a chain and deprecate the API version", async () => {
          const chain = await catalog.createChain(tokenized(run, "delete-operation-caller"), folder.id);
          chainId = chain.id;
          const caller = await catalog.createElement(chain.id, "service-call");
          const [operation] = await catalog.listOperations(modelId);
          const selection = reference === "operation"
            ? { integrationOperationId: operation.id }
            : {
                systemType: "EXTERNAL",
                integrationSystemId: systemId,
                integrationSpecificationGroupId: groupId,
                integrationSpecificationId: modelId,
                integrationOperationProtocolType: "graphql",
                integrationGqlQuery: "query { widgets { id } }",
              };
          await catalog.patchElementProperties(chain.id, caller.id, selection);
          if (reference === "version") {
            const { properties } = await catalog.getElement(chain.id, caller.id);
            expect(properties).toMatchObject({ integrationSpecificationId: modelId });
            expect(properties.integrationOperationId).toBeFalsy();
          }
          await catalog.deprecateModel(modelId);
          return { chain, caller, operation };
        });

        await test.step("Reject version deletion while it is referenced", async () => {
          const rejected = await catalog.raw("delete", `/v1/models/${modelId}`);
          expect(rejected.status()).toBe(400);
          expect(await catalog.uploadImportInstructions(config)).toEqual([
            expect.objectContaining({ id: modelId, status: "ERROR_ON_DELETE" }),
          ]);
          expect((await catalog.getOperation(operation.id)).modelId).toBe(modelId);
        });

        await test.step("Remove the reference and delete the API version", async () => {
          await catalog.deleteElement(chain.id, caller.id);
          expect(await catalog.uploadImportInstructions(config)).toEqual([
            expect.objectContaining({ id: modelId, status: "DELETED" }),
          ]);
          expect(await catalog.listModels(groupId)).toEqual([]);
          expect((await catalog.raw("get", `/v1/operations/${operation.id}`)).status()).toBe(404);
        });
      } finally {
        if (chainId) await catalog.deleteChain(chainId).catch(() => {});
        await catalog.deleteSystem(systemId).catch(() => {});
      }
    });
  }
});
