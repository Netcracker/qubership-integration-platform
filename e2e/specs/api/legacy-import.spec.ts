/**
 * The frozen legacy corpus, imported.
 *
 * One archive per migration floor, each a document the platform wrote at some point in its past and
 * has to keep accepting. `frozen-corpus.spec.ts` is what says these are still the bytes that were
 * frozen; this file is what says the platform still reads them.
 *
 * A fresh export lists the migrations the catalog advertises. The imported folder, elements,
 * environments, and operation names show how the importer handled the old documents.
 *
 * **Residue.** Frozen documents carry fixed ids — an id is what makes a re-import an update rather
 * than a create, so it cannot be templated. Their names and folder paths carry `{{RUN}}` instead,
 * which is what lets the teardown sweep find them; each case deletes what it created as well, so a
 * green run leaves nothing for the sweep to do.
 */
import { test as base, expect } from "../../support/fixtures.js";
import JSZip from "jszip";
import { zipOf } from "../../support/zip.js";
import { leftBehind } from "../../support/teardown.js";
import yaml from "js-yaml";
import type { Catalog } from "../../support/catalog.js";
import {
  FROZEN_ARCHIVES,
  FROZEN_ARCHIVE_DIR,
  declaredFloor,
  frozenDocumentPath,
  unsupportedChainSource,
  type FrozenArchive,
} from "../../fixtures/archives/frozen.js";
import { assembleArchive, readFixtureDocument, renderFixtureTree } from "../../fixtures/templating.js";
import path from "node:path";
import { tokenized } from "../../support/run.js";
import { expectImportedServices } from "../../support/service-import.js";

function archive(name: string): FrozenArchive {
  const found = FROZEN_ARCHIVES.find((each) => each.name === name);
  if (!found) throw new Error(`no frozen archive named ${name}`);
  return found;
}

/** The frozen document as this run renders it: its id, its rendered name, and the archive bytes. */
async function frozen(entry: FrozenArchive, run: string, rejectAgainstVersions?: number[]) {
  const tree = renderFixtureTree(path.join(FROZEN_ARCHIVE_DIR, entry.name), run);
  const document = readFixtureDocument(entry.name, tree);
  if (rejectAgainstVersions) {
    tree.set(path.basename(frozenDocumentPath(entry)), unsupportedChainSource(document.source, rejectAgainstVersions));
  }
  return {
    id: document.id,
    name: document.document.name as string,
    bytes: await assembleArchive(entry.name, tree),
  };
}

/** The single document inside an export, parsed. */
async function exportedDocument(bytes: Buffer): Promise<Record<string, unknown>> {
  const zip = await JSZip.loadAsync(bytes);
  const entries = Object.values(zip.files).filter((file) => !file.dir);
  expect(entries).toHaveLength(1);
  return yaml.load(await entries[0].async("string")) as Record<string, unknown>;
}

const test = base.extend<{ serviceVersions: number[] }, { chainVersions: number[] }>({
  chainVersions: [async ({ catalog, folder }, use) => {
    const chain = await catalog.createChain(`${folder.name}-current`, folder.id);
    const versions = declaredFloor(await exportedDocument(await catalog.exportChain(chain.id)));
    expect(versions.length).toBeGreaterThan(0);
    await use(versions);
  }, { scope: "worker" }],
  serviceVersions: async ({ catalog, run }, use) => {
    const system = await catalog.createSystem(tokenized(run, "current-service"), "EXTERNAL");
    try {
      await use(declaredFloor(await exportedDocument(await catalog.exportSystems([system.id]))));
    } finally {
      await catalog.deleteSystem(system.id);
    }
  },
});

function expectCurrentVersions(exported: unknown, entry: FrozenArchive, versions: number[]) {
  expect(versions).toEqual(expect.arrayContaining(entry.floor));
  expect(versions.length).toBeGreaterThan(entry.floor.length);
  expect(declaredFloor(exported)).toEqual(versions);
}

/**
 * Removes a chain and, when the import built one, the root folder it landed in.
 *
 * Both halves matter. A chain deleted on its own leaves the folder the import built for it, and a
 * root folder is exactly the residue the per-worker cascade cannot reach: measured while writing
 * this file, an import of `metaInfo.group: "a/b/c"` left `a` behind after the chain was gone.
 *
 * The folder is matched by its **exact** name rather than by a prefix. These cases run in parallel
 * and every one of their folders begins `e2e-<run>-frozen-`, so a prefix match had one case
 * deleting another's folder out from under it while that case was still reading it.
 */
async function removeChainAndFolder(
  catalog: Catalog,
  chainId: string,
  folderName?: string,
): Promise<void> {
  await catalog.deleteChain(chainId).catch(() => {});
  if (folderName === undefined) return;
  for (const item of await catalog.listRootItems().catch(() => [])) {
    if (item.itemType === "FOLDER" && item.name === folderName) {
      await catalog.deleteFolder(item.id).catch(() => {});
    }
  }
}

test.describe("legacy import", { tag: ["@catalog"] }, () => {
  test("a [100, 101] chain imports with the missing migrations run", async ({ catalog, run, chainVersions }) => {
    const entry = archive("chain-100-101");
    const { id, name, bytes } = await frozen(entry, run);

    try {
      // Delete before importing. The id is frozen, so an interrupted earlier run can leave it live,
      // and an import over a live id is an update that would report success either way.
      await catalog.deleteChain(id).catch(() => {});

      const response = await catalog.importChains(bytes);
      expect(response.status()).toBe(200);
      expect((await response.json()).chains).toEqual([
        expect.objectContaining({ id, name, status: "CREATED" }),
      ]);

      // V108 is the visible one: the frozen document carries `content.folder`, the current format
      // carries `metaInfo.group`, and the migration is what turns one into the other. The chain
      // landing in a root folder of that name is the only observable that says it ran.
      const chain = await catalog.getChain(id);
      const parent = await catalog.getFolder(chain.parentId as string);
      expect(parent.name).toBe(tokenized(run, "frozen-100-101"));
      expect(parent.parentId ?? null).toBeNull();

      const exported = await exportedDocument(await catalog.exportChain(id));
      expect((exported.metaInfo as { group?: string })?.group).toBe(tokenized(run, "frozen-100-101"));
      expect(exported.content).not.toHaveProperty("folder");
      expectCurrentVersions(exported, entry, chainVersions);
    } finally {
      await removeChainAndFolder(catalog, id, tokenized(run, "frozen-100-101"));
    }
  });

  test("a [100, 101, 108] chain imports with its group path intact", async ({ catalog, run, chainVersions }) => {
    const entry = archive("chain-100-101-108");
    const { id, name, bytes } = await frozen(entry, run);

    try {
      await catalog.deleteChain(id).catch(() => {});

      const response = await catalog.importChains(bytes);
      expect(response.status()).toBe(200);
      expect((await response.json()).chains).toEqual([
        expect.objectContaining({ id, name, status: "CREATED" }),
      ]);

      // This floor has already been through V108, so its folder path travels as `metaInfo.group` and
      // the importer rebuilds it segment by segment. Three segments, three folders.
      const chain = await catalog.getChain(id);
      const inner = await catalog.getFolder(chain.parentId as string);
      const middle = await catalog.getFolder(inner.parentId as string);
      const root = await catalog.getFolder(middle.parentId as string);
      expect([root.name, middle.name, inner.name]).toEqual([
        tokenized(run, "frozen-100-101-108"),
        "a",
        "b",
      ]);
      expect(root.parentId ?? null).toBeNull();

      const exported = await exportedDocument(await catalog.exportChain(id));
      expect((exported.metaInfo as { group?: string })?.group).toBe(
        `${tokenized(run, "frozen-100-101-108")}/a/b`,
      );
      expectCurrentVersions(exported, entry, chainVersions);
    } finally {
      await removeChainAndFolder(catalog, id, tokenized(run, "frozen-100-101-108"));
    }
  });

  test("a [100, 101, 102, 103] chain keeps every declared element", async ({ catalog, run, chainVersions }) => {
    const entry = archive("chain-100-101-102-103");
    const { id, name, bytes } = await frozen(entry, run);

    try {
      await catalog.deleteChain(id).catch(() => {});

      const response = await catalog.importChains(bytes);
      expect(response.status()).toBe(200);
      expect((await response.json()).chains).toEqual([
        expect.objectContaining({ id, name, status: "CREATED" }),
      ]);

      // The floor closest to the current list, and the one whose payload is worth counting: five
      // `context-storage` elements, each with an operation a later migration could have dropped.
      const elements = await catalog.listChainElements(id);
      expect(elements.map((element) => element.type)).toEqual(Array(5).fill("context-storage"));
      expect(
        elements.map((element) => element.properties?.operation).sort(),
      ).toEqual(["DELETE", "GET", "GET", "GET", "SET"]);

      const exported = await exportedDocument(await catalog.exportChain(id));
      expectCurrentVersions(exported, entry, chainVersions);
    } finally {
      // No folder: this document declares neither `content.folder` nor `metaInfo.group`, so the
      // chain lands at the root and its name alone is what the sweep would find.
      await removeChainAndFolder(catalog, id);
    }
  });

  test("a chain with unshipped versions is refused with a reason", async ({ catalog, run, chainVersions }) => {
    const entry = archive("chain-1-30-100-105");
    const { id, bytes } = await frozen(entry, run, chainVersions);

    try {
      await catalog.deleteChain(id).catch(() => {});

      const response = await catalog.importChains(bytes);

      // 207, not 400 and not 500: the import reports per row, and one failed row is what makes the
      // whole response multi-status.
      expect(response.status()).toBe(207);
      const rows = (await response.json()).chains;
      expect(rows).toEqual([
        expect.objectContaining({
          id,
          status: "ERROR",
          errorMessage: expect.stringContaining("Unable to import an entity exported from a newer version"),
        }),
      ]);
      // And it wrote nothing. A refusal that half-created the chain would still report ERROR.
      expect((await catalog.raw("get", `/v1/chains/${id}`)).status()).toBe(404);
    } finally {
      await removeChainAndFolder(catalog, id, tokenized(run, "frozen-1-30-100-105"));
    }
  });

  test("a legacy service gains a name for an unnamed operation", async ({ catalog, run }) => {
    const id = "357e2858-00db-4c93-a38a-14b6e900eaa7";
    const name = tokenized(run, "legacy-operations");
    const group = `${id}-orders`;
    const model = `${group}-1.0.0`;
    const operation = `${model}-create`;
    const root = `services/${id}`;
    // V101 wraps the flat specification in content before V102 names its operations.
    const bytes = await zipOf([
      [`${root}/${id}.service.qip.yaml`, yaml.dump({
        id, name, integrationSystemType: "EXTERNAL", protocol: "HTTP", migrations: "[100]",
      })],
      [`${root}/${group}.specification-group.qip.yaml`, yaml.dump({
        id: group, name: "orders", parentId: id, synchronization: false,
      })],
      [`${root}/${model}.specification.qip.yaml`, yaml.dump({
        id: model, name: "1.0.0", version: "1.0.0", source: "MANUAL", parentId: group,
        operations: [{ id: operation, method: "POST", path: "/orders" }],
      })],
    ]);

    try {
      if (await catalog.holds(`/v1/systems/${id}`)) await catalog.deleteSystem(id);
      const response = await catalog.importArchive("/v1/import/system", bytes, "services.zip");
      await expectImportedServices(response, [{ id, name }]);
      expect(await catalog.listOperations(model)).toEqual([
        expect.objectContaining({ id: operation, name: `${operation}-POST-/orders` }),
      ]);
    } finally {
      await catalog.deleteSystem(id).catch(leftBehind(`service ${id}`));
    }
  });

  test("a [100, 101] service imports through the service endpoint", async ({ catalog, run, serviceVersions }) => {
    const entry = archive("service-100-101");
    const { id, name, bytes } = await frozen(entry, run);

    try {
      await catalog.deleteSystem(id).catch(() => {});

      // Services do not share the chain import path, and neither prefix answers on the other's.
      const response = await catalog.importArchive("/v1/import/system", bytes, "services.zip");
      await expectImportedServices(response, [{ id, name }]);

      // The environments are the payload: a service document carries them inline rather than as
      // separate entities, so an import that dropped them would still report the service created.
      const environments = await catalog.listEnvironments(id);
      expect(environments.map((environment) => environment.address).sort()).toEqual([
        "http://petstore.swagger.io/v2",
        "https://petstore.swagger.io/v2",
      ]);

      const exported = await exportedDocument(await catalog.exportSystems([id]));
      expectCurrentVersions(exported, entry, serviceVersions);
    } finally {
      await catalog.deleteSystem(id).catch(() => {});
    }
  });
});
