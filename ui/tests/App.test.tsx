/**
 * @jest-environment jsdom
 * @jest-environment-options {"url":"http://localhost/chains/chain-42/masking"}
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

it("should replace a legacy Masking URL with the same chain's Logging tab", async () => {
  installDataRouterGlobals();
  const historyLength = window.history.length;
  render(<App />);
  expect(await screen.findByText("authorization")).toBeInTheDocument();
  expect(window.location.pathname).toBe("/chains/chain-42/logging-settings");
  expect(window.history.length).toBe(historyLength);
});
