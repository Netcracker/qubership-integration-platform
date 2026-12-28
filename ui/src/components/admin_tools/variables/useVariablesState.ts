import { useCallback, useEffect, useState } from "react";
import { useNotificationService } from "../../../hooks/useNotificationService";
import { ApiResponse, Variable } from "../../../api/apiTypes.ts";

export const NEW_VARIABLE_KEY = "__new__";

type UseVariablesStateParams = {
  getVariables: () => Promise<ApiResponse<Variable[]>>;
  createVariable: (v: Variable) => Promise<ApiResponse<string[]>>;
  updateVariable: (v: Variable) => Promise<ApiResponse<Variable>>;
  deleteVariables: (keys: string[]) => Promise<boolean>;
  exportVariables?: (keys: string[]) => Promise<boolean>;
};

export const useVariablesState = ({
  getVariables,
  createVariable,
  updateVariable,
  deleteVariables,
  exportVariables,
}: UseVariablesStateParams) => {
  const [variables, setVariables] = useState<Variable[]>([]);
  const [selectedRowKeys, setSelectedRowKeys] = useState<string[]>([]);
  const [editingKey, setEditingKey] = useState<string | null>(null);
  const [editingValue, setEditingValue] = useState("");
  const [isAddingNew, setIsAddingNew] = useState(false);
  const [isLoading, setIsLoading] = useState(true);

  const notificationService = useNotificationService();

  const fetchVariables = useCallback(async () => {
    setIsLoading(true);
    try {
      const response = await getVariables();
      if (response.success) {
        setVariables(response.data as Variable[]);
      } else {
        notificationService.requestFailed(
          "Failed to load variables",
          response.error,
        );
      }
    } catch (error) {
      notificationService.requestFailed("Failed to load variables", error);
    } finally {
      setIsLoading(false);
    }
  }, [getVariables, notificationService]);

  useEffect(() => {
    void fetchVariables();
  }, [fetchVariables]);

  const startEditing = useCallback((key: string, value: string) => {
    setEditingKey(key);
    setEditingValue(value);
  }, []);

  const cancelEditing = useCallback(() => {
    if (editingKey === null) {
      setIsAddingNew(false);
    }
    setEditingKey(null);
    setEditingValue("");
  }, [editingKey]);

  const confirmEdit = useCallback(
    async (key: string, newValue: string) => {
      let response: ApiResponse<Variable>;
      try {
        response = await updateVariable({ key, value: newValue });
      } catch (error) {
        notificationService.requestFailed("Failed to update variable", error);
        throw error;
      }
      if (!response.success) {
        const errorMessage =
          response.error?.responseBody.errorMessage ||
          "Failed to update variable";
        notificationService.requestFailed(errorMessage, response.error);
        throw new Error(errorMessage);
      }
      notificationService.info("Variable updated");
      cancelEditing();
      setVariables((prev) =>
        prev.map((v) => (v.key === key ? { key, value: newValue } : v)),
      );
    },
    [cancelEditing, notificationService, updateVariable],
  );

  const removeVariables = useCallback((keys: string[]) => {
    setVariables((prev) => prev.filter((v) => !keys.includes(v.key)));
    setSelectedRowKeys((prev) => prev.filter((key) => !keys.includes(key)));
  }, []);

  const deleteVariable = useCallback(
    async (key: string) => {
      try {
        const success = await deleteVariables([key]);
        if (success) {
          notificationService.info(`Deleted ${key}`);
          removeVariables([key]);
        } else {
          notificationService.requestFailed(`Failed to delete ${key}`, {
            message: "Operation failed",
          });
        }
      } catch (error) {
        notificationService.requestFailed(`Failed to delete ${key}`, error);
      }
    },
    [deleteVariables, removeVariables, notificationService],
  );

  const addVariable = useCallback(
    async (key: string, value: string) => {
      if (key === NEW_VARIABLE_KEY) {
        notificationService.info(
          `Cannot save variable with key '${NEW_VARIABLE_KEY}'`,
          "This key is reserved.",
        );
        return;
      }
      let response: ApiResponse<string[]>;
      try {
        response = await createVariable({ key, value });
      } catch (error) {
        notificationService.requestFailed("Failed to add variable", error);
        throw error;
      }
      if (!response.success) {
        const errorMessage =
          response.error?.responseBody.errorMessage || "Failed to add variable";
        notificationService.requestFailed(errorMessage, response.error);
        throw new Error(errorMessage);
      }
      notificationService.info("Variable added");
      setIsAddingNew(false);
      setVariables((prev) => [
        { key, value },
        ...prev.filter((v) => v.key !== key),
      ]);
    },
    [createVariable, notificationService],
  );

  const handleExport = useCallback(
    async (keys: string[]) => {
      if (!exportVariables) return;
      try {
        if (await exportVariables(keys)) {
          notificationService.info("Exported");
        }
      } catch (error) {
        notificationService.requestFailed("Failed to export", error);
      }
    },
    [exportVariables, notificationService],
  );

  return {
    variables,
    selectedRowKeys,
    setSelectedRowKeys,
    removeVariables,
    editingKey,
    editingValue,
    isAddingNew,
    isLoading,
    setIsAddingNew,
    onStartEditing: startEditing,
    onChangeEditingValue: setEditingValue,
    onCancelEditing: cancelEditing,
    onConfirmEdit: confirmEdit,
    onDelete: deleteVariable,
    onAdd: addVariable,
    onExport: handleExport,
    fetchVariables,
  };
};
