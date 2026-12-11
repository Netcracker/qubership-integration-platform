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

  it("names the RPC file when its response type cannot be resolved", async () => {
    await expect(ProtoSpecificationParser.parseProtoContent(
      protoWithImport('import "common.proto";').replace("returns (ReadResponse)", "returns (MissingResponse)"),
      "billing.proto",
      [{ path: "common.proto", text: 'syntax = "proto3"; message Other {}' }],
    )).rejects.toThrow(/RPC "billing\.Orders\.Read" in "billing\.proto".*MissingResponse/);
  });

  it("names the companion file when a field type cannot be resolved", async () => {
    await expect(ProtoSpecificationParser.parseProtoContent(
      protoWithImport('import "types.proto";'),
      "billing.proto",
      [{ path: "types.proto", text: 'syntax = "proto3"; package billing; message Order { MissingType value = 1; }' }],
    )).rejects.toThrow(/field "billing\.Order\.value" in "types\.proto".*MissingType/);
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

  it("retains per-file package and java_package across multi-file services and scales linearly with companion count", async () => {
    const fileA = `syntax = "proto3";
package billing;
option java_package = "com.example.billing.orders";
message ReqA { string id = 1; }
message ResA { string ok = 1; }
service OrderService {
  rpc GetOrder(ReqA) returns (ResA);
}`;
    const fileB = `syntax = "proto3";
package billing;
option java_package = "com.example.billing.payments";
message ReqB { string id = 1; }
message ResB { string ok = 1; }
service PaymentService {
  rpc Pay(ReqB) returns (ResB);
}`;
    const multi = await ProtoSpecificationParser.parseProtoContent(fileA, "orders.proto", [
      { path: "payments.proto", text: fileB },
    ]);
    const byName = new Map(multi.services.map((s) => [s.name, s]));
    expect(byName.get("OrderService")?.packageName).toBe("billing");
    expect(byName.get("OrderService")?.javaPackage).toBe("com.example.billing.orders");
    expect(byName.get("PaymentService")?.packageName).toBe("billing");
    expect(byName.get("PaymentService")?.javaPackage).toBe("com.example.billing.payments");

    const originalCollect = (ProtoSpecificationParser as any).collectServices.bind(
      ProtoSpecificationParser,
    );
    const sizesAtCallTime: number[] = [];
    const collectSpy = jest
      .spyOn(ProtoSpecificationParser as any, "collectServices")
      .mockImplementation((arg: any) => {
        const pkg = arg.lookup("billing");
        sizesAtCallTime.push(Object.keys(pkg?.nested ?? {}).length);
        return originalCollect(arg);
      });
    try {
      const companions = Array.from({ length: 100 }, (_, i) => ({
        path: `types/msg_${i}.proto`,
        text: `syntax = "proto3"; package billing; message Msg${i} { string v = 1; }`,
      }));
      const rootProto = `syntax = "proto3";
package billing;
option java_package = "com.example.billing.root";
service RootService {
  rpc Ping(Msg0) returns (Msg99);
}`;
      const parsed = await ProtoSpecificationParser.parseProtoContent(
        rootProto,
        "root.proto",
        companions,
      );
      expect(parsed.services).toHaveLength(1);
      expect(parsed.services[0].javaPackage).toBe("com.example.billing.root");
      expect(parsed.services[0].methods[0].requestType).toBe("billing.Msg0");
      expect(parsed.services[0].methods[0].responseType).toBe("billing.Msg99");
      // Each file is scanned in isolation (101 files -> 101 single-declaration fileRoots).
      expect(sizesAtCallTime).toHaveLength(101);
      expect(Math.max(...sizesAtCallTime)).toBe(1);
    } finally {
      collectSpy.mockRestore();
    }
  });

  it("reports filename and line number when describeSource encounters a syntax error (F360)", () => {
    const invalid = `syntax = "proto3";\nmessage Event {\n  string id = ;\n}`;
    expect(() => ProtoSpecificationParser.describeSource(invalid, "events.proto")).toThrow(
      /events\.proto.*line 3/i,
    );
  });
});
