/**
 * @jest-environment jsdom
 */

import { render, waitFor } from "@testing-library/react";
import "@testing-library/jest-dom";

const capturedPlugins: { value: unknown[] | null } = { value: null };

jest.mock("react-markdown", () => ({
  __esModule: true,
  default: ({ rehypePlugins }: { rehypePlugins?: unknown[] }) => {
    capturedPlugins.value = rehypePlugins ?? null;
    return null;
  },
}));
jest.mock("remark-gfm", () => ({ __esModule: true, default: () => {} }));
jest.mock("rehype-raw", () => ({ __esModule: true, default: () => {} }));
jest.mock("rehype-sanitize", () => ({ __esModule: true, default: () => {} }));
jest.mock("mermaid", () => ({ __esModule: true, default: {} }));
jest.mock(
  "@lightenna/react-mermaid-diagram",
  () => ({ MermaidDiagram: () => null }),
  { virtual: true },
);
jest.mock("jszip", () => ({ __esModule: true, default: class {} }));

jest.mock("../../../src/ModalContextProvider.tsx", () => ({
  useModalContext: () => ({ closeContainingModal: jest.fn() }),
}));
jest.mock("../../../src/hooks/useNotificationService.tsx", () => ({
  useNotificationService: () => ({ requestFailed: jest.fn() }),
}));
jest.mock("../../../src/misc/download-utils.ts", () => ({
  downloadFile: jest.fn(),
}));
jest.mock("../../../src/mapper/markdown/markdown.ts", () => ({
  exportAsMarkdown: jest.fn(),
}));

const mockGetChainDetailedDesign = jest.fn();
jest.mock("../../../src/api/api.ts", () => ({
  api: {
    getChainDetailedDesign: (...args: unknown[]) =>
      mockGetChainDetailedDesign(...args),
    getElements: jest.fn().mockResolvedValue([]),
  },
}));

import rehypeRaw from "rehype-raw";
import rehypeSanitize from "rehype-sanitize";
import { DdsPreview } from "../../../src/components/modal/DdsPreview";

describe("DdsPreview", () => {
  test("should sanitize the rendered document when raw HTML is enabled", async () => {
    mockGetChainDetailedDesign.mockResolvedValue({
      document: '<img src="x" onerror="alert(1)">',
    });

    render(<DdsPreview chainId="c1" templateId="t1" fileName="dds" />);

    await waitFor(() =>
      expect(mockGetChainDetailedDesign).toHaveBeenCalledWith("c1", "t1"),
    );
    await waitFor(() => expect(capturedPlugins.value).not.toBeNull());
    expect(capturedPlugins.value).toEqual([rehypeRaw, rehypeSanitize]);
  });
});
