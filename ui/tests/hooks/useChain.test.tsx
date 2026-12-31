/** @jest-environment jsdom */
import { act, renderHook, waitFor } from "@testing-library/react";
import { useChain } from "../../src/hooks/useChain.tsx";
import { RestApiError, type Chain } from "../../src/api/apiTypes.ts";
import { ResourceRecoveryCancelledError } from "../../src/api/rest/vscodeExtensionApi.ts";
const mockGet = jest.fn();
const mockNotifications = { requestFailed: jest.fn() };
jest.mock("../../src/api/api.ts", () => ({
  api: { getChain: (...args: unknown[]) => mockGet(...args) },
}));
jest.mock("../../src/hooks/useNotificationService.tsx", () => ({
  useNotificationService: () => mockNotifications,
}));
const chain = (name: string) => ({ id: "a", name }) as Chain;
beforeEach(() => {
  jest.clearAllMocks();
});
it("loads the initial chain once when StrictMode replays effects", async () => {
  mockGet.mockResolvedValue(chain("Current"));
  const view = renderHook(() => useChain("a"), {
    reactStrictMode: true,
  });
  await waitFor(() => expect(view.result.current.chain?.name).toBe("Current"));
  expect(mockGet).toHaveBeenCalledTimes(1);
});
it("loads the new chain when the chain id changes", async () => {
  mockGet
    .mockResolvedValueOnce(chain("Current"))
    .mockResolvedValueOnce(chain("Next"));
  const view = renderHook(({ chainId }) => useChain(chainId), {
    initialProps: { chainId: "a" },
    reactStrictMode: true,
  });
  await waitFor(() => expect(view.result.current.chain?.name).toBe("Current"));

  view.rerender({ chainId: "b" });

  await waitFor(() => expect(view.result.current.chain?.name).toBe("Next"));
  expect(mockGet).toHaveBeenNthCalledWith(1, "a");
  expect(mockGet).toHaveBeenNthCalledWith(2, "b");
});
it("preserves the current chain when a background read fails", async () => {
  mockGet.mockResolvedValueOnce(chain("Current"));
  const view = renderHook(() => useChain("a"));
  await waitFor(() => expect(view.result.current.chain?.name).toBe("Current"));
  mockGet.mockRejectedValueOnce(new Error("offline"));
  await act(async () => {
    await expect(view.result.current.getChain(true)).rejects.toThrow("offline");
  });
  expect(view.result.current.chain?.name).toBe("Current");
  expect(view.result.current.error).toBeNull();
});
it("does not overwrite fresh data with a late initial response", async () => {
  let finish: (value: Chain) => void = () => undefined;
  mockGet.mockReturnValueOnce(
    new Promise<Chain>((resolve) => {
      finish = resolve;
    }),
  );
  const view = renderHook(() => useChain("a"));
  mockGet.mockResolvedValueOnce(chain("New"));
  await act(async () => {
    view.result.current.setChain(await view.result.current.getChain(true));
  });
  await act(async () => finish(chain("Old")));
  expect(view.result.current.chain?.name).toBe("New");
});
it("clears an initial missing-chain error after a successful background retry", async () => {
  mockGet.mockRejectedValueOnce(new RestApiError("missing", 404));
  const view = renderHook(() => useChain("a"));
  await waitFor(() => expect(view.result.current.error).not.toBeNull());
  mockGet.mockResolvedValueOnce(chain("Recovered"));
  await act(async () => {
    view.result.current.setChain(await view.result.current.getChain(true));
  });
  expect(view.result.current.chain?.name).toBe("Recovered");
  expect(view.result.current.error).toBeNull();
});
it("exposes the missing resource after dismissing recovery", async () => {
  const error = new ResourceRecoveryCancelledError({
    name: "ResourceRecoveryCancelledError",
    message: 'Resource "script.groovy" is missing.',
  });
  mockGet.mockRejectedValueOnce(error);
  const view = renderHook(() => useChain("a"));

  await waitFor(() => expect(view.result.current.isLoading).toBe(false));
  expect(view.result.current.error).toBe(error);
  expect(mockNotifications.requestFailed).not.toHaveBeenCalled();
});
