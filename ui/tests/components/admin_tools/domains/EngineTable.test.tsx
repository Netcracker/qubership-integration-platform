/**
 * @jest-environment jsdom
 */

import React from "react";
import { render, screen, fireEvent, within } from "@testing-library/react";
import "@testing-library/jest-dom";
import { EngineTable } from "../../../../src/components/admin_tools/domains/EngineTable.tsx";
import { RunningStatus, type Engine } from "../../../../src/api/apiTypes.ts";
import { mockDomainsTablesLayoutClasses as layoutStyles } from "../../../helpers/mockDomainsTablesLayout";

jest.mock("react-resizable/css/styles.css", () => ({}));

jest.mock("../../../../src/components/table/ResizableTitle.tsx", () => ({
  ResizableTitle: React.forwardRef<
    HTMLTableCellElement,
    React.ThHTMLAttributes<HTMLTableCellElement> & {
      onResizeStart?: unknown;
      onResize?: unknown;
      onResizeStop?: unknown;
      width?: unknown;
      minResizeWidth?: unknown;
      maxResizeWidth?: unknown;
      resizeHandleZIndex?: unknown;
    }
  >(function ResizableTitleMock(props, ref) {
    const {
      onResizeStart,
      onResize,
      onResizeStop,
      width,
      minResizeWidth,
      maxResizeWidth,
      resizeHandleZIndex,
      ...rest
    } = props;
    void onResizeStart;
    void onResize;
    void onResizeStop;
    void width;
    void minResizeWidth;
    void maxResizeWidth;
    void resizeHandleZIndex;
    return React.createElement("th", { ref, ...rest });
  }),
}));

jest.mock("antd", () =>
  require("tests/helpers/antdMockWithLightweightTable").antdMockWithLightweightTable(),
);

jest.mock("antd/lib/table", () => ({}));
jest.mock("antd/es/table/interface", () => ({}));

jest.mock(
  "../../../../src/components/admin_tools/domains/DeploymentsTable.tsx",
  () => ({
    DeploymentsTable: () => <div data-testid="deployments-table-stub" />,
  }),
);

jest.mock(
  "../../../../src/components/admin_tools/domains/hooks/useDeploymentsForEngine.ts",
  () => ({
    useDeploymentsForEngine: () => ({
      deployments: [],
      isLoading: false,
      error: undefined,
      retry: jest.fn(),
    }),
  }),
);

const sampleEngine: Engine = {
  id: "eng-1",
  name: "engine-a",
  host: "10.0.0.1:8080",
  runningStatus: RunningStatus.RUNNING,
  ready: true,
  connected: true,
  namespace: "ns",
  restartCount: 0,
};

describe("EngineTable", () => {
  test("shows the restart count for each engine pod", () => {
    const secondEngine = {
      ...sampleEngine,
      id: "eng-2",
      name: "engine-b",
      host: "10.0.0.2:8080",
      restartCount: 2,
    };

    render(
      <EngineTable engines={[sampleEngine, secondEngine]} domainName="dom-x" />,
    );

    expect(
      screen.getByRole("columnheader", { name: "Restarts" }),
    ).toBeInTheDocument();
    const first = within(screen.getByRole("row", { name: /engine-a/ }));
    const second = within(screen.getByRole("row", { name: /engine-b/ }));
    expect(first.getByRole("cell", { name: "0" })).toBeInTheDocument();
    expect(second.getByRole("cell", { name: "2" })).toBeInTheDocument();
  });

  test("uses the nested table layout class and renders deployments when expanded", () => {
    const { container } = render(
      <EngineTable
        engines={[sampleEngine]}
        isLoading={false}
        domainName="dom-x"
      />,
    );

    const tableRoot = container.querySelector(`.${layoutStyles.nestedTable}`);
    expect(tableRoot).toBeInTheDocument();

    fireEvent.click(
      container.querySelector("tbody tr td button[type='button']")!,
    );

    expect(screen.getByTestId("deployments-table-stub")).toBeInTheDocument();
  });
});
