import yaml from "js-yaml";
import type { Catalog, ChainRuntimeConfiguration } from "../../support/catalog.js";
import { test, expect } from "../../support/fixtures.js";
import { tokenized } from "../../support/run.js";

const PREFIX = "config/{{ .Values.NAMESPACE }}/cip-engine-configurations/runtime-configurations/chains/";

interface ConsulKV {
  apiVersion: string;
  kind: string;
  metadata: { name: string };
  spec: { kv: { key: string; value: string }[] };
}

async function download(catalog: Catalog, name: string): Promise<ConsulKV> {
  const response = await catalog.exportRuntimeConfiguration(name);
  expect(response.status()).toBe(200);
  expect(response.headers()["content-disposition"]).toBe(`attachment; filename=${name}.yaml`);
  const resource = yaml.load(await response.text()) as ConsulKV;
  expect(resource).toMatchObject({ apiVersion: "netcracker.com/v1", kind: "ConsulKV", metadata: { name } });
  return resource;
}

function entriesFor(resource: ConsulKV, id: string) {
  return resource.spec.kv
    .filter(({ key }) => key.endsWith(`/${id}`))
    .map(({ key, value }) => ({ key, value: JSON.parse(value) }));
}

test.describe("chain runtime configuration export", { tag: ["@catalog"] }, () => {
  test("exports current overrides and omits restored defaults", async ({ catalog, folder, run }) => {
    const first = await catalog.createChain(tokenized(run, "export-orders"), folder.id);
    const second = await catalog.createChain(tokenized(run, "export-payments"), folder.id);
    const orders = { sessionsLoggingLevel: "DEBUG", maskingEnabled: false };
    const payments = { maskingEnabled: true, maskedFields: [{ name: "password" }] };

    async function save(id: string, settings: ChainRuntimeConfiguration) {
      await catalog.saveRuntimeConfiguration(id, settings);
      await expect.poll(async () => (await catalog.getRuntimeConfiguration(id)).custom).toEqual(settings);
    }

    await test.step("Export both chains with their own settings", async () => {
      await save(first.id, orders);
      await save(second.id, payments);
      const resource = await download(catalog, "chain-logging");
      expect(entriesFor(resource, first.id)).toEqual([{ key: PREFIX + first.id, value: orders }]);
      expect(entriesFor(resource, second.id)).toEqual([{ key: PREFIX + second.id, value: payments }]);
    });

    await test.step("Replace one override and restore defaults on the other chain", async () => {
      const replacement = { sessionsLoggingLevel: "INFO" };
      await save(first.id, replacement);
      await catalog.saveRuntimeConfiguration(second.id, {});
      await expect.poll(async () => (await catalog.getRuntimeConfiguration(second.id)).custom).toBeUndefined();
      const resource = await download(catalog, "chain-logging");
      expect(entriesFor(resource, first.id)).toEqual([{ key: PREFIX + first.id, value: replacement }]);
      expect(entriesFor(resource, second.id)).toEqual([]);
    });
  });

  for (const [label, name] of [
    ["missing", undefined],
    ["empty", ""],
    ["uppercase and underscore", "Invalid_Name"],
    ["leading hyphen", "-logging"],
    ["empty label", "logging..settings"],
    ["253 characters", "a".repeat(253)],
  ] as const) {
    test(`rejects a resource name: ${label}`, async ({ catalog }) => {
      const response = await catalog.exportRuntimeConfiguration(name);
      expect(response.status()).toBe(400);
    });
  }

  test("accepts a dotted resource name", async ({ catalog }) => {
    await download(catalog, "logging.prod-1");
  });

  test("accepts a 252-character resource name", async ({ catalog }) => {
    await download(catalog, "a".repeat(252));
  });
});
