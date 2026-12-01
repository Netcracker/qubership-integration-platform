export const FILE_EXTENSIONS = {
  api: ".api.cip.yaml",
  apiGroup: ".api-group.cip.yaml",
  chain: ".chain.cip.yaml",
  service: ".service.cip.yaml",
  contextService: ".context-service.cip.yaml",
  mcpService: ".mcp-service.cip.yaml",
  specificationGroup: ".specification-group.cip.yaml",
  specification: ".specification.cip.yaml",
} as const;

export function extractFilename(fileUri: { path: string } | string): string {
  if (typeof fileUri === "string") {
    return fileUri.split("/").pop() || "";
  }
  return fileUri.path.split("/").pop() || "";
}

export function hasFileExtension(
  uri: { path: string } | string,
  extension: string,
): boolean {
  const filename = extractFilename(uri);
  return (
    filename.endsWith(extension) ||
    ([FILE_EXTENSIONS.api, FILE_EXTENSIONS.apiGroup].some(
      (type) => type === extension,
    ) &&
      filename.endsWith(extension.replace(".cip.yaml", ".qip.yaml")))
  );
}
