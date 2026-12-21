/**
 * @jest-environment jsdom
 */
import { render, screen } from "@testing-library/react";
import { Outlet } from "react-router";
import App from "../src/App";
import { installDataRouterGlobals } from "./helpers/dataRouterGlobals";

jest.mock("../src/api/api", () => ({
  api: {
    getChain: async () => ({ name: "Test chain" }),
    getEvents: async () => ({ events: [] }),
    getRuntimeConfigurations: async () => ({
      custom: { maskedFields: [{ name: "authorization" }] },
    }),
  },
}));
jest.mock("../src/components/Navigation", () => () => null);
jest.mock("../src/hooks/useTestingServiceAvailability", () => ({
  useTestingServiceAvailability: () => ({
    isAvailable: false,
    isLoading: false,
  }),
}));
jest.mock("../src/pages/ChainPage", () => ({
  default: Outlet,
  __esModule: true,
}));

// These pages load browser-only editors and ES modules on import.
jest.mock("../src/pages/ChainGraph", () => ({}));
jest.mock("../src/pages/Chains", () => ({}));
jest.mock("../src/pages/DocumentationPage", () => ({}));
jest.mock("../src/pages/SessionPage", () => ({}));
jest.mock("../src/pages/Snapshots", () => ({}));
jest.mock(
  "../src/components/services/detail/ServiceParametersPage",
  () => ({}),
);
jest.mock("../src/components/Script", () => ({}));
jest.mock("antd/es/upload/Dragger", () => ({}));
jest.mock("exceljs", () => ({}));

function openRoute(path: string) {
  installDataRouterGlobals();
  window.history.replaceState(null, "", path);
  window.dispatchEvent(new PopStateEvent("popstate"));
  render(<App />);
}

it("should replace a legacy Masking URL with the same chain's Logging tab", async () => {
  const historyLength = window.history.length;
  openRoute("/chains/chain-42/masking");
  expect(await screen.findByText("authorization")).toBeInTheDocument();
  expect(window.location.pathname).toBe("/chains/chain-42/logging-settings");
  expect(window.history.length).toBe(historyLength);
});

it("should show the Logging page at /admintools/logging", async () => {
  openRoute("/admintools/logging");
  expect(
    await screen.findByRole("heading", { name: "Logging" }),
  ).toBeInTheDocument();
  expect(screen.getByRole("button", { name: "Export" })).toBeInTheDocument();
});
