import { Button } from "antd";
import { ErrorDetails } from "../components/modal/ErrorDetails";
import { useModalsContext } from "../Modals";
import {
  NotificationItem,
  useNotificationLog,
} from "../components/notifications/contexts/NotificationLogContext.tsx";
import { type ReactNode, useCallback, useEffect, useMemo, useRef } from "react";
import { ApiError } from "../api/apiTypes.ts";
import { useNotificationApi } from "../components/notifications/contexts/NotificationApiContext.tsx";
import { api } from "../api/api.ts";
import { VSCodeExtensionApi } from "../api/rest/vscodeExtensionApi.ts";
import { getErrorMessage } from "../misc/error-utils.ts";

/** In a VS Code webview the workbench shows the notification, not the page's antd host. */
const isNativeNotification = api instanceof VSCodeExtensionApi;

/** Joins the parts a native message can carry, dropping repeats such as an exception echoing the description. */
function describeNative(
  description: string | undefined,
  exception?: unknown,
): string | undefined {
  const errorMessage =
    exception === undefined ? "" : getErrorMessage(exception, "");
  const parts = [description ?? "", errorMessage].filter(
    (part) => part.trim().length > 0,
  );
  return parts.length > 0 ? [...new Set(parts)].join(" — ") : undefined;
}

/** Whether the details modal has anything to show beyond the message already in the notification text. */
function hasErrorDetails(error: unknown): boolean {
  return (
    Boolean((error as ApiError)?.responseBody) ||
    getErrorMessage(error, "").length > 0
  );
}

type DescriptionWithDetailsProps = {
  description: string;
  showDetails: () => void;
};

const NotificationDescriptionWithDetails = (
  input: DescriptionWithDetailsProps,
) => {
  return (
    <div>
      <div>{input.description}</div>
      <div>
        <a onClick={input.showDetails}>Show Details</a>
      </div>
    </div>
  );
};

interface NotificationService {
  requestFailed(
    description: string,
    exception: unknown,
    retry?: () => void,
  ): void;

  errorWithDetails(
    message: string,
    description: string,
    exception: unknown,
  ): void;

  error(message: string, description?: ReactNode): void;

  info(message: string, description?: ReactNode): void;
  warning(message: string, description?: ReactNode, retry?: () => void): void;
}

export const useNotificationService = (): NotificationService => {
  const { showModal } = useModalsContext();
  const { addToHistory } = useNotificationLog();
  const notificationApi = useNotificationApi();
  const addToHistoryRef = useRef(addToHistory);

  useEffect(() => {
    addToHistoryRef.current = addToHistory;
  }, [addToHistory]);

  const showDetailsClick = useCallback(
    (error: unknown) => {
      const data = (error as ApiError)?.responseBody;
      // In the extension the error body is what the bridge sent, not a catalog response.
      const raw = (
        error as { rawError?: { message?: string; stack?: string } }
      )?.rawError;

      showModal({
        component: (
          <ErrorDetails
            service={data?.serviceName ?? ""}
            timestamp={data?.errorDate ?? ""}
            message={
              data?.errorMessage ?? raw?.message ?? getErrorMessage(error, "")
            }
            stacktrace={data?.stacktrace ?? raw?.stack ?? ""}
          />
        ),
      });
    },
    [showModal],
  );

  const buildInfoNotification = useCallback(
    (message: string, description?: ReactNode): NotificationItem => ({
      type: "info",
      message: message,
      description: description,
    }),
    [],
  );

  const buildWarningNotification = useCallback(
    (message: string, description?: ReactNode): NotificationItem => ({
      type: "warning",
      message: message,
      description: description,
    }),
    [],
  );

  const buildErrorNotification = useCallback(
    (
      message: string,
      description: string,
      error: unknown,
    ): NotificationItem => ({
      type: "error",
      message: message,
      description: (
        <NotificationDescriptionWithDetails
          description={description}
          showDetails={() => showDetailsClick(error)}
        />
      ),
    }),
    [showDetailsClick],
  );

  /**
   * Shows `item` through the workbench in a VS Code webview. Only a string description crosses the
   * bridge: the JSX wrappers above render in the page, not in the native message.
   */
  const showNative = useCallback(
    (
      item: NotificationItem,
      description: string | undefined,
      error?: unknown,
    ): boolean => {
      if (!isNativeNotification) return false;
      if (typeof item.message !== "string" || item.message.length === 0) {
        return false;
      }
      const nativeApi = api as VSCodeExtensionApi;
      const withDetails = error !== undefined && hasErrorDetails(error);
      nativeApi.showNotification(
        {
          level: item.type ?? "info",
          message: item.message,
          description,
          showDetails: withDetails,
        },
        withDetails ? () => showDetailsClick(error) : undefined,
      );
      return true;
    },
    [showDetailsClick],
  );

  return useMemo(
    () => ({
      requestFailed: (
        description: string,
        error: unknown,
        retry?: () => void,
      ) => {
        const item = buildErrorNotification(
          "Request failed",
          description,
          error,
        );
        if (retry) {
          const details = item.description;
          item.description = (
            <>
              {details}
              <div>
                <Button type="link" onClick={retry}>
                  Retry refresh
                </Button>
              </div>
            </>
          );
        }
        addToHistory(item);
        if (!showNative(item, describeNative(description, error), error)) {
          notificationApi.error(item);
        }
      },
      errorWithDetails: (
        message: string,
        description: string,
        error: unknown,
      ) => {
        const item = buildErrorNotification(message, description, error);
        addToHistory(item);
        if (!showNative(item, describeNative(description, error), error)) {
          notificationApi.error(item);
        }
      },
      error: (message: string, description?: ReactNode) => {
        const item: NotificationItem = {
          type: "error",
          message,
          description,
        };
        addToHistory(item);
        if (
          !showNative(
            item,
            typeof description === "string" ? description : undefined,
          )
        ) {
          notificationApi.error(item);
        }
      },
      info: (message: string, description?: ReactNode) => {
        const item = buildInfoNotification(message, description);
        addToHistory(item);
        if (
          !showNative(
            item,
            typeof description === "string" ? description : undefined,
          )
        ) {
          notificationApi.info(item);
        }
      },
      warning: (
        message: string,
        description?: ReactNode,
        retry?: () => void,
      ) => {
        const item = buildWarningNotification(message, description);
        if (retry)
          item.description = (
            <>
              {description}
              <div>
                <Button type="link" onClick={retry}>
                  Retry refresh
                </Button>
              </div>
            </>
          );
        addToHistory(item);
        if (
          !showNative(
            item,
            typeof description === "string" ? description : undefined,
          )
        ) {
          notificationApi.warning(item);
        }
      },
    }),
    [
      addToHistory,
      buildErrorNotification,
      buildInfoNotification,
      buildWarningNotification,
      notificationApi,
      showNative,
    ],
  );
};
