import vscode from "vscode";
import type { WebviewPanel } from "vscode";

/** The item the workbench offers under an error notification; the webview opens its details modal. */
export const SHOW_DETAILS = "Show Details";

const MAX_TEXT_LENGTH = 2000;
const LEVELS = ["info", "warning", "error"] as const;
type NotificationLevel = (typeof LEVELS)[number];

type NativeNotification = {
  level: NotificationLevel;
  message: string;
  description?: string;
  showDetails: boolean;
};

function truncate(text: string): string {
  return text.length > MAX_TEXT_LENGTH ? text.slice(0, MAX_TEXT_LENGTH) : text;
}

/** Reads what the webview sent, which is untyped on this side of the bridge. */
function parseNotification(payload: unknown): NativeNotification | undefined {
  const candidate = (payload ?? {}) as Record<string, unknown>;
  if (typeof candidate.message !== "string" || candidate.message.length === 0) {
    return undefined;
  }
  const level = LEVELS.includes(candidate.level as NotificationLevel)
    ? (candidate.level as NotificationLevel)
    : "info";
  return {
    level,
    message: truncate(candidate.message),
    description:
      typeof candidate.description === "string" &&
      candidate.description.length > 0
        ? truncate(candidate.description)
        : undefined,
    showDetails: candidate.showDetails === true,
  };
}

function showNative(
  level: NotificationLevel,
  text: string,
  actions: string[],
) {
  switch (level) {
    case "error":
      return vscode.window.showErrorMessage(text, ...actions);
    case "warning":
      return vscode.window.showWarningMessage(text, ...actions);
    default:
      return vscode.window.showInformationMessage(text, ...actions);
  }
}

/**
 * Shows a webview's notification through the workbench. The answer is not awaited: the webview
 * fires and forgets, and the workbench keeps the message until the user dismisses it.
 */
export function showNotification(
  payload: unknown,
  panel: WebviewPanel | undefined,
  requestId: string,
): void {
  const notification = parseNotification(payload);
  if (!notification) {
    return;
  }

  const text = notification.description
    ? `${notification.message}: ${notification.description}`
    : notification.message;
  const actions =
    notification.showDetails && panel ? [SHOW_DETAILS] : [];

  // The click may arrive after the panel is closed: reading `webview` on a disposed panel throws.
  void showNative(notification.level, text, actions).then((choice) => {
    if (choice !== SHOW_DETAILS || !panel) {
      return;
    }
    try {
      void panel.webview
        .postMessage({
          type: "notificationAction",
          payload: { id: requestId, action: "details" },
        })
        .then(undefined, () => undefined);
    } catch {
      // A disposed panel throws on `webview`; the click then has nowhere to go.
    }
  });
}
