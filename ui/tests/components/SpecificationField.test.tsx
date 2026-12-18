/** @jest-environment jsdom */
import React from "react";
import { expect, it, jest } from "@jest/globals";
import { render, waitFor } from "@testing-library/react";
import SpecificationField from "../../src/components/modal/chain_element/field/select/SpecificationField";
import { api } from "../../src/api/api";
import * as host from "../../src/api/rest/vscodeExtensionApi";

jest.mock("../../src/api/api", () => ({
  api: {
    getApiSpecifications: jest.fn(),
    getLatestApiSpecification: jest.fn(),
  },
}));
jest.mock("../../src/api/rest/vscodeExtensionApi", () => ({
  __esModule: true,
  isVsCode: true,
}));
jest.mock("../../src/hooks/useNotificationService", () => {
  const notifications = {};
  return { useNotificationService: () => notifications };
});
jest.mock(
  "../../src/components/modal/chain_element/field/select/SelectAndNavigateField",
  () => ({ SelectAndNavigateField: () => null }),
);

it.each([true, false])(
  "selects the latest version with isVsCode=%s",
  async (extension) => {
    Object.assign(host, { isVsCode: extension });
    const groups = [
      { id: "one", specifications: [{ id: "old" }] },
      {
        id: "two",
        specifications: [
          { id: "latest", createdWhen: 3 },
          { id: "tie", createdWhen: 3 },
        ],
      },
    ];
    jest
      .mocked(api.getApiSpecifications)
      .mockResolvedValue(
        groups as Awaited<ReturnType<typeof api.getApiSpecifications>>,
      );
    jest
      .mocked(api.getLatestApiSpecification)
      .mockResolvedValue(
        groups[0].specifications[0] as Awaited<
          ReturnType<typeof api.getLatestApiSpecification>
        >,
      );
    const updateContext = jest.fn();
    const props = {
      registry: {
        formContext: { integrationSystemId: "service", updateContext },
      },
      uiSchema: {},
      schema: {},
    } as unknown as React.ComponentProps<typeof SpecificationField>;
    render(<SpecificationField {...props} />);
    await waitFor(() => expect(updateContext).toHaveBeenCalled());
    expect(api.getLatestApiSpecification).toHaveBeenCalledTimes(
      extension ? 0 : 1,
    );
    expect(updateContext).toHaveBeenCalledWith(
      expect.objectContaining({
        integrationSpecificationId: extension ? "latest" : "old",
        integrationSpecificationGroupId: extension ? "two" : "one",
      }),
    );
  },
);
