import yaml from "js-yaml";
import { test, expect } from "../../support/fixtures.js";
import type { ChainRuntimeConfiguration } from "../../support/catalog.js";
import { tokenized } from "../../support/run.js";
import { ABSENT_ID } from "../../support/absent.js";
import { tokenizedChain } from "../../support/deployable.js";
import { chainEntry, importChains } from "../../support/chain-import.js";
import { entryText, zipOf } from "../../support/zip.js";

const DEFAULT_LOGGING = {
  sessionsLoggingLevel: "OFF",
  logLoggingLevel: "ERROR",
  logPayload: ["HEADERS", "PROPERTIES"],
  dptEventsEnabled: false,
  maskingEnabled: true,
  sessionLogDetails: "OFF",
};

test.describe("chain runtime configuration", { tag: ["@catalog"] }, () => {
  test("replaces a custom configuration and restores the defaults", async ({ catalog, folder, run }) => {
    const chain = await catalog.createChain(tokenized(run, "runtime-config"), folder.id);
    const read = () => catalog.getRuntimeConfiguration(chain.id);
    const initial = await read();
    expect(initial.custom).toBeUndefined();
    expect({ ...initial.fallbackDefault, logPayload: initial.fallbackDefault.logPayload?.sort() }).toEqual({
      ...DEFAULT_LOGGING,
      maskedFields: [],
    });

    const custom: ChainRuntimeConfiguration = {
      sessionsLoggingLevel: "DEBUG",
      maskingEnabled: false,
      maskedFields: [{ name: "password" }],
    };
    await catalog.saveRuntimeConfiguration(chain.id, custom);
    await expect.poll(async () => (await read()).custom).toEqual(custom);

    const replacement = { maskedFields: [] };
    await catalog.saveRuntimeConfiguration(chain.id, replacement);
    await expect.poll(async () => (await read()).custom).toEqual(replacement);

    await catalog.saveRuntimeConfiguration(chain.id, {});
    await expect.poll(async () => (await read()).custom).toBeUndefined();
  });

  test("legacy logging updates preserve the chain's masked fields", async ({ catalog, folder, run }) => {
    const chain = await catalog.createChain(tokenized(run, "logging-custom"), folder.id);
    const initial = await catalog.getLoggingProperties(chain.id);
    expect({ ...initial.fallbackDefault, logPayload: initial.fallbackDefault.logPayload.sort() }).toEqual({
      ...DEFAULT_LOGGING,
      logPayloadEnabled: false,
    });
    expect(initial.custom).toBeUndefined();

    const maskedFields = [{ name: "secret" }];
    await catalog.saveRuntimeConfiguration(chain.id, { maskedFields });
    const read = async () => (await catalog.getRuntimeConfiguration(chain.id)).custom;
    await expect.poll(read).toEqual({ maskedFields });

    const logging = { ...DEFAULT_LOGGING, sessionsLoggingLevel: "DEBUG", logPayload: ["HEADERS"] };
    await catalog.saveLoggingProperties(chain.id, logging);
    await expect.poll(read).toEqual({ ...logging, maskedFields });
    expect((await catalog.getLoggingProperties(chain.id)).custom).toEqual({ ...logging, logPayloadEnabled: false });

    const removed = await catalog.raw("delete", `/v1/chains/${chain.id}/properties/logging`);
    expect(removed.status()).toBe(204);
    await expect.poll(read).toEqual({ maskedFields });
    expect((await catalog.getLoggingProperties(chain.id)).custom).toBeUndefined();
  });

  test("legacy masked fields survive a current export and import", async ({
    catalog, folder, run,
  }) => {
    const chain = await tokenizedChain(catalog, run, { prefix: "mask", what: "archive", parentId: folder.id });
    const entry = chainEntry(chain.id);
    const document = yaml.load(await entryText(await catalog.exportChain(chain.id), entry)) as {
      content: { maskedFields?: { id: string; name: string }[] };
    };
    document.content.maskedFields = [{ id: "2dff0c99-5fdd-451d-9bb6-3fc1326cd448", name: "password" }];
    const legacy = await zipOf([[entry, yaml.dump(document)]]);
    await catalog.deleteChain(chain.id);
    const imported = await importChains(catalog, legacy);
    expect(imported.body.chains).toEqual([expect.objectContaining({ id: chain.id, status: "CREATED" })]);

    const read = async () => (await catalog.getRuntimeConfiguration(chain.id)).custom;
    const expected = { maskedFields: [{ name: "password" }] };
    await expect.poll(read).toEqual(expected);
    const current = await catalog.exportChain(chain.id);
    expect(yaml.load(await entryText(current, entry))).not.toHaveProperty("content.maskedFields");
    const updated = await importChains(catalog, current);
    expect(updated.body.chains).toEqual([expect.objectContaining({ id: chain.id, status: "UPDATED" })]);
    await catalog.saveLoggingProperties(chain.id, DEFAULT_LOGGING);
    await expect.poll(read).toMatchObject({ sessionsLoggingLevel: "OFF", ...expected });
  });

  test("legacy masking identifies a field by its current name", async ({ catalog, folder, run }) => {
    const chain = await catalog.createChain(tokenized(run, "mask-crud"), folder.id);
    const read = () => catalog.listMaskedFields(chain.id);
    expect(await read()).toEqual([]);

    const name = "access token";
    const field = await catalog.createMaskedField(chain.id, name);
    expect(field).toMatchObject({ id: name, name });
    await expect.poll(read).toMatchObject([{ id: name, name }]);

    const duplicate = await catalog.raw("post", `/v1/chains/${chain.id}/masking`, { name });
    expect(duplicate.status()).toBe(409);
    expect(await duplicate.json()).toMatchObject({ errorMessage: `Masked field already exists: ${name}` });

    const renamed = "secret";
    const updated = await catalog.updateMaskedField(chain.id, field.id, renamed);
    expect(updated).toMatchObject({ id: renamed, name: renamed });
    await expect.poll(read).toMatchObject([{ id: renamed, name: renamed }]);

    const path = `/v1/chains/${chain.id}/masking/field/${updated.id}`;
    expect((await catalog.raw("delete", path)).status()).toBe(204);
    await expect.poll(read).toEqual([]);
    expect((await catalog.raw("delete", path)).status()).toBe(204);
  });

  test("legacy batch delete preserves unlisted fields", async ({ catalog, folder, run }) => {
    const chain = await catalog.createChain(tokenized(run, "mask-batch"), folder.id);
    const maskedFields = ["first", "second", "third"].map((name) => ({ name }));
    await catalog.saveRuntimeConfiguration(chain.id, { maskedFields });
    const read = async () => (await catalog.getRuntimeConfiguration(chain.id)).custom;
    await expect.poll(read).toEqual({ maskedFields });

    const removed = await catalog.raw("post", `/v1/chains/${chain.id}/masking/field`, ["first", "second", ABSENT_ID]);
    expect(removed.status()).toBe(204);
    await expect.poll(read).toEqual({ maskedFields: [{ name: "third" }] });
  });

  test("renaming a missing field reports its name", async ({ catalog, folder, run }) => {
    const chain = await catalog.createChain(tokenized(run, "mask-404"), folder.id);
    const path = `/v1/chains/${chain.id}/masking/field`;
    for (const [suffix, name] of [[`/${ABSENT_ID}`, ABSENT_ID], ["", ""]]) {
      const response = await catalog.raw("put", path + suffix, { name: "replacement" });
      expect(response.status()).toBe(404);
      expect(await response.json()).toMatchObject({ errorMessage: `Can't find masked field: ${name}` });
    }
  });

  test("reading or writing settings for an unknown chain returns 404", async ({ catalog }) => {
    for (const [method, path, body] of [
      ["get", `/v1/chains/${ABSENT_ID}/masking`],
      ["post", `/v1/chains/${ABSENT_ID}/masking`, { name: "secret" }],
      ["get", `/v1/chains/${ABSENT_ID}/properties/logging`],
      ["post", `/v1/chains/${ABSENT_ID}/properties/logging`, { sessionsLoggingLevel: "DEBUG" }],
      ["get", `/v3/chains/${ABSENT_ID}/runtime-configuration`],
      ["put", `/v3/chains/${ABSENT_ID}/runtime-configuration`, { maskingEnabled: false }],
    ] as const) {
      const response = await catalog.raw(method, path, body);
      expect(response.status(), `${method} ${path}`).toBe(404);
      expect(await response.json()).toMatchObject({ errorMessage: `Can't find chain with id: ${ABSENT_ID}` });
    }
  });
});
