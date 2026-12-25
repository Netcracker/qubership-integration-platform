/** The Properties tab saves the group through moveChain before updateChain writes the other fields. */
import type { FrameLocator } from "@playwright/test";
import { test, expect } from "../../support/vscode-guard.js";
import { addTag } from "../../support/pick-option.js";
import { chainFile, MOCHA_CHAIN_ID, parseChain } from "../../support/vscode-workspace.js";

const CHAIN = chainFile(MOCHA_CHAIN_ID);

/** A field of the Properties form by its label, which antd names with a leading `* ` when the field is required. */
const field = (webview: FrameLocator, role: "textbox" | "combobox", label: string) =>
  webview.getByRole(role, { name: new RegExp(`^(\\* )?${label}$`) });

test.describe("chain properties", () => {
  test("an applied name, group, description, and label are written", async ({ vscode, messages }) => {
    await vscode.open();
    await vscode.openFile(CHAIN);
    const { webview } = vscode;
    await webview.getByRole("tab", { name: "Properties", exact: true }).click();

    const name = field(webview, "textbox", "Name");
    await expect(name).toHaveValue("vsc-fixture-chain");
    await name.fill("vsc-fixture-chain-renamed");
    await field(webview, "textbox", "Group").fill("e2e/moved");
    await field(webview, "textbox", "Description").fill("set in VS Code");
    await addTag(webview, field(webview, "combobox", "Labels"), "e2e-label");
    const apply = webview.getByRole("button", { name: /Apply$/ });
    await apply.click();
    await expect(apply).toBeDisabled();

    const chain = parseChain(await vscode.readAsText((each) => parseChain(each).name === "vsc-fixture-chain-renamed"));
    expect({ name: chain.name, group: chain.metaInfo?.group, description: chain.content.description, labels: chain.content.labels }).toEqual({
      name: "vsc-fixture-chain-renamed",
      group: "e2e/moved",
      description: "set in VS Code",
      labels: ["e2e-label"],
    });
    expect(messages.answered()).toEqual(expect.arrayContaining(["moveChain", "updateChain"]));
  });
});
