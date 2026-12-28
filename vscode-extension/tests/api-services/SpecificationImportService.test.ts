// What this file owns: the control flow of `runImport` around its collaborators, over stubs of all
// of them. One case is left, and it asserts that `validateAllowedSystemProtocol` is called with the
// system type and the detected protocol — an interaction only a stub can observe.
//
// `returns warningMessage (graceful failure) when validation throws` used to sit beside it and is
// gone: `tests/web/import/failures.test.ts` pins that refusal over the fake filesystem with the
// real validator, naming the exact message, the untouched tree and the dialog text, so the stubbed
// pair asserted less about more. A case about what the user is told, or about what lands on disk,
// belongs in `tests/web/import/`.
import {
  createVscodeMock,
  stubFileApi,
  stubLabelUtils,
  buildSystem,
  buildSerializedOpenApiFile,
} from "../helpers/mocks";

const mockValidateAllowedSystemProtocol = jest.fn();
const mockGetSystemById = jest.fn();
const mockCreateSpecificationGroup = jest.fn();
const mockSaveSpecificationGroupFile = jest.fn();
const mockGetSpecificationGroupById = jest.fn();

jest.mock("vscode", () => createVscodeMock(), { virtual: true });
jest.mock("yaml", () => ({
  stringify: jest.fn().mockReturnValue(""),
  parse: jest.fn(),
}));
jest.mock("../../src/web/response", () => ({
  validateAllowedSystemProtocol: mockValidateAllowedSystemProtocol,
}));
jest.mock("../../src/web/response/file/fileApiProvider", () =>
  stubFileApi({
    getFileType: jest.fn().mockResolvedValue("SERVICE"),
    findFileById: jest.fn().mockResolvedValue({ path: "/fake/service.yaml" }),
  }),
);
jest.mock("../../src/web/api-services/LabelUtils", () => stubLabelUtils());
jest.mock("../../src/web/api-services/SystemService", () => ({
  SystemService: jest.fn().mockImplementation(() => ({
    findServiceFileUri: jest.fn().mockResolvedValue({ path: "/fake/service.yaml" }),
    getSystemById: mockGetSystemById,
    saveSystem: jest.fn(),
  })),
}));
jest.mock("../../src/web/api-services/SpecificationGroupService", () => ({
  SpecificationGroupService: jest.fn().mockImplementation(() => ({
    createSpecificationGroup: mockCreateSpecificationGroup,
    appendImportedVersions: mockSaveSpecificationGroupFile,
    getSpecificationGroupById: mockGetSpecificationGroupById,
  })),
}));
jest.mock("../../src/web/api-services/SpecificationProcessorService", () => ({
  SpecificationProcessorService: jest.fn().mockImplementation(() => ({
    processSpecificationFilesWithSources: jest.fn().mockResolvedValue({ warnings: [], sourcesByApi: new Map() }),
    extractEnvironmentCandidates: jest.fn().mockReturnValue([]),
  })),
}));
jest.mock("../../src/web/api-services/EnvironmentService", () => ({
  EnvironmentService: jest.fn().mockImplementation(() => ({
    getEnvironmentsForSystem: jest.fn().mockResolvedValue([]),
    createEnvironment: jest.fn(),
    updateEnvironment: jest.fn(),
  })),
}));
jest.mock("../../src/web/api-services/importProgressTracker", () => ({
  ImportProgressTracker: {
    getInstance: jest.fn().mockReturnValue({
      startImportSession: jest.fn(),
      completeImportSession: jest.fn(),
      getImportSession: jest.fn(),
    }),
  },
}));
jest.mock("../../src/web/api-services/parsers/SoapSpecificationParser", () => ({
  SoapSpecificationParser: { parseWsdlContent: jest.fn() },
}));
jest.mock("../../src/web/api-services/parsers/ContentParser", () => ({
  ContentParser: { parseContent: jest.fn(), parseContentFromFile: jest.fn() },
}));
jest.mock("../../src/web/api-services/SpecificationValidator", () => ({
  SpecificationValidator: { validateSpecificationProtocol: jest.fn() },
}));
jest.mock("../../src/web/api-services/pathUtils", () => ({
  normalizePath: jest.fn((p: string) => p),
}));
jest.mock("../../src/web/api-services/EnvironmentDefaultProperties", () => ({
  EnvironmentDefaultProperties: {
    getDefaultProperties: jest.fn().mockReturnValue({}),
  },
}));
jest.mock("../../src/web/services/ProtocolDetectorService", () => ({
  ProtocolDetectorService: {
    isZip: jest.requireActual("../../src/web/services/ProtocolDetectorService").ProtocolDetectorService.isZip,
    extractArchives: jest.fn((files: File[]) => Promise.resolve(files)),
    extractArchiveGroups: jest.fn((files: File[]) =>
      Promise.resolve(files.length ? [{ kind: "loose", files }] : []),
    ),
  },
}));

import { SpecificationImportService } from "../../src/web/api-services/SpecificationImportService";
import { IntegrationSystemType } from "../../src/web/api-services/servicesTypes";
import { ProtocolDetectorService } from "../../src/web/services/ProtocolDetectorService";

describe("SpecificationImportService – validateAllowedSystemProtocol in runImport", () => {
  let service: SpecificationImportService;

  beforeEach(() => {
    jest.clearAllMocks();
    service = new SpecificationImportService({
      path: "/fake/service.yaml",
    } as any);
  });

  test("calls validateAllowedSystemProtocol with system type and detected protocol", async () => {
    mockGetSystemById.mockResolvedValue(
      buildSystem({ type: IntegrationSystemType.IMPLEMENTED }),
    );
    mockCreateSpecificationGroup.mockResolvedValue({
      id: "grp-1",
      name: "Test Group",
      specifications: [],
      synchronization: false,
    });

    await service.importSpecificationGroup({
      systemId: "sys-1",
      name: "Test Group",
      files: [buildSerializedOpenApiFile()],
    });

    expect(mockValidateAllowedSystemProtocol).toHaveBeenCalledWith(
      IntegrationSystemType.IMPLEMENTED,
      expect.any(String),
    );
  });

  test("rejects multiple ZIP archives before expanding any archive entries", async () => {
    mockGetSystemById.mockResolvedValue(buildSystem());
    const zipBytes = new Uint8Array([0x50, 0x4b, 0x03, 0x04]).buffer;

    const result = await service.importSpecificationGroup({
      systemId: "sys-1",
      name: "Test Group",
      files: [
        { name: "orders.zip", type: "application/zip", size: 4, lastModified: 0, content: zipBytes },
        { name: "customers.zip", type: "application/zip", size: 4, lastModified: 0, content: zipBytes },
      ],
    });

    expect(result.errorMessage).toBe('Upload each ZIP archive separately ("orders.zip", "customers.zip").');
    expect(ProtocolDetectorService.extractArchiveGroups).not.toHaveBeenCalled();
  });

  test("rejects a ZIP mixed with a loose file before expanding any archive entries", async () => {
    mockGetSystemById.mockResolvedValue(buildSystem());
    const zipBytes = new Uint8Array([0x50, 0x4b, 0x03, 0x04]).buffer;

    const result = await service.importSpecificationGroup({
      systemId: "sys-1",
      name: "Test Group",
      files: [
        { name: "orders.zip", type: "application/zip", size: 4, lastModified: 0, content: zipBytes },
        buildSerializedOpenApiFile(),
      ],
    });

    expect(result.errorMessage).toBe('Upload ZIP archive "orders.zip" separately from loose files.');
    expect(ProtocolDetectorService.extractArchiveGroups).not.toHaveBeenCalled();
  });
});
