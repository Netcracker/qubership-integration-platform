import * as path from "path";
import type { ExtensionContext } from "vscode";
import * as yaml from "yaml";
import { setApiFormat, workspaceTree } from "../../fake-vscode";
import type { FrozenIds } from "../../helpers/freezeSourceIds";
import {
  errorMessagesShown,
  expectedServiceTree,
  fixtureFile,
  fixtureText,
  goldenTree,
  postImportGroup,
  resetImportWorkspace,
  serializedFile,
} from "../../helpers/importHarness";
import { seedServiceDocument } from "../../helpers/seedServiceDocument";
import { getApiResponse } from "../../../src/web/response/apiRouter";
import { getOperationInfo } from "../../../src/web/response/serviceApiRead";

// The seeded service and the frozen prefix are this protocol's own: the goldens are imported
// into one catalog in parallel at level 3, so a shared source or environment id would collide.
const SERVICE_ID = "50a90000-0000-4000-8000-000000000000";
const ID_PREFIX = "50a9da7a";

const GROUP_NAME = "orders";
const GROUP_ID = `${SERVICE_ID}-${GROUP_NAME}`;
const SPECIFICATION_ID = `${GROUP_ID}-1.0.0`;
const SERVICE_DIR = `services/${SERVICE_ID}`;

const GOLDEN_DIR = path.join(__dirname, "../../../src/web/test/golden/import/soap");

const WSDL = "orders.wsdl";
const XSD = "orders-types.xsd";

describe("the SOAP import", () => {
  let frozen: FrozenIds;

  beforeEach(() => {
    frozen = resetImportWorkspace(ID_PREFIX);
  });

  afterEach(() => {
    frozen.restore();
  });

  test.each([
    { dependencyFirst: false, mainPath: WSDL, dependencyPath: "orders-contract.wsdl" },
    { dependencyFirst: true, mainPath: WSDL, dependencyPath: "orders-contract.wsdl" },
    { dependencyFirst: false, mainPath: WSDL, dependencyPath: "orders-contract.xml" },
    { dependencyFirst: true, mainPath: "orders.xml", dependencyPath: "orders-contract.wsdl" },
  ])("imports $mainPath with $dependencyPath as one version (dependency first: $dependencyFirst)", async ({ dependencyFirst, mainPath, dependencyPath }) => {
    const service = seedServiceDocument({ id: SERVICE_ID });
    const original = fixtureText(WSDL);
    const bindingStart = original.indexOf("  <wsdl:binding");
    const definitionsEnd = original.indexOf(">", original.indexOf("<wsdl:definitions")) + 1;
    const entryPoint = original.slice(0, definitionsEnd)
      + `\n  <wsdl:import namespace="http://orders.qip.test/" location="./${dependencyPath}"/>\n`
      + original.slice(bindingStart);
    const contract = original.slice(0, bindingStart) + "</wsdl:definitions>\n";
    const main = serializedFile(mainPath, entryPoint, "text/xml");
    const dependency = serializedFile(dependencyPath, contract, "text/xml");

    const result = await postImportGroup(service, {
      systemId: SERVICE_ID,
      name: GROUP_NAME,
      files: [...(dependencyFirst ? [dependency, main] : [main, dependency]), fixtureFile(XSD, "text/xml")],
    });

    expect(result).toEqual({
      id: `${ID_PREFIX}-0000-4000-8000-000000000001`,
      specificationGroupId: GROUP_ID,
      done: true,
    });
    expect(errorMessagesShown()).toEqual([]);
    const tree = workspaceTree();
    const savedService = yaml.parse(tree[`${SERVICE_DIR}/${SERVICE_ID}.service.cip.yaml`]);
    expect(savedService.content.environments).toEqual([
      expect.objectContaining({ address: "http://orders.qip.test:8080/orders" }),
    ]);
    const group = yaml.parse(tree[`${SERVICE_DIR}/${GROUP_ID}.api-group.cip.yaml`]);
    expect(group.content.apis).toEqual([SPECIFICATION_ID]);
    const api = yaml.parse(tree[`${SERVICE_DIR}/${SPECIFICATION_ID}.api.cip.yaml`]);
    expect(api.content.operations.map(({ name }: { name: string }) => name)).toEqual(["createOrder", "getOrder"]);
    const resources = `source-${SPECIFICATION_ID}`;
    expect(api.content.specifications).toEqual(expect.arrayContaining([
      expect.objectContaining({ filePath: `${resources}/${mainPath}`, isRoot: true }),
      expect.objectContaining({ filePath: `${resources}/${dependencyPath}`, isRoot: false }),
    ]));
    expect(tree[`${SERVICE_DIR}/resources/${resources}/${dependencyPath}`]).toBe(contract);
    const info = await getOperationInfo(service, api.content.operations[0].id);
    expect(info).toMatchObject({
      specification: { protocol: "SOAP", binding: "OrdersBinding" },
      requestSchema: {
        "application/xml": {
          properties: { createOrderRequest: expect.any(Object) },
        },
      },
      responseSchemas: {
        "200": {
          "application/xml": {
            properties: { createOrderResponse: expect.any(Object) },
          },
        },
      },
    });
  });

  test.each(["import", "schema"])("reopens a loose WSDL with XML Base on the %s", async (tag) => {
    const service = seedServiceDocument({ id: SERVICE_ID });
    const main = fixtureText(WSDL).replace(`<xsd:${tag} `, `<xsd:${tag} xml:base="types/" `);

    const result = await postImportGroup(service, {
      systemId: SERVICE_ID,
      name: GROUP_NAME,
      files: [serializedFile(WSDL, main, "text/xml"), fixtureFile(XSD, "text/xml")],
    });

    expect(result).toMatchObject({ done: true });
    expect(errorMessagesShown()).toEqual([]);
    const api = yaml.parse(workspaceTree()[`${SERVICE_DIR}/${SPECIFICATION_ID}.api.cip.yaml`]);
    const info = await getOperationInfo(service, api.content.operations[0].id);
    expect(info.requestSchema).toMatchObject({
      "application/xml": { properties: { createOrderRequest: expect.any(Object) } },
    });
  });

  test.each(["SOAP", "HTTP"] as const)("imports the %s binding alongside a vendor binding", async (protocol) => {
    const service = seedServiceDocument({ id: SERVICE_ID });
    const original = fixtureText(WSDL);
    const binding = original.match(/<wsdl:binding [\s\S]+?<\/wsdl:binding>/)![0];
    const vendor = binding.replace("OrdersBinding", "VendorBinding")
      .replace(/<soap:binding[^>]*\/>/, '<vendor:binding xmlns:vendor="urn:vendor:transport"/>');
    const supported = protocol === "SOAP" ? binding
      : binding.replace(/<soap:binding[^>]*\/>/, '<http:binding xmlns:http="http://schemas.xmlsoap.org/wsdl/http/" verb="POST"/>');
    const source = original.replace(binding, supported + "\n" + vendor);

    const result = await postImportGroup(service, {
      systemId: SERVICE_ID,
      name: GROUP_NAME,
      files: [serializedFile(WSDL, source, "text/xml"), fixtureFile(XSD, "text/xml")],
    });

    expect(result.errorMessage).toBeUndefined();
    const api = yaml.parse(workspaceTree()[`${SERVICE_DIR}/${SPECIFICATION_ID}.api.cip.yaml`]);
    expect(api.content.operations).toEqual([
      expect.objectContaining({ name: "createOrder", protocol, binding: "OrdersBinding" }),
      expect.objectContaining({ name: "getOrder", protocol, binding: "OrdersBinding" }),
    ]);
  });

  test.each(["api", "legacy"])("preserves both bindings of the same operation in %s format", async (format) => {
    setApiFormat(format);
    const service = seedServiceDocument({ id: SERVICE_ID });
    const original = fixtureText(WSDL);
    const portType = original.match(/<wsdl:portType [\s\S]+?<\/wsdl:portType>/)![0];
    const binding = original.match(/<wsdl:binding [\s\S]+?<\/wsdl:binding>/)![0];
    const port = original.match(/<wsdl:port [\s\S]+?<\/wsdl:port>/)![0];
    const otherPort = portType.replace("OrdersPortType", "OtherPortType");
    const secondContract = format === "legacy" ? otherPort
      : otherPort.replace('message="tns:createOrderRequest"', 'message="tns:getOrderRequest"');
    const source = original
      .replace(portType, portType + "\n" + secondContract)
      .replace(binding, binding + "\n" + binding.replace("OrdersBinding", "OtherBinding")
        .replace("OrdersPortType", "OtherPortType"))
      .replace(port, port + "\n" + port.replace("OrdersPort", "OtherPort")
        .replace("OrdersBinding", "OtherBinding"));

    const result = await postImportGroup(service, {
      systemId: SERVICE_ID,
      name: GROUP_NAME,
      files: [serializedFile(WSDL, source, "text/xml"), fixtureFile(XSD, "text/xml")],
    });

    expect(result.warningMessage).toBeUndefined();
    expect(errorMessagesShown()).toEqual([]);
    const suffix = format === "legacy" ? "specification" : "api";
    const api = yaml.parse(workspaceTree()[`${SERVICE_DIR}/${SPECIFICATION_ID}.${suffix}.cip.yaml`]);
    const first = `${SPECIFICATION_ID}-createOrder`;
    const second = first + "-1";
    const operations = api.content.operations.filter(({ name }: { name: string }) => name === "createOrder");
    if (format === "legacy") {
      expect(operations).toMatchObject([
        { id: first, specification: { operationId: "createOrder", protocol: "SOAP", binding: "OrdersBinding" } },
        { id: second, specification: { operationId: "createOrder", protocol: "SOAP", binding: "OtherBinding" } },
      ]);
      expect(operations[0].requestSchema).toEqual(operations[1].requestSchema);
      return;
    }
    expect(operations).toMatchObject([
      { id: first, binding: "OrdersBinding" },
      { id: second, binding: "OtherBinding" },
    ]);
    for (const [id, binding, request] of [
      [first, "OrdersBinding", "createOrderRequest"],
      [second, "OtherBinding", "getOrderRequest"],
    ]) {
      await expect(getOperationInfo(service, id)).resolves.toMatchObject({
        specification: { protocol: "SOAP", binding },
        requestSchema: { "application/xml": { properties: { [request]: expect.any(Object) } } },
      });
    }
  });

  test("writes the golden tree for a WSDL and its schema", async () => {
    const serviceFileUri = seedServiceDocument({ id: SERVICE_ID });

    const result = await getApiResponse(
      {
        type: "importSpecificationGroup",
        payload: {
          systemId: SERVICE_ID,
          name: GROUP_NAME,
          files: [fixtureFile(WSDL, "text/xml"), fixtureFile(XSD, "text/xml")],
        },
      } as any,
      serviceFileUri,
      {} as ExtensionContext,
    );

    expect(result).toEqual({
      id: `${ID_PREFIX}-0000-4000-8000-000000000001`,
      specificationGroupId: GROUP_ID,
      done: true,
    });
    // A fully successful import shows the user nothing. The dependency resolution logs a failure it
    // swallows, so a regression that promotes one to a dialog changes no byte on disk.
    expect(errorMessagesShown()).toEqual([]);

    // The written document, read ahead of the byte comparison: a changed operation then fails here,
    // naming the operation, rather than inside a two-file diff.
    const tree = workspaceTree();
    const specification = yaml.parse(
      tree[`${SERVICE_DIR}/${SPECIFICATION_ID}.api.cip.yaml`],
    );
    expect(
      specification.content.operations.map((operation: any) => [operation.name, operation.type]),
    ).toEqual([
      ["createOrder", "wsdl"],
      ["getOrder", "wsdl"],
    ]);

    const golden = goldenTree(GOLDEN_DIR);
    expect(tree).toEqual(expectedServiceTree(SERVICE_DIR, golden));

    // The two source files are copied through `file.text()` and re-encoded, so the golden copies
    // of them have to equal the fixtures: a transformation on the way would otherwise be frozen
    // into the golden and never noticed.
    expect(golden[`resources/source-${SPECIFICATION_ID}/${WSDL}`]).toBe(fixtureText(WSDL));
    expect(golden[`resources/source-${SPECIFICATION_ID}/${XSD}`]).toBe(fixtureText(XSD));

    expect(frozen.issued).toHaveLength(4);
  });
});
