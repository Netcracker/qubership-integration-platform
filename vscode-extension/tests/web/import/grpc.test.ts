import * as path from "path";
import JSZip = require("jszip");
import type { ExtensionContext } from "vscode";
import * as yaml from "yaml";
import { workspaceTree } from "../../fake-vscode";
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
import { getOperationInfo } from "../../../src/web/response/serviceApiRead";
import { getApiResponse } from "../../../src/web/response/apiRouter";

// The seeded service and the frozen prefix are this protocol's own: the goldens are imported
// into one catalog in parallel at level 3, so a shared source or environment id would collide.
const SERVICE_ID = "67c00000-0000-4000-8000-000000000000";
const ID_PREFIX = "67c09ec0";

const GROUP_NAME = "orders";
const GROUP_ID = `${SERVICE_ID}-${GROUP_NAME}`;
const SPECIFICATION_ID = `${GROUP_ID}-1.0.0`;
const SERVICE_DIR = `services/${SERVICE_ID}`;

const GOLDEN_DIR = path.join(__dirname, "../../../src/web/test/golden/import/grpc");

const PROTO = "orders.proto";

function protoWithMissingImport(qualifier = ""): string {
  return `
    syntax = "proto3";
    import ${qualifier}"absent.proto";
    message Order { string id = 1; }
    service Orders { rpc Read(Order) returns (Order); }
  `;
}

describe("the gRPC import", () => {
  let frozen: FrozenIds;

  beforeEach(() => {
    frozen = resetImportWorkspace(ID_PREFIX);
  });

  afterEach(() => {
    frozen.restore();
  });

  test("rejects a missing required dependency even when the RPC uses local messages", async () => {
    const serviceFile = seedServiceDocument({ id: SERVICE_ID });
    const result = await postImportGroup(serviceFile, {
      systemId: SERVICE_ID,
      name: GROUP_NAME,
      files: [serializedFile(PROTO, protoWithMissingImport())],
    });

    expect(result.warningMessage).toContain('Missing Protobuf source "absent.proto" imported by "orders.proto"');
    expect(workspaceTree()[`${SERVICE_DIR}/${SPECIFICATION_ID}.api.cip.yaml`]).toBeUndefined();
  });

  test("imports a local RPC with a missing unused weak dependency", async () => {
    const serviceFile = seedServiceDocument({ id: SERVICE_ID });
    const result = await postImportGroup(serviceFile, {
      systemId: SERVICE_ID,
      name: GROUP_NAME,
      files: [serializedFile(PROTO, protoWithMissingImport("weak "))],
    });

    expect(result.warningMessage).toBeUndefined();
    expect(errorMessagesShown()).toEqual([]);
    const api = yaml.parse(workspaceTree()[`${SERVICE_DIR}/${SPECIFICATION_ID}.api.cip.yaml`]);
    expect(api.content.operations).toEqual([
      expect.objectContaining({ type: "protobuf", service: "Orders", rpcMethod: "Read" }),
    ]);
  });

  test("writes the golden tree for a proto file", async () => {
    const serviceFileUri = seedServiceDocument({ id: SERVICE_ID });

    const result = await getApiResponse(
      {
        type: "importSpecificationGroup",
        payload: {
          systemId: SERVICE_ID,
          name: GROUP_NAME,
          files: [fixtureFile(PROTO)],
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
    // A fully successful import shows the user nothing. This path logs a swallowed parse failure on
    // the way to the fallback environment, so a regression that promotes it to a dialog changes no
    // byte on disk.
    expect(errorMessagesShown()).toEqual([]);

    // The written documents, read ahead of the byte comparison: a changed operation or a lost
    // environment then fails by name rather than inside a whole-tree diff. The streaming flag only
    // the `x-grpc` extension carries is the second structural assertion.
    const tree = workspaceTree();
    const specification = yaml.parse(
      tree[`${SERVICE_DIR}/${SPECIFICATION_ID}.api.cip.yaml`],
    );
    expect(
      specification.content.operations.map((operation: any) => [operation.name, operation.rpcMethod]),
    ).toEqual([
      ["OrderService.CreateOrder", "CreateOrder"],
      ["OrderService.ListOrders", "ListOrders"],
    ]);
    const infos = await Promise.all(specification.content.operations.map(
      (operation: any) => getOperationInfo(serviceFileUri, operation.id),
    ));
    expect(infos.map((info) => info.specification)).toMatchObject([
      { "x-grpc": { responseStream: false } },
      { "x-grpc": { responseStream: true } },
    ]);

    // The environment the gRPC fallback created, which no other protocol in this plan produces
    // from a missing address.
    const service = yaml.parse(tree[`${SERVICE_DIR}/${SERVICE_ID}.service.cip.yaml`]);
    expect(service.content.environments).toHaveLength(1);
    expect(service.content.environments[0].address).toBe("grpc://localhost:50051");
    expect(service.content.activeEnvironmentId).toBe(service.content.environments[0].id);

    const golden = goldenTree(GOLDEN_DIR);
    expect(tree).toEqual(expectedServiceTree(SERVICE_DIR, golden));

    // The source file is copied through `file.text()` and re-encoded, so the golden copy of it has
    // to equal the fixture: a transformation on the way would otherwise be frozen into the golden
    // and never noticed.
    expect(golden[`resources/source-${SPECIFICATION_ID}/${PROTO}`]).toBe(fixtureText(PROTO));

    expect(frozen.issued).toHaveLength(3);
  });

  test.each([true, false])("imports a set of proto files as one API (dependency first: %s)", async (dependencyFirst) => {
    const serviceFile = seedServiceDocument({ id: SERVICE_ID });
    const dependency = serializedFile("messages-v9.0.0.proto", `
      syntax = "proto3";
      package payments;
      message Payment { string id = 1; }
    `);
    const rpc = serializedFile("payments-v2.3.4.proto", `
      syntax = "proto3";
      package payments;
      import "messages-v9.0.0.proto";
      service PaymentService { rpc Pay (Payment) returns (Payment); }
    `);
    const files = dependencyFirst ? [dependency, rpc] : [rpc, dependency];

    const result = await postImportGroup(serviceFile, { name: GROUP_NAME, systemId: SERVICE_ID, files });

    expect(result.warningMessage).toBeUndefined();
    expect(errorMessagesShown()).toEqual([]);
    const tree = workspaceTree();
    const apiId = `${GROUP_ID}-2.3.4`;
    expect(Object.keys(tree).filter((file) => file.endsWith(".api.cip.yaml"))).toEqual([
      `${SERVICE_DIR}/${apiId}.api.cip.yaml`,
    ]);
    const { content } = yaml.parse(tree[`${SERVICE_DIR}/${apiId}.api.cip.yaml`]);
    expect(content.specifications).toEqual(expect.arrayContaining([
      expect.objectContaining({ name: dependency.name, isRoot: false }),
      expect.objectContaining({ name: rpc.name, isRoot: true }),
    ]));
    const [operation] = content.operations;
    await expect(getOperationInfo(serviceFile, operation.id)).resolves.toMatchObject({
      requestSchema: {
        "application/json": {
          $ref: "#/definitions/payments.Payment",
          definitions: { "payments.Payment": { properties: { id: { type: "string" } } } },
        },
      },
    });
  });

  test("imports independent versions with the same protobuf types", async () => {
    const serviceFile = seedServiceDocument({ id: SERVICE_ID });
    const dependency = serializedFile("messages.proto", `
      syntax = "proto3";
      package orders;
      message Request { string id = 1; }
    `);
    const proto = (version: string, property: string) => serializedFile(`orders-v${version}.proto`, `
      syntax = "proto3";
      package orders;
      import "messages.proto";
      message Result { string ${property} = 1; }
      service Orders { rpc Read (Request) returns (Result); }
    `);

    const first = proto("1.0.0", "original");
    const second = proto("2.0.0", "revised");
    const result = await postImportGroup(serviceFile, {
      name: GROUP_NAME, systemId: SERVICE_ID, files: [dependency, second, first],
    });
    expect(result.warningMessage).toBeUndefined();
    expect(errorMessagesShown()).toEqual([]);

    const tree = workspaceTree();
    for (const [version, source, property] of [
      ["1.0.0", first, "original"],
      ["2.0.0", second, "revised"],
    ] as const) {
      const { content } = yaml.parse(tree[`${SERVICE_DIR}/${GROUP_ID}-${version}.api.cip.yaml`]);
      expect(content.specifications).toMatchObject([
        { name: dependency.name, isRoot: false },
        { name: source.name, isRoot: true },
      ]);
      const [operation] = content.operations;
      await expect(getOperationInfo(serviceFile, operation.id)).resolves.toMatchObject({
        responseSchemas: {
          "200": { "application/json": {
            definitions: { "orders.Result": { properties: { [property]: { type: "string" } } } },
          } },
        },
      });
    }
  });

  test("keeps RPC IDs distinct for services with the same name", async () => {
    const serviceFile = seedServiceDocument({ id: SERVICE_ID });
    const proto = (name: string) => serializedFile(`${name}-v1.0.0.proto`, `
      syntax = "proto3";
      package ${name};
      message Request {}
      service Orders { rpc Read (Request) returns (Request); }
    `);

    const result = await postImportGroup(serviceFile, {
      name: GROUP_NAME, systemId: SERVICE_ID, files: [proto("sales"), proto("shipping")],
    });

    expect(result.warningMessage).toBeUndefined();
    expect(errorMessagesShown()).toEqual([]);
    const { content } = yaml.parse(workspaceTree()[`${SERVICE_DIR}/${SPECIFICATION_ID}.api.cip.yaml`]);
    const firstId = `${SPECIFICATION_ID}-Orders.Read`;
    expect(content.operations).toMatchObject([
      { id: firstId, package: "sales" },
      { id: `${firstId}-1`, package: "shipping" },
    ]);
    await expect(getOperationInfo(serviceFile, `${firstId}-1`)).resolves.toMatchObject({
      specification: { "x-grpc": { servicePath: "shipping.Orders" } },
    });
  });

  test("reads the Java package from each proto file", async () => {
    const serviceFile = seedServiceDocument({ id: SERVICE_ID });
    const archive = serializedFile("archive-v1.0.0.proto", `
      syntax = "proto3";
      package orders;
      option java_package = 'example.archive';
      message ArchivedOrder {}
      service Archive { rpc Read (ArchivedOrder) returns (ArchivedOrder); }
    `);
    const live = serializedFile("live-v1.0.0.proto", `
      syntax = "proto3";
      package orders;
      message CurrentOrder {}
      service Live { rpc Read (CurrentOrder) returns (CurrentOrder); }
    `);

    const result = await postImportGroup(serviceFile, {
      name: GROUP_NAME, systemId: SERVICE_ID, files: [archive, live],
    });

    expect(result.warningMessage).toBeUndefined();
    expect(errorMessagesShown()).toEqual([]);
    const { content } = yaml.parse(workspaceTree()[`${SERVICE_DIR}/${SPECIFICATION_ID}.api.cip.yaml`]);
    expect(content.operations).toMatchObject([
      { service: "Archive", package: "orders", javaPackage: "example.archive" },
      { service: "Live", package: "orders", javaPackage: "orders" },
    ]);
  });

  describe("loose unversioned and explicit 1.0.0 proto files", () => {
    const commonSource = `
      syntax = "proto3";
      package common;
      message Money { string currency = 1; }
    `;
    const paymentsSource = `
      syntax = "proto3";
      package billing;
      import "common.proto";
      service Payments { rpc Pay (common.Money) returns (common.Money); }
    `;
    const refundsSource = `
      syntax = "proto3";
      package bills;
      import "common.proto";
      service Refunds { rpc Refund (common.Money) returns (common.Money); }
    `;

    test.each([
      ["unversioned sorts first", "aaa.proto", "zzz-v1.0.0.proto"],
      ["explicit sorts first", "zzz.proto", "aaa-v1.0.0.proto"],
    ])("separates unversioned and explicit 1.0.0 roots in an empty group (%s)", async (_label, unversionedName, explicitName) => {
      const serviceFile = seedServiceDocument({ id: SERVICE_ID });
      const result = await postImportGroup(serviceFile, {
        name: GROUP_NAME,
        systemId: SERVICE_ID,
        files: [
          serializedFile("common.proto", commonSource),
          serializedFile(unversionedName, paymentsSource),
          serializedFile(explicitName, refundsSource),
        ],
      });

      expect(result.warningMessage).toBeUndefined();
      expect(errorMessagesShown()).toEqual([]);
      const tree = workspaceTree();
      const apiFiles = Object.keys(tree).filter((file) => file.endsWith(".api.cip.yaml")).sort();
      expect(apiFiles).toEqual([
        `${SERVICE_DIR}/${GROUP_ID}-1.0.0.api.cip.yaml`,
        `${SERVICE_DIR}/${GROUP_ID}-2.0.0.api.cip.yaml`,
      ]);

      const explicitApi = yaml.parse(tree[`${SERVICE_DIR}/${GROUP_ID}-1.0.0.api.cip.yaml`]);
      const autoApi = yaml.parse(tree[`${SERVICE_DIR}/${GROUP_ID}-2.0.0.api.cip.yaml`]);
      expect(explicitApi.content.operations).toEqual([
        expect.objectContaining({ service: "Refunds", rpcMethod: "Refund" }),
      ]);
      expect(explicitApi.content.specifications.map((s: any) => s.name).sort()).toEqual(
        ["common.proto", explicitName].sort(),
      );
      expect(autoApi.content.operations).toEqual([
        expect.objectContaining({ service: "Payments", rpcMethod: "Pay" }),
      ]);
      expect(autoApi.content.specifications.map((s: any) => s.name).sort()).toEqual(
        ["common.proto", unversionedName].sort(),
      );
    });

    test.each([
      ["unversioned sorts first", "aaa.proto", "zzz-v1.0.0.proto"],
      ["explicit sorts first", "zzz.proto", "aaa-v1.0.0.proto"],
    ])("separates unversioned and explicit 1.0.0 roots in a group that already has 0.9.0 (%s)", async (_label, unversionedName, explicitName) => {
      const serviceFile = seedServiceDocument({ id: SERVICE_ID });
      const seedResult = await postImportGroup(serviceFile, {
        name: GROUP_NAME,
        systemId: SERVICE_ID,
        files: [
          serializedFile("seed-v0.9.0.proto", `
            syntax = "proto3";
            package seed;
            message Empty {}
            service Seed { rpc Ping (Empty) returns (Empty); }
          `),
        ],
      });
      expect(seedResult.warningMessage).toBeUndefined();

      const addResult = await getApiResponse(
        {
          type: "importSpecification",
          payload: {
            specificationGroupId: GROUP_ID,
            systemId: SERVICE_ID,
            files: [
              serializedFile("common.proto", commonSource),
              serializedFile(unversionedName, paymentsSource),
              serializedFile(explicitName, refundsSource),
            ],
          },
        } as any,
        serviceFile,
        {} as ExtensionContext,
      );
      expect(addResult.warningMessage).toBeUndefined();
      expect(errorMessagesShown()).toEqual([]);

      const tree = workspaceTree();
      const apiFiles = Object.keys(tree).filter((file) => file.endsWith(".api.cip.yaml")).sort();
      expect(apiFiles).toEqual([
        `${SERVICE_DIR}/${GROUP_ID}-0.9.0.api.cip.yaml`,
        `${SERVICE_DIR}/${GROUP_ID}-1.0.0.api.cip.yaml`,
        `${SERVICE_DIR}/${GROUP_ID}-3.0.0.api.cip.yaml`,
      ]);

      const explicitApi = yaml.parse(tree[`${SERVICE_DIR}/${GROUP_ID}-1.0.0.api.cip.yaml`]);
      const autoApi = yaml.parse(tree[`${SERVICE_DIR}/${GROUP_ID}-3.0.0.api.cip.yaml`]);
      expect(explicitApi.content.operations).toEqual([
        expect.objectContaining({ service: "Refunds", rpcMethod: "Refund" }),
      ]);
      expect(autoApi.content.operations).toEqual([
        expect.objectContaining({ service: "Payments", rpcMethod: "Pay" }),
      ]);
    });

    test("keeps a Protobuf ZIP archive as one API version", async () => {
      const serviceFile = seedServiceDocument({ id: SERVICE_ID });
      const zip = new JSZip();
      zip.file("common.proto", commonSource);
      zip.file("aaa.proto", paymentsSource);
      zip.file("zzz-v1.0.0.proto", refundsSource);
      const content = await zip.generateAsync({ type: "arraybuffer", compression: "DEFLATE" });

      const result = await postImportGroup(serviceFile, {
        name: GROUP_NAME,
        systemId: SERVICE_ID,
        files: [{ name: "billing.zip", type: "application/zip", lastModified: 0, size: content.byteLength, content }],
      });

      expect(result.warningMessage).toBeUndefined();
      expect(errorMessagesShown()).toEqual([]);
      const tree = workspaceTree();
      const apiFiles = Object.keys(tree).filter((file) => file.endsWith(".api.cip.yaml"));
      expect(apiFiles).toEqual([`${SERVICE_DIR}/${GROUP_ID}-1.0.0.api.cip.yaml`]);
      const api = yaml.parse(tree[apiFiles[0]]);
      expect(api.content.operations.map((op: any) => op.rpcMethod).sort()).toEqual(["Pay", "Refund"]);
    });
  });

});
