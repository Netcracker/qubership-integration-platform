/** @jest-environment jsdom */
import { RestApiError } from "../../src/api/apiTypes.ts";
import {
  ResourceRecoveryCancelledError,
  VSCodeExtensionApi,
  type VSCodeMessage,
} from "../../src/api/rest/vscodeExtensionApi.ts";

type WebviewWindow = Window & { acquireVsCodeApi?: unknown };

describe("VSCodeExtensionApi chain errors", () => {
  const postMessage = jest.fn<void, [{ data: VSCodeMessage<string> }]>();
  let api: VSCodeExtensionApi;

  beforeAll(() => {
    (window as WebviewWindow).acquireVsCodeApi = () => ({ postMessage });
    api = new VSCodeExtensionApi();
  });

  afterAll(() => {
    delete (window as WebviewWindow).acquireVsCodeApi;
  });

  function getChainWithError(error: Error) {
    const request = api.getChain("chain-1");
    const { requestId, type } = postMessage.mock.calls[0][0].data;
    window.dispatchEvent(
      new MessageEvent("message", { data: { requestId, type, error } }),
    );
    return request;
  }

  it("preserves a resource recovery cancellation and its message", async () => {
    const error = {
      name: "ResourceRecoveryCancelledError",
      message: 'Resource "script.groovy" is missing.',
    };
    const request = getChainWithError(error);

    await expect(request).rejects.toBeInstanceOf(
      ResourceRecoveryCancelledError,
    );
    await expect(request).rejects.toThrow(error.message);
  });

  it.each([
    ["Could not read the file", "Could not read the file"],
    ["", "Unknown error happened on VSCode Extension side"],
  ])(
    "reports an ordinary extension error with message %p",
    async (message, expectedMessage) => {
      const request = getChainWithError({ name: "Error", message });

      await expect(request).rejects.toMatchObject({
        name: RestApiError.name,
        message: expectedMessage,
      });
    },
  );
});
