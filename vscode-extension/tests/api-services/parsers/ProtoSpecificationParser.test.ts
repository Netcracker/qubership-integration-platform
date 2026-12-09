import { ProtoSpecificationParser } from "../../../src/web/api-services/parsers/ProtoSpecificationParser";

function protoWithImport(importLine: string): string {
  return `syntax = "proto3";
package billing;
${importLine}
message ReadRequest { string id = 1; }
message ReadResponse { string name = 1; }
service Orders {
  rpc Read(ReadRequest) returns (ReadResponse);
}`;
}

describe("ProtoSpecificationParser", () => {
  it.each([
    ["regular import", 'import "common.proto";'],
    ["public import", 'import public "common.proto";'],
  ])("preserves one-argument parsing for an unused %s when RPC types are local", async (_label, importLine) => {
    const baseline = await ProtoSpecificationParser.parseProtoContent(protoWithImport(""));
    const withUnusedImport = await ProtoSpecificationParser.parseProtoContent(protoWithImport(importLine));

    const baselineOps = ProtoSpecificationParser.createOperationsFromProto(baseline, "billing");
    const importOps = ProtoSpecificationParser.createOperationsFromProto(withUnusedImport, "billing");

    expect(importOps).toEqual(baselineOps);
    expect(importOps.map(({ id }) => id)).toEqual(["billing-Orders.Read"]);
  });

  it("still rejects an unresolved RPC type on one-argument parsing", async () => {
    const source = `syntax = "proto3";
package billing;
import "common.proto";
message ReadResponse { string name = 1; }
service Orders {
  rpc Read(common.MissingRequest) returns (ReadResponse);
}`;
    await expect(ProtoSpecificationParser.parseProtoContent(source)).rejects.toThrow();
  });

  it("rejects missing imports when requireImports is enabled", async () => {
    await expect(
      ProtoSpecificationParser.parseProtoContent(
        protoWithImport('import "common.proto";'),
        "orders.proto",
        [],
        { requireImports: true },
      ),
    ).rejects.toThrow('Missing Protobuf source "common.proto" imported by "orders.proto"');
  });
});
