import { Uri } from "vscode";
import * as vscode from "vscode";
import { deleteSpecificationGroup } from "../../../src/web/response/serviceApiModify";
import { fileApi } from "../../../src/web/response/file/fileApiProvider";
import { ContentParser } from "../../../src/web/api-services/parsers/ContentParser";
import * as serviceApiRead from "../../../src/web/response/serviceApiRead";

jest.mock("../../../src/web/response/file/fileApiProvider", () => ({
  getFileByteReader: () => jest.fn().mockResolvedValue(new Uint8Array()),
  getAtomicFileWriter: () => undefined,
  fileApi: {
    parseFile: (...args: unknown[]) => (require("../../../src/web/api-services/parsers/ContentParser").ContentParser.parseContentFromFile as jest.Mock)(...args),
    getSpecificationGroupFiles: jest.fn(),
    getSpecificationFiles: jest.fn(),
    findFiles: jest.fn().mockResolvedValue([]),
    deleteFile: jest.fn(),
    readFileBytes: jest.fn().mockResolvedValue(new Uint8Array()),
    writeFile: jest.fn(),
  },
}));

jest.mock("../../../src/web/response/file", () => ({
  fileApi: {
    getSpecificationGroupFiles: jest.fn(),
    getSpecificationFiles: jest.fn(),
    findFiles: jest.fn().mockResolvedValue([]),
    deleteFile: jest.fn(),
  },
}));

jest.mock("../../../src/web/api-services/parsers/ContentParser", () => ({
  ContentParser: {
    parseContentFromFile: jest.fn(),
  },
}));

jest.mock("../../../src/web/response/serviceApiRead", () => ({
  findChainsReferencingApi: jest.fn().mockResolvedValue([]),
  getMainService: jest.fn(),
}));

jest.mock("vscode", () => {
  const mockUri = {
    joinPath: jest.fn((uri: any, ...parts: string[]) => ({
      path: `${uri.path}/${parts.join("/")}`,
      fsPath: `${uri.fsPath}/${parts.join("/")}`,
      toString: jest.fn(() => `${uri.path}/${parts.join("/")}`),
    })),
  };
  const mockWindow = { showInformationMessage: jest.fn(), showErrorMessage: jest.fn() };
  const mockVscode = {
    Uri: mockUri,
    FileType: { File: 1, Directory: 2 },
    workspace: { workspaceFolders: [{ uri: { path: "/workspace", fsPath: "/workspace" } }] },
    window: mockWindow,
  };
  return {
    __esModule: true,
    ...mockVscode,
    default: mockVscode,
  };
}, { virtual: true });

const consoleErrorSpy = jest.spyOn(console, "error").mockImplementation(() => {});

describe("deleteSpecificationGroup", () => {
  const serviceFileUri = {
    path: "/workspace/svc/svc.service.cip.yaml",
    fsPath: "/workspace/svc/svc.service.cip.yaml",
    toString: jest.fn().mockReturnValue("/workspace/svc/svc.service.cip.yaml"),
  } as unknown as Uri;

  const mockGetSpecGroupFiles = (fileApi as any).getSpecificationGroupFiles as jest.Mock;
  const mockGetSpecFiles = (fileApi as any).getSpecificationFiles as jest.Mock;
  const mockDeleteFile = (fileApi as any).deleteFile as jest.Mock;
  const mockParse = ContentParser.parseContentFromFile as jest.Mock;
  const mockGetMainService = (serviceApiRead as any).getMainService as jest.Mock;
  const mockShowInfo = (vscode.window.showInformationMessage as unknown as jest.Mock);
  const mockShowError = (vscode.window.showErrorMessage as unknown as jest.Mock);

  beforeEach(() => {
    jest.clearAllMocks();
    mockGetMainService.mockResolvedValue({ id: "svc", name: "svc" });
    mockGetSpecGroupFiles.mockResolvedValue(["g1.specification-group.cip.yaml", "g2.specification-group.cip.yaml"]);
    mockGetSpecFiles.mockResolvedValue(["s1.specification.cip.yaml", "s2.specification.cip.yaml", "s3.specification.cip.yaml"]);
    mockDeleteFile.mockResolvedValue(undefined);
    (fileApi.readFileBytes as jest.Mock).mockResolvedValue(new Uint8Array());
    mockParse.mockImplementation(async (uri: any) => {
      const p = uri.path as string;
      if (p.includes("g1.specification-group")) return { id: "g1", name: "Group One" };
      if (p.includes("g2.specification-group")) return { id: "g2", name: "Group Two" };
      if (p.includes("s1.specification")) return { id: "s1", name: "S1", content: { parentId: "g1", specificationSources: [{ fileName: "openapi.yaml", name: "src1" }] } };
      if (p.includes("s2.specification")) return { id: "s2", name: "S2", content: { parentId: "g1", specificationSources: [{ fileName: "folder/a.yaml", name: "src2" }] } };
      if (p.includes("s3.specification")) return { id: "s3", name: "S3", content: { parentId: "g2" } };
      return { id: "unknown", name: "unknown" };
    });
  });

  afterAll(() => {
    consoleErrorSpy.mockRestore();
  });

  it("should delete spec sources, spec files and group file and show info when silent false", async () => {
    await deleteSpecificationGroup(serviceFileUri, "g1");

    expect(mockGetMainService).toHaveBeenCalledWith(serviceFileUri);
    expect(mockDeleteFile).toHaveBeenCalledWith(expect.objectContaining({ path: expect.stringContaining("resources/openapi.yaml") }));
    expect(mockDeleteFile).toHaveBeenCalledWith(expect.objectContaining({ path: expect.stringContaining("resources/folder/a.yaml") }));
    expect(mockDeleteFile).toHaveBeenCalledWith(expect.objectContaining({ path: expect.stringContaining("resources/folder") }));
    expect(mockDeleteFile).toHaveBeenCalledWith(expect.objectContaining({ path: expect.stringContaining("s1.specification.cip.yaml") }));
    expect(mockDeleteFile).toHaveBeenCalledWith(expect.objectContaining({ path: expect.stringContaining("s2.specification.cip.yaml") }));
    expect(mockDeleteFile).not.toHaveBeenCalledWith(expect.objectContaining({ path: expect.stringContaining("s3.specification.cip.yaml") }));
    expect(mockDeleteFile).toHaveBeenCalledWith(expect.objectContaining({ path: expect.stringContaining("g1.specification-group.cip.yaml") }));
    expect(mockShowInfo).toHaveBeenCalledWith('API group "Group One" has been deleted successfully!');
    expect(mockShowError).not.toHaveBeenCalled();
  });

  it("should not show info when silent true", async () => {
    await deleteSpecificationGroup(serviceFileUri, "g1", true);

    expect(mockShowInfo).not.toHaveBeenCalled();
    expect(mockShowError).not.toHaveBeenCalled();
    expect(mockDeleteFile).toHaveBeenCalledWith(expect.objectContaining({ path: expect.stringContaining("g1.specification-group.cip.yaml") }));
  });

  it("should delete only group file when no specs belong to group", async () => {
    mockGetSpecFiles.mockResolvedValue(["s3.specification.cip.yaml"]);

    await deleteSpecificationGroup(serviceFileUri, "g1");

    expect(mockDeleteFile).not.toHaveBeenCalledWith(expect.objectContaining({ path: expect.stringContaining("s3.specification") }));
    expect(mockDeleteFile).toHaveBeenCalledWith(expect.objectContaining({ path: expect.stringContaining("g1.specification-group.cip.yaml") }));
    expect(mockDeleteFile).toHaveBeenCalledTimes(1);
  });

  it("should skip group files that fail to parse and still find correct group", async () => {
    mockGetSpecGroupFiles.mockResolvedValue(["bad.specification-group.cip.yaml", "g1.specification-group.cip.yaml"]);
    mockParse.mockImplementation(async (uri: any) => {
      if (uri.path.includes("bad.specification-group")) throw new Error("parse fail");
      if (uri.path.includes("g1.specification-group")) return { id: "g1", name: "Group One" };
      return { id: "s1", name: "S1", content: { parentId: "g1" } };
    });
    mockGetSpecFiles.mockResolvedValue([]);

    await deleteSpecificationGroup(serviceFileUri, "g1");

    expect(consoleErrorSpy).not.toHaveBeenCalled();
    expect(mockDeleteFile).toHaveBeenCalledWith(expect.objectContaining({ path: expect.stringContaining("g1.specification-group.cip.yaml") }));
  });

  it("keeps the group when a specification cannot be read", async () => {
    mockParse.mockImplementation(async (uri: any) => {
      if (uri.path.includes("g1.specification-group")) return { id: "g1", name: "Group One" };
      if (uri.path.includes("s1.specification")) throw new Error("bad spec");
      if (uri.path.includes("s2.specification")) return { id: "s2", name: "S2", content: { parentId: "g1" } };
      return { id: "unknown", name: "unknown" };
    });

    await expect(deleteSpecificationGroup(serviceFileUri, "g1")).rejects.toThrow("s1.specification.cip.yaml");

    expect(mockDeleteFile).not.toHaveBeenCalled();
  });

  it("keeps a nonempty directory after removing the group's source files", async () => {
    mockDeleteFile.mockImplementation(async (uri: Uri) => {
      if (uri.path.endsWith("resources/folder")) {
        throw new Error("Directory folder is not empty");
      }
    });

    await deleteSpecificationGroup(serviceFileUri, "g1");

    expect(mockDeleteFile).toHaveBeenCalledWith(expect.objectContaining({ path: expect.stringContaining("folder/a.yaml") }));
    expect(vscode.window.showInformationMessage).toHaveBeenCalled();
  });

  it("reports each file that could not be restored after deletion fails", async () => {
    const removed = new Set<string>();
    mockDeleteFile.mockImplementation(async (uri: Uri) => {
      if (uri.path.includes("resources/openapi.yaml")) {
        throw new Error("Cannot delete openapi.yaml");
      }
      removed.add(uri.path);
    });
    (fileApi.readFileBytes as jest.Mock).mockImplementation(async (uri: Uri) => {
      if (removed.has(uri.path)) {
        throw Object.assign(new Error("File not found"), { code: "FileNotFound" });
      }
      return new Uint8Array();
    });
    (fileApi.writeFile as jest.Mock).mockImplementation(async (uri: Uri) => {
      if (uri.path.includes("s1.specification")) {
        throw new Error("File is read-only");
      }
    });

    await expect(deleteSpecificationGroup(serviceFileUri, "g1", true)).rejects.toThrow(
      /Cannot delete openapi.yaml\. Restore .*s1\.specification.* from source control or a backup/,
    );
  });

  it("keeps the group when a specification cannot be deleted", async () => {
    mockDeleteFile.mockImplementation((uri: any) => {
      if (uri.path.includes("s1.specification.cip.yaml")) return Promise.reject(new Error("delete fail"));
      return Promise.resolve(undefined);
    });

    await expect(deleteSpecificationGroup(serviceFileUri, "g1")).rejects.toThrow("delete fail");

    expect(mockDeleteFile).not.toHaveBeenCalledWith(expect.objectContaining({ path: expect.stringContaining("g1.specification-group.cip.yaml") }));
  });

  it("should throw and show error when group file delete fails and silent false", async () => {
    mockDeleteFile.mockImplementation((uri: any) => {
      if (uri.path.includes("g1.specification-group.cip.yaml")) return Promise.reject(new Error("group delete fail"));
      return Promise.resolve(undefined);
    });

    await expect(deleteSpecificationGroup(serviceFileUri, "g1")).rejects.toThrow("group delete fail");

    expect(consoleErrorSpy).toHaveBeenCalledWith("deleteSpecificationGroup: Error:", expect.any(Error));
    expect(mockShowError).toHaveBeenCalledWith(expect.stringContaining("Failed to delete API group"));
    expect(mockShowInfo).not.toHaveBeenCalled();
  });

  it("should throw but not show error when silent true and group file delete fails", async () => {
    mockDeleteFile.mockImplementation((uri: any) => {
      if (uri.path.includes("g1.specification-group.cip.yaml")) return Promise.reject(new Error("group delete fail"));
      return Promise.resolve(undefined);
    });

    await expect(deleteSpecificationGroup(serviceFileUri, "g1", true)).rejects.toThrow();

    expect(consoleErrorSpy).toHaveBeenCalledWith("deleteSpecificationGroup: Error:", expect.any(Error));
    expect(mockShowError).not.toHaveBeenCalled();
    expect(mockShowInfo).not.toHaveBeenCalled();
  });

  it("should throw when group not found and show error when not silent", async () => {
    await expect(deleteSpecificationGroup(serviceFileUri, "missing")).rejects.toThrow("API group with id missing not found");

    expect(consoleErrorSpy).toHaveBeenCalledWith("deleteSpecificationGroup: Error:", expect.any(Error));
    expect(mockShowError).toHaveBeenCalled();
  });

  it("should throw when group not found and not show error when silent", async () => {
    await expect(deleteSpecificationGroup(serviceFileUri, "missing", true)).rejects.toThrow();

    expect(mockShowError).not.toHaveBeenCalled();
  });

  it("should throw when service not found", async () => {
    mockGetMainService.mockResolvedValue(null);

    await expect(deleteSpecificationGroup(serviceFileUri, "g1")).rejects.toThrow("Service not found");
  });
});
