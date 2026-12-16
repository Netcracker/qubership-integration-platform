/** What the chain import and export specs share: the archive layout, the import, and the absence check. */
import { expect } from "@playwright/test";
import type { Catalog, ImportResult, ImportSessionV3 } from "./catalog.js";

/** The one entry a chain archive holds, spelled the way the exporter spells it. */
export function chainEntry(chainId: string): string {
  return `chains/${chainId}/${chainId}.chain.cip.yaml`;
}

export async function importChains(
  catalog: Catalog,
  archive: Buffer,
): Promise<{ status: number; body: ImportResult }> {
  const response = await catalog.importChains(archive);
  return { status: response.status(), body: (await response.json()) as ImportResult };
}

/** Whether a chain answers at all, so a case can assert its absence without catching. */
export async function chainExists(catalog: Catalog, id: string): Promise<boolean> {
  return (await catalog.raw("get", `/v1/chains/${id}`)).status() === 200;
}

export async function importChainArchive(catalog: Catalog, archive: Buffer, chainId: string) {
  const started = await catalog.importV3(archive, {
    importRequest: { chainCommitRequests: [{ id: chainId, deployAction: "NONE" }] },
  });
  expect(started.status(), await started.text()).toBe(202);
  const { importId } = await started.json();
  await expect.poll(async () => {
    const session: ImportSessionV3 = await (await catalog.importSessionV3(importId)).json();
    return session.error ?? session.result?.chains;
  }).toEqual([expect.objectContaining({ id: chainId, status: "CREATED" })]);
}
