/**
 * @jest-environment jsdom
 */
import { describe, it, expect, jest } from "@jest/globals";
import { fireEvent, render, screen, waitFor } from "@testing-library/react";
import "@testing-library/jest-dom";

jest.mock("../../../src/api/api", () => ({ api: {} }));

jest.mock("../../../src/api/rest/vscodeExtensionApi", () => ({
  isVsCode: false,
  VSCodeExtensionApi: class {},
}));

jest.mock("../../../src/icons/IconProvider.tsx", () => ({
  OverridableIcon: ({ name }: { name: string }) => (
    <span data-testid={`icon-${name}`}>{name}</span>
  ),
}));

jest.mock("../../../src/hooks/useNotificationService.tsx", () => ({
  useNotificationService: () => ({ requestFailed: jest.fn() }),
}));

import {
  allServicesTreeTableColumns,
  useServicesTreeTable,
  ServiceEntity,
} from "../../../src/components/services/ServicesTreeTable";
import {
  IntegrationSystem,
  IntegrationSystemType,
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

const LabelsHarness: React.FC<{
  record: ServiceEntity;
  onUpdateLabels?: (record: ServiceEntity, labels: string[]) => Promise<void>;
}> = ({ record, onUpdateLabels = async () => {} }) => {
  const { tableElement } = useServicesTreeTable({
    dataSource: [record],
    rowKey: "id",
    columns: ["labels"],
    allColumns: ["labels"],
    defaultVisibleKeys: ["labels"],
    onUpdateLabels,
  });
  return <>{tableElement}</>;
};

describe("Labels column", () => {
  it("saves labels for a service", async () => {
    const record = {
      ...service(),
      labels: [{ name: "reviewed", technical: false }],
    };
    const onUpdateLabels =
      jest.fn<(record: ServiceEntity, labels: string[]) => Promise<void>>();
    onUpdateLabels.mockResolvedValue(undefined);
    render(<LabelsHarness record={record} onUpdateLabels={onUpdateLabels} />);

    fireEvent.click(screen.getByText("reviewed"));
    const input = screen.getByRole("combobox");
    fireEvent.change(input, { target: { value: "new-label" } });
    fireEvent.keyDown(input, { key: "Enter", which: 13, keyCode: 13 });

    await waitFor(() =>
      expect(onUpdateLabels).toHaveBeenCalledWith(record, [
        "reviewed",
        "new-label",
      ]),
    );
  });

  it("keeps operation labels read-only", () => {
    const operation = {
      id: "op-1",
      name: "Get users",
      method: "GET",
      path: "/users",
      modelId: "spec-1",
      chains: [],
      labels: [{ name: "reviewed", technical: false }],
    } as SystemOperation;
    render(<LabelsHarness record={operation} />);

    expect(screen.getByText("reviewed")).toBeInTheDocument();
    expect(screen.queryByRole("button")).not.toBeInTheDocument();
  });
});
