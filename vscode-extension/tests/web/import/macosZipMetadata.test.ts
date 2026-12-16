const JSZip: typeof import("jszip") = require("jszip");
import { workspaceTree } from "../../fake-vscode";
import { postImportGroup, resetImportWorkspace } from "../../helpers/importHarness";
import { seedServiceDocument } from "../../helpers/seedServiceDocument";

const id = "39dc0000-0000-4000-8000-000000000000";
const specifications = [
  ["orders.graphql", "type Query { status: String }\n"],
  ["orders.proto", 'syntax = "proto3"; package example; service Orders { rpc Status(Request) returns (Response); } message Request {} message Response {}'],
];

function appleDoubleFinderInfo(): Buffer {
  const bytes = Buffer.alloc(70);
  bytes.writeUInt32BE(0x00051607, 0);
  bytes.writeUInt32BE(0x00020000, 4);
  bytes.write("Mac OS X", 8);
  bytes.writeUInt16BE(1, 24);
  bytes.writeUInt32BE(9, 26);
  bytes.writeUInt32BE(38, 30);
  bytes.writeUInt32BE(32, 34);
  return bytes;
}

test.each(specifications.flatMap(([filename, contents]) => [
  ["plain", undefined],
  ["macOS metadata folder", `__MACOSX/._${filename}`],
  ["metadata next to the source", `._${filename}`],
].map(([layout, sidecar]) => [filename, layout, contents, sidecar] as const)))(
  "imports %s from a ZIP with %s",
  async (filename, _layout, contents, sidecar) => {
    const frozen = resetImportWorkspace("ec12f60b");
    try {
      const service = seedServiceDocument({ id });
      const archive = new JSZip();
      archive.file(filename, contents);
      if (sidecar) archive.file(sidecar, appleDoubleFinderInfo());
      const bytes = await archive.generateAsync({ type: "uint8array" });
      const result = await postImportGroup(service, {
        systemId: id,
        name: "Orders",
        files: [{ name: "orders.zip", lastModified: 0, size: bytes.length, type: "application/zip", content: Uint8Array.from(bytes).buffer }],
      });
      expect(result.errorMessage).toBeUndefined();
      const files = Object.entries(workspaceTree());
      expect(files.find(([path]) => path.endsWith(`/${filename}`))?.[1]).toBe(contents);
      expect(files.some(([path]) => path.includes(`._${filename}`))).toBe(false);
    } finally {
      frozen.restore();
    }
  },
);
