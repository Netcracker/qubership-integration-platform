/** @jest-environment jsdom */
import { installDataRouterGlobals } from "../../../helpers/dataRouterGlobals.ts";
import { expect, it, jest } from "@jest/globals";
import { fireEvent, render, screen, waitFor } from "@testing-library/react";
import { createMemoryRouter, RouterProvider } from "react-router-dom";
import { ServiceParametersPage } from "../../../../src/components/services/detail/ServiceParametersPage";
import { api } from "../../../../src/api/api";

jest.mock("../../../../src/api/api", () => ({
  api: { getChainsUsedByService: jest.fn(async () => []) },
}));
jest.mock("../../../../src/api/rest/vscodeExtensionApi", () => ({
  isVsCode: false,
}));
jest.mock(
  "../../../../src/services/documentation/documentationService",
  () => ({
    documentationService: {
      setServiceTypeOverride: jest.fn(),
      clearServiceTypeOverride: jest.fn(),
    },
  }),
);
jest.mock("../../../../src/components/services/detail/useService", () => ({
  useService: (id: string) => ({
    system: { id, name: "Orders", type: "IMPLEMENTED" },
  }),
}));
jest.mock(
  "../../../../src/components/services/detail/ServiceParametersTab",
  () => ({ ServiceParametersTab: () => null }),
);
jest.mock(
  "../../../../src/components/services/detail/ServiceEnvironmentsTab",
  () => ({ ServiceEnvironmentsTab: () => null }),
);
jest.mock(
  "../../../../src/components/services/detail/ServiceApiSpecsTab",
  () => ({
    ServiceApiSpecsTab: ({
      onGroupName,
      onVersionName,
    }: Record<string, (name: string) => void>) => (
      <button
        onClick={() => {
          onGroupName("Payments");
          onVersionName("1.0#blue");
        }}
      >
        Load version
      </button>
    ),
  }),
);

installDataRouterGlobals();

it("keeps encoded service IDs across breadcrumbs and loads chain usage only for environments", async () => {
  const base = "/services/systems/orders%23blue";
  const versions = base + "/specificationGroups/group%231/specifications";
  const router = createMemoryRouter(
    [
      "specificationGroups/:groupId/specifications/:specId/operations",
      "specificationGroups/:groupId/specifications",
      "parameters",
      "environments",
      "specificationGroups",
    ].map((path) => ({
      path: "/services/systems/:systemId/" + path,
      element: <ServiceParametersPage />,
    })),
    { initialEntries: [versions + "/v1/operations"] },
  );
  render(<RouterProvider router={router} />);
  fireEvent.click(await screen.findByText("Load version"));
  await waitFor(() => expect(document.title).toBe("1.0#blue"));
  fireEvent.click(screen.getByRole("link", { name: "Payments" }));
  await waitFor(() => expect(router.state.location.pathname).toBe(versions));
  expect(document.title).toBe("Payments");
  expect(api.getChainsUsedByService).not.toHaveBeenCalled();
  fireEvent.click(screen.getByRole("tab", { name: "Environments" }));
  await waitFor(() =>
    expect(api.getChainsUsedByService).toHaveBeenCalledWith("orders#blue"),
  );
  expect(router.state.location.pathname).toBe(base + "/environments");
  expect(document.title).toBe("Orders");
  fireEvent.click(screen.getByRole("tab", { name: "Parameters" }));
  await waitFor(() =>
    expect(router.state.location.pathname).toBe(base + "/parameters"),
  );
  fireEvent.click(screen.getByRole("tab", { name: "API Groups" }));
  await waitFor(() =>
    expect(router.state.location.pathname).toBe(base + "/specificationGroups"),
  );
  expect(api.getChainsUsedByService).toHaveBeenCalledTimes(1);
});
