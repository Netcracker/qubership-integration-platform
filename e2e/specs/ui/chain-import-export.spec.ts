/**
 * The chains list's Export and Import: a chain the browser exports imports back from the same file.
 *
 * What the API cannot see: which ids the toolbar's Export sends for the selected row, that the
 * archive reaches the browser as a download (`<a download>`), and that the Import dialog uploads the
 * file, previews it, and imports it. `specs/api/import-export.spec.ts` covers the archive the catalog
 * writes and the folder it rebuilds by name.
 *
 * The chain is deleted between the two (rule 5), so the import has to create it. The case fails
 * when the export holds another chain or none, when the import reports anything but Created, and
 * when the chain comes back outside its folder.
 *
 * The browser merges the chain and service archives. Only the leaf calls the service, so choosing
 * related chains must also expand the service lookup when both options are checked.
 *
 * Shown failing: a chain expected back with no folder fails the case.
 * Shown failing: a parent-only service lookup leaves the leaf's API file out of the download.
 */
import { readFile } from "node:fs/promises";
import { readSpecificationFixture } from "../../fixtures/templating.js";
import { chainEntry } from "../../support/chain-import.js";
import { leftBehind } from "../../support/teardown.js";
import { entryNames } from "../../support/zip.js";
import { test, expect } from "../../support/page-guard.js";
import { ChainsPage } from "../../pages/ChainsPage.js";
import { callToken, tokenized } from "../../support/run.js";

test.describe("chain export and import", () => {
  test("related services include the API used only by a nested chain", async ({ page, catalog, folder, run }) => {
    const parent = await catalog.createChain(tokenized(run, callToken("parent")), folder.id);
    const child = await catalog.createChain(tokenized(run, callToken("child")), folder.id);
    const leaf = await catalog.createChain(tokenized(run, callToken("leaf")), folder.id);
    const service = await catalog.createSystem(tokenized(run, callToken("nested-service")), "EXTERNAL");
    try {
      for (const [from, to] of [[parent, child], [child, leaf]]) {
        const trigger = await catalog.createElement(to.id, "chain-trigger-2");
        const call = await catalog.createElement(from.id, "chain-call-2");
        await catalog.patchElementProperties(from.id, call.id, { elementId: trigger.id });
      }
      const file = readSpecificationFixture("widgets.openapi.yaml");
      const group = await catalog.importSpecificationGroup(service.id, "Widgets", {
        ...file, buffer: Buffer.from(file.buffer.toString().replace("version: 1.0.0", 'version: "1,2"')),
      });
      const { operations: [operation] } = await catalog.awaitSpecificationImport(group);
      expect(operation.modelId).toContain("1,2");
      const caller = await catalog.createElement(leaf.id, "service-call");
      await catalog.patchElementProperties(leaf.id, caller.id, {
        systemType: "EXTERNAL",
        integrationSystemId: service.id,
        integrationSpecificationGroupId: group.specificationGroupId!,
        integrationSpecificationId: operation.modelId,
        integrationOperationId: operation.id,
        integrationOperationPath: operation.path,
        integrationOperationMethod: operation.method,
      });

      const chains = new ChainsPage(page);
      await chains.gotoFolder(folder.id);
      await chains.row(parent.name).getByRole("checkbox").check();
      const selected = await chains.exportSelected({ services: true });
      expect(await entryNames(await readFile(await selected.path()))).toEqual([chainEntry(parent.id)]);

      const related = await chains.exportSelected({ services: true, subchains: true });
      const entries = await entryNames(await readFile(await related.path()));
      expect(entries).toEqual(expect.arrayContaining([parent, child, leaf].map((chain) => chainEntry(chain.id))));
      expect(entries).toContain(`services/${service.id}/${operation.modelId}.api.cip.yaml`);
    } finally {
      for (const chain of [parent, child, leaf]) {
        await catalog.deleteChain(chain.id).catch(leftBehind(`chain ${chain.name}`));
      }
      await catalog.deleteSystem(service.id).catch(leftBehind(`service ${service.name}`));
    }
  });

  test("an exported chain imports back into its folder", async ({ page, catalog, folder, run }) => {
    const chain = await catalog.createChain(tokenized(run, callToken("ui-chain-export")), folder.id);
    await catalog.createElement(chain.id, "log-record");
    const chains = new ChainsPage(page);

    await chains.gotoFolder(folder.id);
    await chains.row(chain.name).getByRole("checkbox").check();
    const download = await chains.exportSelected();
    // The catalog picks the parser by the file's extension, and the download's own path carries none.
    const archive = test.info().outputPath(download.suggestedFilename());
    await download.saveAs(archive);

    await catalog.deleteChain(chain.id);
    const dialog = await chains.importArchive(archive);

    // Chain ids survive the round trip, so the result row is found by the deleted chain's id.
    await expect(dialog.getByRole("row").filter({ hasText: chain.id })).toContainText("Created");
    const restored = await catalog.getChain(chain.id);
    expect(restored.name).toBe(chain.name);
    // The folder still existed, so the import matched it by name.
    expect(restored.parentId).toBe(folder.id);
  });
});
