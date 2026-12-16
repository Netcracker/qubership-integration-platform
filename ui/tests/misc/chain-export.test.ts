/**
 * @jest-environment jsdom
 */
import { downloadChainsExport } from "../../src/misc/chain-export";
import { downloadFile, mergeZipArchives } from "../../src/misc/download-utils";

jest.mock("../../src/misc/download-utils", () => ({
  downloadFile: jest.fn(),
  mergeZipArchives: jest.fn().mockResolvedValue(new Blob(["merged"])),
}));

const chains = new File(["chains"], "chains.zip");
const services = new File(["services"], "services.zip");
const api = {
  exportChains: async () => chains,
  exportAllChains: async () => chains,
  getServicesUsedByChains: async () => [
    { systemId: "inventory", usedSystemModelIds: ["items"] },
  ],
  exportServices: async () => services,
  exportVariables: jest.fn(),
};
const options = {
  exportSubchains: false,
  exportServices: true,
  exportVariables: false,
};

beforeEach(() => jest.clearAllMocks());

it("exports services when the client has no context service method", async () => {
  await downloadChainsExport(api, ["chain"], options);
  expect(mergeZipArchives).toHaveBeenCalledWith([chains, services]);
  expect(downloadFile).toHaveBeenCalledWith(
    expect.objectContaining({ name: chains.name }),
  );
});

it("reports an export error even when its text includes 'not implemented'", async () => {
  const failure = new Error("Export failed: format not implemented");
  const client = {
    ...api,
    exportContextServices: async () => {
      throw failure;
    },
  };
  await expect(downloadChainsExport(client, ["chain"], options)).rejects.toBe(
    failure,
  );
  expect(downloadFile).not.toHaveBeenCalled();
});
