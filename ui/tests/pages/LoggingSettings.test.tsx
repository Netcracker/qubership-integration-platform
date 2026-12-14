/**
 * @jest-environment jsdom
 */
import {
  act,
  fireEvent,
  screen,
  waitFor,
  within,
} from "@testing-library/react";
import { LoggingSettings } from "../../src/pages/LoggingSettings";
import {
  ChainRuntimeConfiguration,
  ChainRuntimeConfigurations,
  LogLoggingLevel,
  LogPayload,
  SessionLogDetails,
  SessionsLoggingLevel,
} from "../../src/api/apiTypes";
import { UserPermissionsContext } from "../../src/permissions/UserPermissionsContext";
import type { UserPermissions } from "../../src/permissions/types";
import { renderPageWithChainHeader } from "../helpers/renderWithChainHeader";

const mockGetRuntimeConfigurations = jest.fn<
  Promise<ChainRuntimeConfigurations>,
  [string]
>();
const mockUpdateRuntimeConfiguration = jest.fn<
  Promise<void>,
  [string, ChainRuntimeConfiguration]
>();
const mockNotificationService = { requestFailed: jest.fn() };

jest.mock("../../src/api/api", () => ({
  api: {
    getRuntimeConfigurations: (id: string) => mockGetRuntimeConfigurations(id),
    updateRuntimeConfiguration: (
      id: string,
      configuration: ChainRuntimeConfiguration,
    ) => mockUpdateRuntimeConfiguration(id, configuration),
  },
}));

jest.mock("../../src/hooks/useNotificationService", () => ({
  useNotificationService: () => mockNotificationService,
}));

jest.mock("react-router", () => ({
  ...jest.requireActual<typeof import("react-router")>("react-router"),
  useParams: () => ({ chainId: "chain-1" }),
}));

jest.mock("antd", () =>
  jest
    .requireActual<
      typeof import("../helpers/antdMockWithLightweightTable")
    >("tests/helpers/antdMockWithLightweightTable")
    .antdMockWithLightweightTable(),
);

const configuration: ChainRuntimeConfiguration = {
  sessionsLoggingLevel: SessionsLoggingLevel.INFO,
  sessionLogDetails: SessionLogDetails.FULL,
  logLoggingLevel: LogLoggingLevel.INFO,
  logPayload: [LogPayload.HEADERS],
  dptEventsEnabled: false,
  maskingEnabled: true,
  maskedFields: [{ name: "password" }, { name: "token" }],
};

const permissions: UserPermissions = {
  loggingSettings: ["update"],
  maskedField: ["create", "update", "delete"],
};

const override = () =>
  screen.getByRole("switch", { name: "Use custom settings" });
const apply = () =>
  within(screen.getByTestId("chain-header-slot")).getByRole("button", {
    name: "Save",
  });
const fields = () => [
  ...screen.getAllByRole("combobox"),
  screen.getByLabelText("Produce DPT Events"),
  screen.getByLabelText("Enable logging masking"),
];

function renderSettings(userPermissions = permissions) {
  return renderPageWithChainHeader(
    <UserPermissionsContext.Provider value={userPermissions}>
      <LoggingSettings />
    </UserPermissionsContext.Provider>,
  );
}

async function renameMaskedField(name: string, newName: string) {
  const table = within(screen.getByRole("table"));
  fireEvent.click(table.getAllByRole("button", { name })[0]);
  const editor = table.getByRole("textbox");
  fireEvent.change(editor, { target: { value: newName } });
  fireEvent.blur(editor);
  await waitFor(() => expect(table.queryByRole("textbox")).toBeNull());
}

describe("LoggingSettings", () => {
  beforeEach(() => {
    mockGetRuntimeConfigurations.mockResolvedValue({ custom: configuration });
    mockUpdateRuntimeConfiguration.mockResolvedValue(undefined);
  });

  it("should save masked fields and logging options together when Save is clicked", async () => {
    renderSettings();
    await screen.findByText("Custom");
    expect(mockGetRuntimeConfigurations).toHaveBeenCalledWith("chain-1");
    expect(screen.getByTestId("masking-delete")).toBeDisabled();
    fireEvent.change(screen.getByPlaceholderText("Search masked fields..."), {
      target: { value: "pass" },
    });
    expect(screen.queryByText("token")).not.toBeInTheDocument();
    const row = screen.getByRole("row", { name: /password/ });
    fireEvent.click(within(row).getByRole("checkbox"));
    fireEvent.click(screen.getByTestId("masking-delete"));
    fireEvent.click(screen.getByLabelText("Produce DPT Events"));
    expect(screen.queryByText("password")).not.toBeInTheDocument();
    expect(mockUpdateRuntimeConfiguration).not.toHaveBeenCalled();

    fireEvent.click(apply());
    await waitFor(() =>
      expect(mockUpdateRuntimeConfiguration).toHaveBeenCalledWith("chain-1", {
        ...configuration,
        maskedFields: [{ name: "token" }],
        dptEventsEnabled: true,
      }),
    );
  });

  it("should save a new masked field entered in a blank row", async () => {
    mockGetRuntimeConfigurations.mockResolvedValue({
      custom: { maskingEnabled: true },
    });
    renderSettings();
    await screen.findByText("Custom");
    fireEvent.click(screen.getByTestId("masking-create"));
    const table = within(screen.getByRole("table"));
    fireEvent.click(table.getByRole("button", { name: "" }));
    const editor = table.getByRole("textbox");
    fireEvent.change(editor, { target: { value: "authorization" } });
    fireEvent.blur(editor);
    await table.findByRole("button", { name: "authorization" });
    expect(mockUpdateRuntimeConfiguration).not.toHaveBeenCalled();

    fireEvent.click(apply());
    await waitFor(() =>
      expect(mockUpdateRuntimeConfiguration).toHaveBeenCalledWith("chain-1", {
        maskingEnabled: true,
        maskedFields: [{ name: "authorization" }],
      }),
    );
  });

  it("should rename only the edited row when two new masked fields are blank", async () => {
    mockGetRuntimeConfigurations.mockResolvedValue({
      custom: { maskingEnabled: true },
    });
    renderSettings();
    await screen.findByText("Custom");
    const add = screen.getByTestId("masking-create");
    fireEvent.click(add);
    fireEvent.click(add);
    const table = within(screen.getByRole("table"));
    const blankRows = table.getAllByRole("button", { name: "" });
    expect(blankRows).toHaveLength(2);
    fireEvent.click(blankRows[1]);
    const editor = table.getByRole("textbox");
    fireEvent.change(editor, { target: { value: "authorization" } });
    fireEvent.blur(editor);
    await waitFor(() => expect(table.queryByRole("textbox")).toBeNull());

    fireEvent.click(apply());
    await waitFor(() =>
      expect(mockUpdateRuntimeConfiguration).toHaveBeenCalledWith("chain-1", {
        maskingEnabled: true,
        maskedFields: [{ name: "" }, { name: "authorization" }],
      }),
    );
  });

  it("should ignore a rename onto an existing name and allow a case-sensitive correction", async () => {
    renderSettings();
    await screen.findByText("Custom");
    fireEvent.click(screen.getByTestId("masking-create"));
    await renameMaskedField("", "token");
    fireEvent.click(apply());
    await waitFor(() =>
      expect(mockUpdateRuntimeConfiguration).toHaveBeenCalledWith("chain-1", {
        ...configuration,
        maskedFields: [{ name: "" }, { name: "password" }, { name: "token" }],
      }),
    );

    await renameMaskedField("token", "Token");
    fireEvent.click(apply());
    await waitFor(() =>
      expect(mockUpdateRuntimeConfiguration).toHaveBeenNthCalledWith(
        2,
        "chain-1",
        {
          ...configuration,
          maskedFields: [{ name: "" }, { name: "password" }, { name: "Token" }],
        },
      ),
    );
  });

  it("should ignore a rename that would duplicate a hidden field and still allow resetting overrides", async () => {
    renderSettings();
    await screen.findByText("Custom");
    fireEvent.change(screen.getByPlaceholderText("Search masked fields..."), {
      target: { value: "pass" },
    });
    await renameMaskedField("password", "token");
    fireEvent.click(apply());
    await waitFor(() =>
      expect(mockUpdateRuntimeConfiguration).toHaveBeenCalledWith(
        "chain-1",
        configuration,
      ),
    );

    fireEvent.click(override());
    fireEvent.click(apply());
    await waitFor(() =>
      expect(mockUpdateRuntimeConfiguration).toHaveBeenCalledWith(
        "chain-1",
        {},
      ),
    );
  });

  it("should reject saving a configuration that loads with duplicate masked field names", async () => {
    mockGetRuntimeConfigurations.mockResolvedValue({
      custom: {
        maskingEnabled: true,
        maskedFields: [{ name: "password" }, { name: "password" }],
      },
    });
    renderSettings();
    await screen.findByText("Custom");
    fireEvent.click(apply());
    await screen.findByText('Masked field "password" already exists.');
    expect(mockUpdateRuntimeConfiguration).not.toHaveBeenCalled();
  });

  it("should preserve hidden masked fields when renaming a search result", async () => {
    renderSettings();
    await screen.findByText("Custom");
    const search = screen.getByPlaceholderText("Search masked fields...");
    fireEvent.change(search, { target: { value: "PASS" } });
    expect(screen.queryByText("token")).not.toBeInTheDocument();
    await renameMaskedField("password", "passphrase");
    await screen.findByRole("button", { name: "passphrase" });
    fireEvent.click(apply());
    await waitFor(() =>
      expect(mockUpdateRuntimeConfiguration).toHaveBeenCalledWith("chain-1", {
        ...configuration,
        maskedFields: [{ name: "passphrase" }, { name: "token" }],
      }),
    );
  });

  it("should show masked fields as text when only logging updates are permitted", async () => {
    renderSettings({ loggingSettings: ["update"] });
    await screen.findByText("password");
    expect(
      screen.queryByRole("button", { name: "password" }),
    ).not.toBeInTheDocument();
    expect(screen.queryByTestId("masking-create")).not.toBeInTheDocument();
    expect(screen.queryByTestId("masking-delete")).not.toBeInTheDocument();
    expect(apply()).toBeEnabled();
  });

  it.each<[string, ChainRuntimeConfigurations]>([
    [
      "Default (Consul)",
      {
        consulDefault: { maskedFields: [{ name: "inherited" }] },
        fallbackDefault: configuration,
      },
    ],
    [
      "Default (Fallback)",
      { fallbackDefault: { maskedFields: [{ name: "inherited" }] } },
    ],
  ])(
    "should allow editing %s fields only after enabling the override",
    async (source, settings) => {
      mockGetRuntimeConfigurations.mockResolvedValue(settings);
      renderSettings();
      await screen.findByText("inherited");
      expect(screen.getByText(source)).toBeInTheDocument();
      expect(override()).not.toBeChecked();
      fields().forEach((field) => expect(field).toBeDisabled());
      expect(screen.getByTestId("masking-create")).toBeDisabled();

      fireEvent.click(override());
      expect(screen.getByText("Custom")).toBeInTheDocument();
      fields().forEach((field) => expect(field).toBeEnabled());
      expect(screen.getByRole("button", { name: "inherited" })).toBeEnabled();
      expect(screen.getByTestId("masking-create")).toBeEnabled();
    },
  );

  it("should keep custom settings read-only without logging update permission", async () => {
    renderSettings({ ...permissions, loggingSettings: [] });
    await screen.findByText("Custom");
    expect(override()).toBeDisabled();
    fields().forEach((field) => expect(field).toBeDisabled());
    expect(screen.getByText("password")).toBeInTheDocument();
    expect(
      screen.queryByRole("button", { name: "password" }),
    ).not.toBeInTheDocument();
    expect(screen.getByTestId("masking-create")).toBeDisabled();
    expect(
      screen.queryByRole("button", { name: "Save" }),
    ).not.toBeInTheDocument();
  });

  it("should clear the chain configuration when the override is turned off and applied", async () => {
    mockGetRuntimeConfigurations.mockResolvedValue({
      custom: configuration,
      consulDefault: { maskedFields: [{ name: "shared-token" }] },
    });
    renderSettings();
    await screen.findByText("Custom");
    fireEvent.click(override());
    fireEvent.click(apply());
    await waitFor(() =>
      expect(mockUpdateRuntimeConfiguration).toHaveBeenCalled(),
    );
    expect(mockUpdateRuntimeConfiguration).toHaveBeenCalledWith("chain-1", {});
    expect(await screen.findByText("shared-token")).toBeInTheDocument();
    expect(screen.queryByText("password")).not.toBeInTheDocument();
    expect(screen.getByLabelText("Enable logging masking")).not.toBeChecked();
  });

  it("should disable the fields while loading the configuration", async () => {
    let finishLoad!: (settings: ChainRuntimeConfigurations) => void;
    mockGetRuntimeConfigurations.mockReturnValue(
      new Promise((resolve) => (finishLoad = resolve)),
    );
    renderSettings();
    expect(override()).toBeDisabled();
    fields().forEach((field) => expect(field).toBeDisabled());
    await act(async () => finishLoad({ custom: configuration }));
    expect(override()).toBeChecked();
    fields().forEach((field) => expect(field).toBeEnabled());
  });

  it("should report a failed configuration request", async () => {
    const error = new Error("load failed");
    mockGetRuntimeConfigurations.mockRejectedValue(error);
    renderSettings();
    await waitFor(() =>
      expect(mockNotificationService.requestFailed).toHaveBeenCalledWith(
        "Failed to get chain runtime configuration",
        error,
      ),
    );
  });

  it("should ignore another click when Save shows the saving indicator", async () => {
    let finishSave!: () => void;
    mockUpdateRuntimeConfiguration.mockReturnValue(
      new Promise((resolve) => (finishSave = resolve)),
    );
    renderSettings();
    await screen.findByText("Custom");
    const button = apply();
    fireEvent.click(button);
    await waitFor(() =>
      expect(mockUpdateRuntimeConfiguration).toHaveBeenCalledTimes(1),
    );
    await within(button).findByRole("img", { name: "loading" });
    fireEvent.click(button);
    await act(async () => finishSave());
    expect(mockUpdateRuntimeConfiguration).toHaveBeenCalledTimes(1);
  });

  it("should report a failed update and allow retrying the edit", async () => {
    const error = new Error("save failed");
    mockUpdateRuntimeConfiguration.mockRejectedValueOnce(error);
    renderSettings();
    await screen.findByText("Custom");
    fireEvent.click(screen.getByLabelText("Enable logging masking"));
    fireEvent.click(apply());
    await waitFor(() =>
      expect(mockNotificationService.requestFailed).toHaveBeenCalledWith(
        "Failed to update chain runtime configuration",
        error,
      ),
    );
    fireEvent.click(apply());
    await waitFor(() =>
      expect(mockUpdateRuntimeConfiguration).toHaveBeenNthCalledWith(
        2,
        "chain-1",
        { ...configuration, maskingEnabled: false },
      ),
    );
  });
});
