/**
 * The chains list's own flows: create through the dialogs, move through cut and paste, delete.
 *
 * Creating through the dialog is this spec's subject, so it bypasses the API. The rest is what
 * the API cannot see: which field has focus when a dialog opens, that Cut and Paste send the move,
 * and the tree the list redraws from its own state after a move or a delete, with no reload in
 * between.
 *
 * The creation dialog has no unsaved-changes confirmation (`ChainCreate.tsx` cancels through
 * `closeContainingModal` with no dirty check), so there is no scenario for one.
 */
import { test, expect } from "../../support/page-guard.js";
import { waitForDialogReady } from "../../support/dialog-ready.js";
import { ChainsPage } from "../../pages/ChainsPage.js";
import type { Named } from "../../support/catalog-types.js";
import { expectChainOpened } from "../../support/chain-opened.js";
import { tokenized } from "../../support/run.js";

test.describe("chain create, move, and delete", () => {
  test("the dialog focuses the name and opens the chain it creates", async ({ page, folder, run }) => {
    const chains = new ChainsPage(page);
    const name = tokenized(run, "ui-chain-create");

    await chains.gotoFolder(folder.id);
    await chains.create("New Chain");
    const dialog = page.getByRole("dialog", { name: "New Chain" });
    // Focus on the name field is a fix the project shipped in 8eb6753ec. Typing without a click is
    // what a user does next.
    await expect(dialog.getByRole("textbox", { name: "Name" })).toBeFocused();
    await page.keyboard.type(name);
    const created = page.waitForResponse((response) => response.request().method() === "POST" && response.url().endsWith("/catalog/chains"));
    await dialog.getByRole("button", { name: "Submit" }).click();
    const chain = (await (await created).json()) as Named;

    // `Open chain` is checked by default, so the dialog lands on the chain, inside the open folder.
    await expectChainOpened(page, chain, folder);
  });

  test("a chain cut and pasted on a folder moves under it", async ({ page, catalog, folder, run }) => {
    const chain = await catalog.createChain(tokenized(run, "ui-chain-move"), folder.id);
    const madeByApi = await catalog.createFolder(tokenized(run, "ui-move-target"), folder.id);
    const madeByDialog = tokenized(run, "ui-folder-create");
    const chains = new ChainsPage(page);

    await chains.gotoFolder(folder.id);
    await expect(chains.row(chain.name)).toBeVisible();

    await test.step("into a dialog-made folder", async () => {
      await chains.create("New Folder");
      const dialog = page.getByRole("dialog", { name: "New Folder" });
      await expect(dialog.getByRole("textbox", { name: "Name" })).toBeFocused();
      await page.keyboard.type(madeByDialog);
      await dialog.getByRole("checkbox", { name: "Open folder" }).uncheck();
      await dialog.getByRole("button", { name: "Create" }).click();
      await expect(dialog).toBeHidden();

      await expect(await chains.rowAction(chain.name, "Cut")).toBeHidden();
      await expect(await chains.rowAction(madeByDialog, "Paste")).toBeHidden();

      // The list re-parents the chain in its own state, so it leaves the top level of the open folder
      // and shows only while the new folder is expanded.
      await expect(chains.row(chain.name)).toHaveCount(0);
      await chains.row(madeByDialog).getByRole("button", { name: "Expand row", expanded: false }).click();
      await expect(chains.row(chain.name)).toBeVisible();
      await chains.row(madeByDialog).getByRole("button", { name: "Collapse row", expanded: true }).click();
      await expect(chains.row(chain.name)).toHaveCount(0);
    });

    await test.step("into an API-made folder", async () => {
      // The chain's row shows only while the folder that holds it is expanded.
      await chains.row(madeByDialog).getByRole("button", { name: "Expand row", expanded: false }).click();
      await expect(await chains.rowAction(chain.name, "Cut")).toBeHidden();
      await expect(await chains.rowAction(madeByApi.name, "Paste")).toBeHidden();

      await expect.poll(async () => (await catalog.getChain(chain.id)).parentId).toBe(madeByApi.id);
      // The list drops the row it moved without a reload.
      await expect(chains.row(chain.name)).toHaveCount(0);
      expect((await catalog.listNestedChains(madeByApi.id)).map((each) => each.id)).toEqual([chain.id]);
    });
  });

  test("a chain deleted from its row leaves the list", async ({ page, catalog, folder, run }) => {
    const chain = await catalog.createChain(tokenized(run, "ui-chain-delete"), folder.id);
    const chains = new ChainsPage(page);

    await chains.gotoFolder(folder.id);
    await expect(await chains.rowAction(chain.name, "Delete")).toBeHidden();
    const confirm = page.getByRole("dialog").filter({ hasText: "Delete Chain" });
    await waitForDialogReady(confirm);
    await confirm.getByRole("button", { name: "OK" }).click();

    await expect(confirm).toBeHidden();
    await expect(chains.row(chain.name)).toHaveCount(0);
  });
});
