export function apiGroupsPath(systemId: string) {
  return `/services/systems/${encodeURIComponent(systemId)}/specificationGroups`;
}

export function apiVersionsPath(systemId: string, groupId: string) {
  return `${apiGroupsPath(systemId)}/${encodeURIComponent(groupId)}/specifications`;
}

export function operationsPath(
  systemId: string,
  groupId: string,
  versionId: string,
  operationId?: string,
) {
  const path = `${apiVersionsPath(systemId, groupId)}/${encodeURIComponent(versionId)}/operations`;
  return operationId ? `${path}/${encodeURIComponent(operationId)}` : path;
}
