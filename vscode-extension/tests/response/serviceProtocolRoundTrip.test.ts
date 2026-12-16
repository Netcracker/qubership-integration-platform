import {
  buildServiceRecord,
  createVscodeMock,
  stubFileApi,
  stubLabelUtils,
} from "../helpers/mocks";

// createService reads `vscode` through its default export.
jest.mock(
  "vscode",
  () => {
    const vscode = createVscodeMock();
    return { __esModule: true, ...vscode, default: vscode };
  },
  { virtual: true },
);
jest.mock("yaml", () => ({ stringify: jest.fn(), parse: jest.fn() }));
jest.mock("../../src/web/response/file/fileApiProvider", () =>
  stubFileApi({ getMainService: jest.fn(), findFileById: jest.fn() }),
);
jest.mock("../../src/web/extension", () => ({ refreshCipExplorer: jest.fn() }));
jest.mock("../../src/web/api-services/LabelUtils", () => stubLabelUtils());
jest.mock("../../src/web/api-services/parsers/ContentParser", () => ({
  ContentParser: { parseContentFromFile: jest.fn() },
}));
jest.mock("@netcracker/qip-ui", () => ({}), { virtual: true });

import { getService } from "../../src/web/response/serviceApiRead";
import {
  createService,
  updateService,
} from "../../src/web/response/serviceApiModify";
import { CIP_DOCUMENT_SCHEMA_URLS } from "../../src/web/services/cipSchemas";
import { SystemService } from "../../src/web/api-services/SystemService";
import { ServiceNormalizer } from "../../src/web/api-services/ServiceNormalizer";
import { fileApi } from "../../src/web/response/file/fileApiProvider";

const serviceFileUri = { path: "/workspace/services/svc-1/svc-1.service.cip.yaml" } as any;

describe("getService <-> updateService – the protocol on disk", () => {
  beforeEach(() => jest.clearAllMocks());

  test("keeps the stored SOAP protocol when a request includes HTTP", async () => {
    (fileApi.getMainService as jest.Mock).mockResolvedValue(
      buildServiceRecord("svc-1", {
        integrationSystemType: "EXTERNAL",
        protocol: "SOAP",
      }),
    );

    const document = {
      ...buildServiceRecord("svc-1", { integrationSystemType: "EXTERNAL", protocol: "SOAP" }),
      name: "Original",
    };
    (fileApi.writeMainService as jest.Mock).mockImplementationOnce(async (_uri, update) => {
      update(document);
    });

    const asShownInTheUi = await getService(serviceFileUri, "svc-1");
    await updateService(serviceFileUri, "svc-1", {
      ...asShownInTheUi,
      name: "Renamed",
    });

    expect(document.content.protocol).toBe("SOAP");
    expect(document.name).toBe("Renamed");
  });

  // Specification import validates the protocol being imported against this value, so it stays
  // the stored enum name while the UI-facing read reports `http`.
  test("SystemService reports the stored protocol name, not the transport", async () => {
    (fileApi.getMainService as jest.Mock).mockResolvedValue(
      buildServiceRecord("svc-1", {
        integrationSystemType: "EXTERNAL",
        protocol: "SOAP",
      }),
    );

    const system = await new SystemService().getSystemById("svc-1");

    expect(system?.protocol).toBe("SOAP");
  });

  // The catalog cannot read an empty protocol, so a service without a specification stores none.
  test("reading a service without a protocol adds none", () => {
    const service = ServiceNormalizer.normalizeService({
      id: "svc-1",
      content: { integrationSystemType: "EXTERNAL" },
    });

    expect(service.content.protocol).toBeUndefined();
  });

  test("creating a service without a protocol stores none, and no migrations", async () => {
    await createService(
      {} as any,
      { path: "/workspace" } as any,
      {
        name: "New",
        type: "EXTERNAL",
      } as any,
    );

    const written = (fileApi.writeServiceFile as jest.Mock).mock.calls[0][1];
    expect(written.content.protocol).toBeUndefined();
    expect(written.content).not.toHaveProperty("migrations");
  });

  test("SystemService saves a service that has no protocol without adding one", async () => {
    (fileApi.getMainService as jest.Mock).mockResolvedValue({
      id: "svc-1",
      content: { integrationSystemType: "EXTERNAL" },
    });
    const systemService = new SystemService();

    const system = await systemService.getSystemById("svc-1");
    await systemService.saveSystem(system!);

    const written = (fileApi.writeMainService as jest.Mock).mock.calls[0][1];
    expect(written.content.protocol).toBeUndefined();
  });

  test("SystemService updates $schema when changing type on a typed service document", async () => {
    const stored: any = {
      id: "svc-typed",
      name: "Typed",
      $schema: CIP_DOCUMENT_SCHEMA_URLS.EXTERNAL_SERVICE,
      content: { protocol: "HTTP" },
    };
    (fileApi.findFileById as jest.Mock).mockResolvedValue(serviceFileUri);
    (fileApi.getMainService as jest.Mock).mockImplementation(async () => stored);
    (fileApi.writeMainService as jest.Mock).mockImplementation(async (_uri, next) => {
      Object.assign(stored, next);
    });

    const systemService = new SystemService();
    const initial = await systemService.getSystemById("svc-typed");
    expect(initial?.type).toBe("EXTERNAL");

    await systemService.saveSystem({ ...initial!, type: "INTERNAL" as any });
    expect(stored.$schema).toBe(CIP_DOCUMENT_SCHEMA_URLS.INTERNAL_SERVICE);
    expect(stored.content.integrationSystemType).toBeUndefined();
    expect((await systemService.getSystemById("svc-typed"))?.type).toBe("INTERNAL");

    await systemService.saveSystem({ ...initial!, type: "IMPLEMENTED" as any });
    expect(stored.$schema).toBe(CIP_DOCUMENT_SCHEMA_URLS.IMPLEMENTED_SERVICE);
    expect((await systemService.getSystemById("svc-typed"))?.type).toBe("IMPLEMENTED");
  });
});
