/**
 * Shown failing: drop the chain commit request. The helper no longer selects the requested chain.
 * Shown failing: read the session once. The helper returns before import completes.
 */
import { expect, test } from "@playwright/test";
import type { Catalog } from "../../support/catalog.js";
import { importChainArchive } from "../../support/chain-import.js";

test.describe("chain archive import helper", () => {
  test("selects one chain and waits for its import result", async () => {
    const archive = Buffer.from("chain archive");
    const requests: unknown[] = [];
    const sessions: string[] = [];
    const catalog = {
      async importV3(bytes: Buffer, options: unknown) {
        requests.push({ bytes, options });
        return {
          status: () => 202,
          text: async () => '{"importId":"session-1"}',
          json: async () => ({ importId: "session-1" }),
        };
      },
      async importSessionV3(id: string) {
        sessions.push(id);
        return {
          json: async () => sessions.length === 1 ? {} : {
            result: { chains: [{ id: "chain-1", status: "CREATED" }] },
          },
        };
      },
    } as unknown as Catalog;

    await importChainArchive(catalog, archive, "chain-1");

    expect(requests).toEqual([{
      bytes: archive,
      options: { importRequest: { chainCommitRequests: [{ id: "chain-1", deployAction: "NONE" }] } },
    }]);
    expect(sessions).toEqual(["session-1", "session-1"]);
  });
});
