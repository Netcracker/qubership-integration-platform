import type { Api } from "../api/api.ts";
import type { ExportChainOptions } from "../components/modal/ExportChains.tsx";
import { downloadFile, mergeZipArchives } from "./download-utils.ts";

type ChainExportApi = Pick<
  Api,
  | "exportChains"
  | "exportAllChains"
  | "getServicesUsedByChains"
  | "exportServices"
  | "exportVariables"
> &
  Partial<Pick<Api, "exportContextServices">>;

/** Downloads chains as one archive, with the options the chains page export offers. */
export async function downloadChainsExport(
  api: ChainExportApi,
  chainIds: string[],
  options: ExportChainOptions,
): Promise<void> {
  const chainsFile = chainIds.length
    ? await api.exportChains(chainIds, options.exportSubchains)
    : await api.exportAllChains();
  const additions = await exportAdditionsForChains(api, chainIds, options);
  const files = [chainsFile, ...additions].filter((file) => file.size > 0);
  if (files.length === 1 && files[0] === chainsFile) {
    downloadFile(chainsFile);
    return;
  }
  const archive = await mergeZipArchives(files);
  downloadFile(
    new File([archive], chainsFile.name, { type: "application/zip" }),
  );
}

async function exportAdditionsForChains(
  api: ChainExportApi,
  chainIds: string[],
  options: ExportChainOptions,
): Promise<File[]> {
  const data: File[] = [];

  if (options.exportServices) {
    const usedServices = await api.getServicesUsedByChains(
      chainIds,
      options.exportSubchains,
    );
    if (usedServices.length > 0) {
      const serviceIds = usedServices.map((i) => i.systemId);
      const modelIds = usedServices.flatMap((i) => i.usedSystemModelIds ?? []);

      const servicesData = await api.exportServices(serviceIds, modelIds);
      data.push(servicesData);

      if (api.exportContextServices) {
        data.push(await api.exportContextServices(serviceIds));
      }
    }
  }

  if (options.exportVariables) {
    const variablesData = await api.exportVariables([], true);
    data.push(variablesData);
  }

  return data;
}
