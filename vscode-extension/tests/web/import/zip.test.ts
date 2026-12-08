import JSZip = require("jszip");
import { parse } from "yaml";
import { getApiResponse } from "../../../src/web/response/apiRouter";
import type { ExtensionContext } from "vscode";
import { workspaceTree } from "../../fake-vscode";
import { fixtureText, postImportGroup, resetImportWorkspace } from "../../helpers/importHarness";
import { seedServiceDocument } from "../../helpers/seedServiceDocument";

const systemId = "71300000-0000-4000-8000-000000000000";

async function importZip(entries: Record<string, string>, name = "orders.zip") {
  const zip = new JSZip();
  for (const [name, content] of Object.entries(entries)) {
    zip.file(name, content);
  }
  const content = await zip.generateAsync({ type: "arraybuffer", compression: "DEFLATE" });
  const service = seedServiceDocument({ id: systemId });
  const before = workspaceTree();
  const files = [{ name, type: "application/zip", lastModified: 0, size: content.byteLength, content }];
  const result = await postImportGroup(service, { systemId, name: "orders", files });
  return { before, result, service, files };
}

describe("ZIP specification import", () => {
  let frozen: ReturnType<typeof resetImportWorkspace>;
  beforeEach(() => { frozen = resetImportWorkspace("71300001"); });
  afterEach(() => { frozen.restore(); });

  const cases: { format: string; root: string; entries: Record<string, string> }[] = [
    { format: "WSDL", root: "orders.wsdl", entries: {
      "orders-types.xsd": fixtureText("orders-types.xsd"), "orders.wsdl": fixtureText("orders.wsdl"),
    } },
    { format: "GraphQL", root: "orders.graphql", entries: {
      "orders.graphql": fixtureText("orders.graphql"), "other.graphql": "type Query { extra: Int }",
    } },
    { format: "Protobuf", root: "a-v1.0.0.proto", entries: {
      "z-v2.0.0.proto": 'syntax = "proto3"; package z; message M {} service Z { rpc Get(M) returns (M); }',
      "a-v1.0.0.proto": 'syntax = "proto3"; package a; message M {} service A { rpc Get(M) returns (M); }',
    } },
  ];

  it.each(cases)("imports one $format version and preserves every source", async ({ root, entries: sources }) => {
    const { result } = await importZip(sources);
    expect(result.errorMessage).toBeUndefined();
    const tree = workspaceTree();
    const models = Object.keys(tree).filter((name) => name.endsWith(".api.cip.yaml"));
    expect(models).toHaveLength(1);
    const model = parse(tree[models[0]]);
    const directory = models[0].slice(0, models[0].lastIndexOf("/"));
    expect(model.content.operations.length).toBeGreaterThan(0);
    expect(model.content.specifications.filter((s: { isRoot: boolean }) => s.isRoot))
      .toEqual([expect.objectContaining({ name: root })]);
    for (const entry of model.content.specifications) {
      expect(tree[`${directory}/resources/${entry.filePath}`]).toBe(sources[entry.name]);
    }
    expect(model.content.specifications).toHaveLength(Object.keys(sources).length);
  });

  it("assigns the next version to an unversioned ZIP added to an existing group", async () => {
    const { result, service, files } = await importZip({ "orders.graphql": fixtureText("orders.graphql") }, "orders.ZIP");
    expect(result.errorMessage).toBeUndefined();
    const next = await getApiResponse({
      type: "importSpecification",
      payload: { systemId, specificationGroupId: result.specificationGroupId, files },
    } as any, service, {} as ExtensionContext);
    expect(next.errorMessage).toBeUndefined();
    expect(Object.entries(workspaceTree()).filter(([name]) => name.endsWith(".api.cip.yaml"))
      .map(([, text]) => parse(text).content.version).sort()).toEqual(["1.0.0", "2.0.0"]);
  });

  it("reports an XSD missing from a WSDL archive before saving the group", async () => {
    const { result, before } = await importZip({ "orders.wsdl": fixtureText("orders.wsdl") });
    expect(result.errorMessage).toContain("orders-types.xsd");
    expect(workspaceTree()).toEqual(before);
  });

  it.each(["orders-openapi.yaml", "orders-asyncapi.yaml"])("rejects two independent roots of %s", async (name) => {
    const source = fixtureText(name);
    const { result, before } = await importZip({ [name]: source, "second.yaml": source });
    expect(result.errorMessage).toContain("Multiple main API sources");
    expect(workspaceTree()).toEqual(before);
  });
});
