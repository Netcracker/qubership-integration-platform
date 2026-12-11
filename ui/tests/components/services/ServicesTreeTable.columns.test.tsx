/**
 * @jest-environment jsdom
 */
import { beforeEach, describe, it, expect, jest } from "@jest/globals";
import { act, fireEvent, render, screen, within } from "@testing-library/react";
import "@testing-library/jest-dom";
import { MemoryRouter } from "react-router-dom";
import { api } from "../../../src/api/api";

jest.mock("../../../src/api/api", () => ({
  api: { getOperationInfo: jest.fn() },
}));

jest.mock("../../../src/api/rest/vscodeExtensionApi", () => ({
  isVsCode: false,
  VSCodeExtensionApi: class {},
}));

jest.mock("../../../src/hooks/useSyntaxHighlighterTheme", () => ({
  useSyntaxHighlighterTheme: () => ({}),
}));

jest.mock("../../../src/hooks/useNotificationService", () => ({
  useNotificationService: () => ({ error: jest.fn() }),
}));

jest.mock("../../../src/icons/IconProvider.tsx", () => ({
  OverridableIcon: ({ name }: { name: string }) => (
    <span data-testid={`icon-${name}`}>{name}</span>
  ),
}));

import {
  allServicesTreeTableColumns,
  getNameColumnRender,
  ServiceEntity,
} from "../../../src/components/services/ServicesTreeTable";
import {
  IntegrationSystem,
  IntegrationSystemType,
  OperationInfo,
  SpecificationGroup,
  SystemOperation,
} from "../../../src/api/apiTypes";

const renderUsedBy = (record: ServiceEntity) => {
  const column = allServicesTreeTableColumns.find(
    (col) => col.key === "usedBy",
  );
  render(<>{column?.render?.(undefined, record, 0)}</>);
};

const service = (chains?: { id: string; name: string }[]) =>
  ({
    id: "s1",
    name: "Payments",
    type: IntegrationSystemType.EXTERNAL,
    chains,
  }) as unknown as IntegrationSystem;

const specificationGroup = (chains?: { id: string; name: string }[]) =>
  ({
    id: "g1",
    name: "Payments API",
    systemId: "s1",
    synchronization: false,
    specifications: [],
    chains,
  }) as unknown as SpecificationGroup;

describe("Used by column", () => {
  it("shows the chain usage of a service, like the specification group below it", () => {
    renderUsedBy(service([{ id: "c1", name: "Alpha" }]));
    expect(screen.getByText(/1 chain/)).toBeInTheDocument();
  });

  it("shows the empty state for a service no chain uses", () => {
    renderUsedBy(service([]));
    expect(screen.getByText("No chains")).toBeInTheDocument();
  });

  it("still shows the chain usage of a specification group", () => {
    renderUsedBy(specificationGroup([{ id: "c1", name: "Alpha" }]));
    expect(screen.getByText(/1 chain/)).toBeInTheDocument();
  });
});

describe("Operation name column", () => {
  beforeEach(() => {
    jest.mocked(api.getOperationInfo).mockReset();
  });

  it.each(["earlier", "later"])(
    "keeps the reopened operation when the closed request fails %s",
    async (order) => {
      const operation: SystemOperation = {
        id: "list-orders",
        name: "Orders",
        path: "/orders",
        method: "GET",
        modelId: "orders",
        chains: [],
      };
      let rejectClosed!: (error: Error) => void;
      let resolveOpen!: (info: OperationInfo) => void;
      jest
        .mocked(api.getOperationInfo)
        .mockReturnValueOnce(
          new Promise((_, reject) => {
            rejectClosed = reject;
          }),
        )
        .mockReturnValueOnce(
          new Promise((resolve) => {
            resolveOpen = resolve;
          }),
        );
      render(
        <MemoryRouter>
          {getNameColumnRender()(undefined, operation)}
        </MemoryRouter>,
      );
      fireEvent.click(screen.getByText(operation.name));
      const first = await screen.findByRole("dialog", {
        name: /Operation info/,
      });
      fireEvent.click(within(first).getByRole("button", { name: "close" }));
      fireEvent.click(screen.getByText(operation.name));

      const failClosed = () => rejectClosed(new Error("Closed request failed"));
      const finishOpen = () =>
        resolveOpen({
          id: "list-orders",
          specification: { operationId: "list-orders" },
          requestSchema: {},
          responseSchemas: {},
        });
      if (order === "earlier") {
        await act(async () => {
          failClosed();
        });
        await act(async () => {
          finishOpen();
        });
      } else {
        await act(async () => {
          finishOpen();
        });
        await act(async () => {
          failClosed();
        });
      }

      const reopened = screen.getByRole("dialog", { name: /Operation info/ });
      expect(
        within(reopened).getByRole("tab", { name: "Operation definition" }),
      ).toBeInTheDocument();
      expect(
        within(reopened).getByRole("tab", { name: "Response schemas" }),
      ).toBeInTheDocument();
      expect(within(reopened).getByText(/list-orders/)).toBeInTheDocument();
      expect(within(reopened).queryByRole("alert")).toBeNull();
    },
  );

  it("shows the missing source path and operation ID in the details dialog", async () => {
    const operation: SystemOperation = {
      id: "list-orders",
      name: "Orders",
      path: "/orders",
      method: "GET",
      modelId: "orders",
      chains: [],
    };
    const diagnostic =
      'Cannot extract schemas from "source-orders/orders.yaml" for operation list-orders: File not found';
    jest
      .mocked(api.getOperationInfo)
      .mockRejectedValueOnce(new Error(diagnostic));
    render(
      <MemoryRouter>
        {getNameColumnRender()(undefined, operation)}
      </MemoryRouter>,
    );
    fireEvent.click(screen.getByText(operation.name));

    const dialog = await screen.findByRole("dialog", {
      name: /Operation info/,
    });
    expect(await within(dialog).findByRole("alert")).toHaveTextContent(
      diagnostic,
    );
  });
});
