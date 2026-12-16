import Ajv from "ajv";
import { buildSchema } from "graphql";
import JSZip = require("jszip");
import { parse } from "yaml";
import { getApiResponse } from "../../../src/web/response/apiRouter";
import { getOperationInfo } from "../../../src/web/response/serviceApiRead";
import type { ExtensionContext } from "vscode";
import { setApiFormat, workspace, workspaceTree, workspaceUri } from "../../fake-vscode";
import { errorMessagesShown, fixtureText, postImportGroup, resetImportWorkspace, serializedFile } from "../../helpers/importHarness";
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

  test("keeps the WSDL binding namespace in a legacy archive import", async () => {
    setApiFormat("legacy");
    const { result } = await importZip({
      "orders.wsdl": fixtureText("orders.wsdl"),
      "orders-types.xsd": fixtureText("orders-types.xsd"),
    });
    expect(result.errorMessage).toBeUndefined();
    expect(errorMessagesShown()).toEqual([]);
    const version = parse(workspaceTree()[`services/${systemId}/${systemId}-orders-1.0.0.specification.cip.yaml`]);
    expect(version.content.operations[0].specification).toMatchObject({
      protocol: "SOAP",
      binding: "OrdersBinding",
      bindingNamespace: "http://orders.qip.test/",
    });
  });

  test.each(["current", "customers/v2"])("requires the listed XSD under %s after import", async (folder) => {
    const xsd = fixtureText("orders-types.xsd");
    const path = `${folder}/order-types.xsd`;
    const { result, service } = await importZip({
      "orders.wsdl": fixtureText("orders.wsdl").replace('schemaLocation="orders-types.xsd"', `schemaLocation="${path}"`),
      [path]: xsd,
      "order-types.xsd": xsd.replace('name="city"', 'name="obsolete"'),
    });
    expect(result.errorMessage).toBeUndefined();
    const tree = workspaceTree();
    const api = parse(tree[Object.keys(tree).find((key) => key.endsWith(".api.cip.yaml"))!]);
    const operation = api.content.operations.find((op: { name: string }) => op.name === "createOrder");
    const selected = Object.keys(tree).find((key) => key.endsWith(`/${path}`))!;
    const read = () => getOperationInfo(service, operation.id);
    const original = await read();
    expect(JSON.stringify(original.requestSchema)).toContain('"city"');
    await workspace.fs.delete(workspaceUri(selected));
    await expect(read()).rejects.toThrow("Missing WSDL source");
    await workspace.fs.writeFile(workspaceUri(selected), new TextEncoder().encode(xsd));
    expect((await read()).requestSchema).toEqual(original.requestSchema);
  });

  test.each([false, true])("strips a Protobuf archive prefix without overwriting sources (reverse: %s)", async (reverse) => {
    const entries = [
      ["api/api/orders.proto", 'syntax="proto3"; message Order {}'],
      ["api/orders.proto", 'syntax="proto3"; import "api/orders.proto"; import "reply.proto"; service Orders { rpc Create(Order) returns (Reply); }'],
      ["api/reply.proto", 'syntax="proto3"; message Reply {}'],
    ];
    const { result } = await importZip(Object.fromEntries(reverse ? entries.reverse() : entries));
    expect(result.errorMessage).toBeUndefined();
    const tree = workspaceTree();
    const file = Object.keys(tree).find((key) => key.endsWith(".api.cip.yaml"))!;
    const model = parse(tree[file]);
    expect(model.content.operations).toEqual([expect.objectContaining({ name: "Orders.Create" })]);
    const directory = file.slice(0, file.lastIndexOf("/"));
    for (const [name, content] of entries) {
      const source = model.content.specifications.find((s: { name: string }) => s.name === name.slice(4));
      expect(tree[`${directory}/resources/${source.filePath}`]).toBe(content);
    }
  });

  test.each(["a.wsdl", "./a.wsdl"])("resolves a WSDL import back to the root through %s", async (root) => {
    const start = '<definitions xmlns="http://schemas.xmlsoap.org/wsdl/" xmlns:a="urn:a" xmlns:b="urn:b" xmlns:s="http://schemas.xmlsoap.org/wsdl/soap/" xmlns:xs="http://www.w3.org/2001/XMLSchema"';
    const { result, service } = await importZip({
      "a.wsdl": `${start} targetNamespace="urn:a">
        <import namespace="urn:b" location="b.wsdl"/>
        <message name="M"><part name="v" type="xs:string"/></message>
        <service name="S"><port name="P" binding="b:B"><s:address location="https://example.org"/></port></service>
      </definitions>`,
      "b.wsdl": `${start} targetNamespace="urn:b">
        <import namespace="urn:a" location="${root}"/>
        <portType name="P"><operation name="Ping"><input message="a:M"/></operation></portType>
        <binding name="B" type="b:P"><s:binding transport="http://schemas.xmlsoap.org/soap/http" style="rpc"/>
          <operation name="Ping"><s:operation soapAction="ping"/><input><s:body use="literal" namespace="urn:b"/></input></operation>
        </binding>
      </definitions>`,
    });
    expect(result.errorMessage).toBeUndefined();
    const tree = workspaceTree();
    const [operation] = parse(tree[Object.keys(tree).find((key) => key.endsWith(".api.cip.yaml"))!]).content.operations;
    expect(operation.name).toBe("Ping");
    expect((await getOperationInfo(service, operation.id)).requestSchema).toHaveProperty("application/xml");
  });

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

  it("reports conflicting copies of a canonical source path before saving an API", async () => {
    const earlier = fixtureText("orders-openapi.yaml");
    const { result, before } = await importZip({
      "parts/orders.yaml": earlier,
      "parts/./orders.yaml": earlier.replace("Orders", "Alternate"),
    });
    expect(result.errorMessage).toContain('conflicting copies of "parts/orders.yaml"');
    expect(workspaceTree()).toEqual(before);
  });

  it("reports an XSD missing from a WSDL archive before saving the group", async () => {
    const { result, before } = await importZip({ "orders.wsdl": fixtureText("orders.wsdl") });
    expect(result.errorMessage).toContain("orders-types.xsd");
    expect(workspaceTree()).toEqual(before);
  });

  it.each(["orders-openapi.yaml", "orders-asyncapi.yaml"])("rejects two independent roots of %s and lists their names", async (name) => {
    const source = fixtureText(name);
    const { result, before } = await importZip({ [name]: source, "second.yaml": source });
    expect(result.errorMessage).toBe(
      `The ZIP archive contains more than one API definition: ${name}, second.yaml. Upload each definition and its dependencies in a separate ZIP archive.`,
    );
    expect(workspaceTree()).toEqual(before);

    const reversed = await importZip({ "second.yaml": source, [name]: source });
    expect(reversed.result.errorMessage).toBe(
      `The ZIP archive contains more than one API definition: second.yaml, ${name}. Upload each definition and its dependencies in a separate ZIP archive.`,
    );
    expect(workspaceTree()).toEqual(reversed.before);
  });

  it.each([
    [
      "base before extension",
      {
        "schema.graphql": "type Query { payment(id: ID!): String }",
        "ext.graphql": "extend type Query { refunds(id: ID!): String }",
      },
    ],
    [
      "extension before base",
      {
        "ext.graphql": "extend type Query { refunds(id: ID!): String }",
        "schema.graphql": "type Query { payment(id: ID!): String }",
      },
    ],
  ])("combines GraphQL extend type files regardless of ZIP entry order (%s)", async (_label, entries) => {
    const { result, service } = await importZip(entries, "billing.zip");
    expect(result.errorMessage).toBeUndefined();
    const tree = workspaceTree();
    const modelPath = Object.keys(tree).find((name) => name.endsWith(".api.cip.yaml"))!;
    const model = parse(tree[modelPath]);
    expect(model.content.operations.map((op: { name: string }) => op.name).sort()).toEqual([
      "payment",
      "refunds",
    ]);
    for (const op of model.content.operations) {
      const info = await getOperationInfo(service, op.id);
      expect(info.specification.operation).toContain(op.name);
    }
  });

  it.each([
    [
      "a before b",
      {
        "a.graphql": "type Query { payment: String }",
        "b.graphql": "type Query { refunds: String }",
      },
    ],
    [
      "b before a",
      {
        "b.graphql": "type Query { refunds: String }",
        "a.graphql": "type Query { payment: String }",
      },
    ],
  ])("rejects ambiguous multi-root GraphQL ZIP in both entry orders (%s)", async (_label, entries) => {
    const { result, before } = await importZip(entries, "multi-gql.zip");
    expect(result.errorMessage).toContain('GraphQL root object type "Query" is defined in multiple files (a.graphql, b.graphql)');
    expect(workspaceTree()).toEqual(before);
  });

  it("names the files with duplicate GraphQL schema declarations", async () => {
    const { result, before } = await importZip({
      "orders.graphql": "schema { query: Orders } type Orders { orders: [String] }",
      "payments.graphql": "schema { query: Payments } type Payments { payments: [String] }",
    }, "multi-gql.zip");

    expect(result.errorMessage).toContain("more than one GraphQL schema definition (orders.graphql, payments.graphql)");
    expect(workspaceTree()).toEqual(before);
  });

  it.each([
    ["a.wsdl before b.wsdl", ["a.wsdl", "b.wsdl"]],
    ["b.wsdl before a.wsdl", ["b.wsdl", "a.wsdl"]],
    ["pay.xml before refund.xml", ["pay.xml", "refund.xml"]],
    ["refund.xml before pay.xml", ["refund.xml", "pay.xml"]],
    ["mixed pay.wsdl and refund.xml", ["pay.wsdl", "refund.xml"]],
  ])("rejects two independent complete WSDL roots in both entry orders (%s)", async (_label, order) => {
    const makeWsdl = (opName: string) => `<?xml version="1.0" encoding="UTF-8"?>
<wsdl:definitions xmlns:wsdl="http://schemas.xmlsoap.org/wsdl/"
  xmlns:soap="http://schemas.xmlsoap.org/wsdl/soap/"
  xmlns:xsd="http://www.w3.org/2001/XMLSchema"
  xmlns:tns="urn:${opName}"
  targetNamespace="urn:${opName}">
  <wsdl:types>
    <xsd:schema targetNamespace="urn:${opName}">
      <xsd:element name="${opName}Req" type="xsd:string"/>
    </xsd:schema>
  </wsdl:types>
  <wsdl:message name="${opName}Msg"><wsdl:part name="body" element="tns:${opName}Req"/></wsdl:message>
  <wsdl:portType name="${opName}Port"><wsdl:operation name="${opName}"><wsdl:input message="tns:${opName}Msg"/><wsdl:output message="tns:${opName}Msg"/></wsdl:operation></wsdl:portType>
  <wsdl:binding name="${opName}Binding" type="tns:${opName}Port"><soap:binding style="document" transport="http://schemas.xmlsoap.org/soap/http"/><wsdl:operation name="${opName}"><soap:operation soapAction="${opName}"/><wsdl:input><soap:body use="literal"/></wsdl:input><wsdl:output><soap:body use="literal"/></wsdl:output></wsdl:operation></wsdl:binding>
  <wsdl:service name="${opName}Service"><wsdl:port name="${opName}Endpoint" binding="tns:${opName}Binding"><soap:address location="http://example.test/${opName}"/></wsdl:port></wsdl:service>
</wsdl:definitions>`;
    const entries: Record<string, string> = {};
    for (const file of order) {
      entries[file] = makeWsdl(file.startsWith("a") || file.startsWith("pay") ? "Pay" : "Refund");
    }
    const { result, before } = await importZip(entries, "multi-wsdl.zip");
    expect(result.errorMessage).toContain("Multiple main WSDL files");
    expect(result.errorMessage).toContain(order[0]);
    expect(result.errorMessage).toContain(order[1]);
    expect(workspaceTree()).toEqual(before);
  });

  it("follows WSDL import across .xml files while keeping XSD dependencies", async () => {
    const xsd = `<?xml version="1.0" encoding="UTF-8"?>
<xsd:schema xmlns:xsd="http://www.w3.org/2001/XMLSchema" targetNamespace="urn:billing">
  <xsd:element name="PayReq" type="xsd:string"/>
</xsd:schema>`;
    const bindingWsdl = `<?xml version="1.0" encoding="UTF-8"?>
<wsdl:definitions xmlns:wsdl="http://schemas.xmlsoap.org/wsdl/"
  xmlns:soap="http://schemas.xmlsoap.org/wsdl/soap/"
  xmlns:xsd="http://www.w3.org/2001/XMLSchema"
  xmlns:tns="urn:billing"
  targetNamespace="urn:billing">
  <wsdl:types>
    <xsd:schema targetNamespace="urn:billing">
      <xsd:include schemaLocation="types.xsd"/>
    </xsd:schema>
  </wsdl:types>
  <wsdl:message name="PayMsg"><wsdl:part name="body" element="tns:PayReq"/></wsdl:message>
  <wsdl:portType name="BillingPort"><wsdl:operation name="Pay"><wsdl:input message="tns:PayMsg"/><wsdl:output message="tns:PayMsg"/></wsdl:operation></wsdl:portType>
  <wsdl:binding name="BillingBinding" type="tns:BillingPort"><soap:binding style="document" transport="http://schemas.xmlsoap.org/soap/http"/><wsdl:operation name="Pay"><soap:operation soapAction="Pay"/><wsdl:input><soap:body use="literal"/></wsdl:input><wsdl:output><soap:body use="literal"/></wsdl:output></wsdl:operation></wsdl:binding>
</wsdl:definitions>`;
    const serviceWsdl = `<?xml version="1.0" encoding="UTF-8"?>
<wsdl:definitions xmlns:wsdl="http://schemas.xmlsoap.org/wsdl/"
  xmlns:soap="http://schemas.xmlsoap.org/wsdl/soap/"
  xmlns:tns="urn:billing"
  targetNamespace="urn:billing">
  <wsdl:import namespace="urn:billing" location="binding.xml"/>
  <wsdl:service name="BillingService"><wsdl:port name="BillingEndpoint" binding="tns:BillingBinding"><soap:address location="http://example.test/billing"/></wsdl:port></wsdl:service>
</wsdl:definitions>`;

    const { result } = await importZip(
      { "binding.xml": bindingWsdl, "service.xml": serviceWsdl, "types.xsd": xsd },
      "billing-xml.zip",
    );
    expect(result.errorMessage).toBeUndefined();
    const tree = workspaceTree();
    const modelPath = Object.keys(tree).find((name) => name.endsWith(".api.cip.yaml"))!;
    const model = parse(tree[modelPath]);
    expect(model.content.operations.map((op: { name: string }) => op.name)).toEqual(["Pay"]);
    expect(model.content.specifications.filter((s: { isRoot: boolean }) => s.isRoot))
      .toEqual([expect.objectContaining({ name: "service.xml" })]);
  });

  it.each([
    ["README.md at archive root", { "README.md": "Payments API" }],
    ["LICENSE inside wrapper directory", { "project/LICENSE": "Apache-2.0" }],
  ])("normalizes wrapped Protobuf archive paths ignoring %s", async (_label, extraEntries) => {
    const commonProto = `syntax = "proto3";
package payments;
message PayRequest { string id = 1; }
message PayResponse { bool ok = 1; }`;
    const paymentsProto = `syntax = "proto3";
package payments;
import "common.proto";
service Payments {
  rpc Pay(PayRequest) returns (PayResponse);
}`;
    const { result } = await importZip(
      {
        "project/payments.proto": paymentsProto,
        "project/common.proto": commonProto,
        ...extraEntries,
      },
      "payments-proto.zip",
    );
    expect(result.errorMessage).toBeUndefined();
    const tree = workspaceTree();
    const modelPath = Object.keys(tree).find((name) => name.endsWith(".api.cip.yaml"))!;
    const model = parse(tree[modelPath]);
    expect(model.content.operations.map((op: { name: string }) => op.name)).toEqual(["Payments.Pay"]);
    expect(
      model.content.specifications
        .filter((s: { name: string }) => s.name.endsWith(".proto"))
        .map((s: { name: string }) => s.name)
        .sort(),
    ).toEqual(["common.proto", "payments.proto"]);
  });

  it.each([
    ["root first", ["service.wsdl", "binding.wsdl"]],
    ["binding first", ["binding.wsdl", "service.wsdl"]],
  ])("follows WSDL import to select the root regardless of archive order (%s)", async (_label, order) => {
    const bindingWsdl = `<?xml version="1.0" encoding="UTF-8"?>
<wsdl:definitions xmlns:wsdl="http://schemas.xmlsoap.org/wsdl/"
  xmlns:soap="http://schemas.xmlsoap.org/wsdl/soap/"
  xmlns:xsd="http://www.w3.org/2001/XMLSchema"
  xmlns:tns="urn:billing"
  targetNamespace="urn:billing">
  <wsdl:types>
    <xsd:schema targetNamespace="urn:billing">
      <xsd:element name="PayReq" type="xsd:string"/>
    </xsd:schema>
  </wsdl:types>
  <wsdl:message name="PayMsg"><wsdl:part name="body" element="tns:PayReq"/></wsdl:message>
  <wsdl:portType name="BillingPort"><wsdl:operation name="Pay"><wsdl:input message="tns:PayMsg"/><wsdl:output message="tns:PayMsg"/></wsdl:operation></wsdl:portType>
  <wsdl:binding name="BillingBinding" type="tns:BillingPort"><soap:binding style="document" transport="http://schemas.xmlsoap.org/soap/http"/><wsdl:operation name="Pay"><soap:operation soapAction="Pay"/><wsdl:input><soap:body use="literal"/></wsdl:input><wsdl:output><soap:body use="literal"/></wsdl:output></wsdl:operation></wsdl:binding>
</wsdl:definitions>`;
    const serviceWsdl = `<?xml version="1.0" encoding="UTF-8"?>
<wsdl:definitions xmlns:wsdl="http://schemas.xmlsoap.org/wsdl/"
  xmlns:soap="http://schemas.xmlsoap.org/wsdl/soap/"
  xmlns:tns="urn:billing"
  targetNamespace="urn:billing">
  <wsdl:import namespace="urn:billing" location="binding.wsdl"/>
  <wsdl:service name="BillingService"><wsdl:port name="BillingEndpoint" binding="tns:BillingBinding"><soap:address location="http://example.test/billing"/></wsdl:port></wsdl:service>
</wsdl:definitions>`;
    const entries: Record<string, string> = {};
    for (const file of order) {
      entries[file] = file === "service.wsdl" ? serviceWsdl : bindingWsdl;
    }
    const { result } = await importZip(entries, "billing-wsdl.zip");
    expect(result.errorMessage).toBeUndefined();
    const tree = workspaceTree();
    const modelPath = Object.keys(tree).find((name) => name.endsWith(".api.cip.yaml"))!;
    const model = parse(tree[modelPath]);
    expect(model.content.operations.map((op: { name: string }) => op.name)).toEqual(["Pay"]);
    expect(model.content.specifications.filter((s: { isRoot: boolean }) => s.isRoot))
      .toEqual([expect.objectContaining({ name: "service.wsdl" })]);
  });

  it("rejects mixed ZIP and loose file selections by naming the ZIP", async () => {
    const zip = new JSZip();
    zip.file("v1.yaml", fixtureText("orders-openapi.yaml"));
    const zipBytes = await zip.generateAsync({ type: "arraybuffer", compression: "DEFLATE" });
    const service = seedServiceDocument({ id: systemId });
    const before = workspaceTree();
    const result = await postImportGroup(service, {
      systemId,
      name: "orders",
      files: [
        { name: "v1.zip", type: "application/zip", lastModified: 0, size: zipBytes.byteLength, content: zipBytes },
        serializedFile("v2.yaml", fixtureText("orders-openapi.yaml").replace("1.0.0", "2.0.0")),
      ],
    });
    expect(result.errorMessage).toContain('"v1.zip"');
    expect(result.errorMessage).toContain("separately");
    expect(workspaceTree()).toEqual(before);
  });

  it("rejects multiple ZIP archives by naming each archive", async () => {
    const makeZip = async (ver: string) => {
      const zip = new JSZip();
      zip.file("openapi.yaml", fixtureText("orders-openapi.yaml").replace("1.0.0", ver));
      return await zip.generateAsync({ type: "arraybuffer", compression: "DEFLATE" });
    };
    const z1 = await makeZip("1.0.0");
    const z2 = await makeZip("2.0.0");
    const service = seedServiceDocument({ id: systemId });
    const before = workspaceTree();
    const result = await postImportGroup(service, {
      systemId,
      name: "orders",
      files: [
        { name: "v1.zip", type: "application/zip", lastModified: 0, size: z1.byteLength, content: z1 },
        { name: "v2.zip", type: "application/zip", lastModified: 0, size: z2.byteLength, content: z2 },
      ],
    });
    expect(result.errorMessage).toContain('"v1.zip"');
    expect(result.errorMessage).toContain('"v2.zip"');
    expect(workspaceTree()).toEqual(before);
  });

  it("strips a single common enclosing directory from a Protobuf ZIP so imports stay root-relative", async () => {
    const { result, service } = await importZip({
      "project/payments.proto": 'syntax = "proto3"; package billing; import "common.proto"; service Payments { rpc Pay(Money) returns (Money); }',
      "project/common.proto": 'syntax = "proto3"; package billing; message Money { int64 amount = 1; }',
    }, "billing.zip");
    expect(result.errorMessage).toBeUndefined();
    const tree = workspaceTree();
    const modelPath = Object.keys(tree).find((name) => name.endsWith(".api.cip.yaml"))!;
    const model = parse(tree[modelPath]);
    expect(model.content.specifications.map((s: { name: string }) => s.name).sort()).toEqual([
      "common.proto",
      "payments.proto",
    ]);
    const info = await getOperationInfo(service, model.content.operations[0].id);
    expect(info.requestSchema["application/json"]).toBeDefined();
  });

  it("rejects a Protobuf ZIP whose relative import cannot resolve from the archive root", async () => {
    const { result, before } = await importZip({
      "a/payments.proto": 'syntax = "proto3"; package billing; import "common.proto"; service Payments { rpc Pay(Money) returns (Money); }',
      "a/common.proto": 'syntax = "proto3"; package billing; message Money { int64 amount = 1; }',
      "b/other.proto": 'syntax = "proto3"; package other; message Empty {}',
    }, "broken-proto.zip");
    expect(result.errorMessage).toContain('Missing Protobuf source "common.proto"');
    expect(workspaceTree()).toEqual(before);
  });

  it("preserves root-relative subdirectory imports in a Protobuf ZIP", async () => {
    const { result } = await importZip({
      "payments.proto": 'syntax = "proto3"; package billing; import "shared/common.proto"; service Payments { rpc Pay(Money) returns (Money); }',
      "shared/common.proto": 'syntax = "proto3"; package billing; message Money { int64 amount = 1; }',
    }, "subdir-proto.zip");
    expect(result.errorMessage).toBeUndefined();
    const tree = workspaceTree();
    const modelPath = Object.keys(tree).find((name) => name.endsWith(".api.cip.yaml"))!;
    const model = parse(tree[modelPath]);
    expect(model.content.specifications.map((s: { name: string }) => s.name).sort()).toEqual([
      "payments.proto",
      "shared/common.proto",
    ]);
  });

  it("rejects a WSDL ZIP when a referenced XSD is in the wrong directory and succeeds at the exact path", async () => {
    const wsdl = `<?xml version="1.0" encoding="UTF-8"?>
<wsdl:definitions xmlns:wsdl="http://schemas.xmlsoap.org/wsdl/"
  xmlns:soap="http://schemas.xmlsoap.org/wsdl/soap/"
  xmlns:xsd="http://www.w3.org/2001/XMLSchema"
  xmlns:tns="urn:orders"
  targetNamespace="urn:orders">
  <wsdl:types>
    <xsd:schema targetNamespace="urn:orders">
      <xsd:include schemaLocation="types/order.xsd"/>
    </xsd:schema>
  </wsdl:types>
  <wsdl:message name="GetOrderReq"><wsdl:part name="body" element="tns:Order"/></wsdl:message>
  <wsdl:message name="GetOrderRes"><wsdl:part name="body" element="tns:Order"/></wsdl:message>
  <wsdl:portType name="OrderPort">
    <wsdl:operation name="GetOrder">
      <wsdl:input message="tns:GetOrderReq"/>
      <wsdl:output message="tns:GetOrderRes"/>
    </wsdl:operation>
  </wsdl:portType>
  <wsdl:binding name="OrderBinding" type="tns:OrderPort">
    <soap:binding style="document" transport="http://schemas.xmlsoap.org/soap/http"/>
    <wsdl:operation name="GetOrder">
      <soap:operation soapAction="urn:orders/GetOrder"/>
      <wsdl:input><soap:body use="literal"/></wsdl:input>
      <wsdl:output><soap:body use="literal"/></wsdl:output>
    </wsdl:operation>
  </wsdl:binding>
  <wsdl:service name="OrderService">
    <wsdl:port name="OrderPort" binding="tns:OrderBinding">
      <soap:address location="https://orders.example.com/soap"/>
    </wsdl:port>
  </wsdl:service>
</wsdl:definitions>`;
    const orderXsd = `<?xml version="1.0" encoding="UTF-8"?>
<xsd:schema xmlns:xsd="http://www.w3.org/2001/XMLSchema" targetNamespace="urn:orders" xmlns:tns="urn:orders">
  <xsd:include schemaLocation="common/money.xsd"/>
  <xsd:element name="Order" type="tns:Money"/>
</xsd:schema>`;
    const moneyXsd = `<?xml version="1.0" encoding="UTF-8"?>
<xsd:schema xmlns:xsd="http://www.w3.org/2001/XMLSchema" targetNamespace="urn:orders">
  <xsd:simpleType name="Money"><xsd:restriction base="xsd:decimal"/></xsd:simpleType>
</xsd:schema>`;

    const wrongDirect = await importZip({
      "orders.wsdl": wsdl,
      "examples/order.xsd": orderXsd,
      "types/common/money.xsd": moneyXsd,
    }, "wrong-direct.zip");
    expect(wrongDirect.result.errorMessage).toContain("types/order.xsd");
    expect(workspaceTree()).toEqual(wrongDirect.before);

    const wrongTransitive = await importZip({
      "orders.wsdl": wsdl,
      "types/order.xsd": orderXsd,
      "other/money.xsd": moneyXsd,
    }, "wrong-transitive.zip");
    expect(wrongTransitive.result.errorMessage).toContain("common/money.xsd");
    expect(workspaceTree()).toEqual(wrongTransitive.before);

    const exact = await importZip({
      "orders.wsdl": wsdl,
      "types/order.xsd": orderXsd,
      "types/common/money.xsd": moneyXsd,
    }, "exact-paths.zip");
    expect(exact.result.errorMessage).toBeUndefined();
  });

  it("composes multi-file GraphQL sources in getSpecificationModelSource for the mapper", async () => {
    const { result, service } = await importZip({
      "schema.graphql": "type Query { order: Order }",
      "orders.graphql": "type Order { id: ID! }\nextend type Query { status: String }",
    }, "orders-gql.zip");
    expect(result.errorMessage).toBeUndefined();

    const versions = await getApiResponse({
      type: "getSpecificationModel",
      payload: { serviceId: systemId, groupId: result.specificationGroupId },
    } as any, service, {} as ExtensionContext);
    expect(versions).toHaveLength(1);

    const source = await getApiResponse({
      type: "getSpecificationModelSource",
      payload: versions[0].id,
    } as any, service, {} as ExtensionContext);

    const schema = buildSchema(source);
    expect(schema.getQueryType()?.getFields().order.type.toString()).toBe("Order");
    expect(schema.getQueryType()?.getFields().status.type.toString()).toBe("String");
  });

  it.each([
    ["yield%", "properties.yaml#/properties/yield%25"],
    ["rate%20%", "properties.yaml#/properties/rate%2520%25"],
  ])("imports and validates OpenAPI companion property %s containing percent signs", async (fieldName, ref) => {
    const rootYaml = `openapi: 3.1.0
info:
  title: Inventory
  version: "1.0.0"
paths:
  /stock:
    get:
      operationId: findStock
      responses:
        "200":
          description: Stock
          content:
            application/json:
              schema:
                type: object
                properties:
                  result:
                    $ref: "${ref}"
`;
    const companionYaml = `type: object
properties:
  "${fieldName}":
    type: integer
    minimum: 1
`;
    const { result, service } = await importZip({
      "inventory.yaml": rootYaml,
      "properties.yaml": companionYaml,
    }, "percent-openapi.zip");
    expect(result.errorMessage).toBeUndefined();

    const tree = workspaceTree();
    const modelPath = Object.keys(tree).find((name) => name.endsWith(".api.cip.yaml"))!;
    const model = parse(tree[modelPath]);
    const info = await getOperationInfo(service, model.content.operations[0].id);
    const responseSchema = (info.responseSchemas["200"] as Record<string, any>)["application/json"];

    const ajv = new Ajv({ strict: false });
    const validate = ajv.compile(responseSchema);
    expect(validate({ result: 2 })).toBe(true);
    expect(validate({ result: 0 })).toBe(false);
    expect(validate({ result: "2" })).toBe(false);
  });

  it.each([
    ["damaged root", "MARKER_A"],
    ["damaged companion", "COMPANION_A"],
  ])("rejects a ZIP archive with a bad CRC32 checksum (%s) before saving", async (_label, marker) => {
    const zip = new JSZip();
    zip.file("schema.graphql", "# MARKER_A\ntype Query { order: Order }");
    zip.file("orders.graphql", "# COMPANION_A\ntype Order { id: ID! }");
    const raw = new Uint8Array(await zip.generateAsync({ type: "uint8array", compression: "STORE" }));
    const needle = new TextEncoder().encode(marker);
    let offset = -1;
    for (let i = 0; i <= raw.length - needle.length; i++) {
      if (needle.every((byte, idx) => raw[i + idx] === byte)) {
        offset = i;
        break;
      }
    }
    expect(offset).toBeGreaterThan(-1);
    raw[offset + needle.length - 1] = "B".charCodeAt(0);

    const service = seedServiceDocument({ id: systemId });
    const before = workspaceTree();
    const files = [{
      name: "corrupted.zip",
      type: "application/zip",
      lastModified: 0,
      size: raw.byteLength,
      content: raw.buffer.slice(raw.byteOffset, raw.byteOffset + raw.byteLength),
    }];
    const result = await postImportGroup(service, { systemId, name: "orders", files });
    expect(result.errorMessage).toBe(
      'ZIP archive "corrupted.zip" is incomplete or damaged. Download it again or create a new ZIP and retry.',
    );
    expect(workspaceTree()).toEqual(before);
  });
});
