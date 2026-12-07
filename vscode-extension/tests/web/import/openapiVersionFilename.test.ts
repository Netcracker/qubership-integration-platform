import { postImportGroup, resetImportWorkspace, serializedFile } from "../../helpers/importHarness";
import { seedServiceDocument } from "../../helpers/seedServiceDocument";
import { getApiSpecifications, getOperationInfo } from "../../../src/web/response/serviceApiRead";

const systemId = "payments";

test.each(["2026/12", "release/2/hotfix"])("keeps the imported OpenAPI version %s visible in the service", async (version) => {
  const freeze = resetImportWorkspace("7e11fa11");
  try {
    const uri = seedServiceDocument({ id: systemId });
    const files = [serializedFile("orders-v1.2.3.yaml", `openapi: '3.0.3'
info: { title: Orders, version: '${version}' }
paths:
  /orders:
    get:
      operationId: listOrders
      responses:
        '204': { description: OK }
`)];
    const result = await postImportGroup(uri, { systemId, name: "orders", files });
    const groups = await getApiSpecifications(uri, systemId);
    expect(result.errorMessage).toBeUndefined();
    const versions = groups.flatMap((group) => group.specifications);
    expect(versions.map((api) => api.version)).toEqual([version]);
    const [operation] = versions[0].operations ?? [];
    await expect(getOperationInfo(uri, operation.id)).resolves.toMatchObject({ id: operation.id });
  } finally {
    freeze.restore();
  }
});
