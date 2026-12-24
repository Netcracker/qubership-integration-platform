import { useMemo, useState } from "react";
import { Flex } from "antd";
import { message } from "../../../misc/antd-app.ts";
import { confirmAndRun } from "../../../misc/confirm-utils.tsx";
import styles from "../CommonStyle.module.css";
import ImportVariablesModal from "./ImportVariablesModal.tsx";
import { useModalsContext } from "../../../Modals.tsx";
import VariablesTable from "./VariablesTable.tsx";
import { useVariablesState } from "./useVariablesState";
import { downloadFile } from "../../../misc/download-utils.ts";
import { useNotificationService } from "../../../hooks/useNotificationService.tsx";
import { ApiResponse, Variable } from "../../../api/apiTypes.ts";
import { api } from "../../../api/api.ts";
import { ProtectedButton } from "../../../permissions/ProtectedButton.tsx";
import { hasPermissions } from "../../../permissions/funcs.ts";
import { usePermissions } from "../../../permissions/usePermissions.tsx";
import { AdminToolsHeader } from "../AdminToolsHeader.tsx";
import { TableToolbar } from "../../table/TableToolbar.tsx";
import { useVariableFilter } from "../../../hooks/filter/useVariableFilter.ts";
import { AddVariableDialog } from "./AddVariableDialog.tsx";

async function getVariables(): Promise<ApiResponse<Variable[]>> {
  return api.getCommonVariables();
}

function variableMatchesSearch(v: Variable, term: string): boolean {
  const t = term.trim().toLowerCase();
  if (!t) return true;
  return v.key.toLowerCase().includes(t) || v.value.toLowerCase().includes(t);
}

export const CommonVariables = () => {
  const { showModal } = useModalsContext();
  const [searchTerm, setSearchTerm] = useState("");
  const [selectedRowKeys, setSelectedRowKeys] = useState<string[]>([]);
  const notificationService = useNotificationService();
  const permissions = usePermissions();
  const { filterButton, matchFilters } = useVariableFilter();

  const {
    variables,
    isAddingNew,
    isLoading,
    editingKey,
    editingValue,
    onStartEditing,
    onChangeEditingValue,
    onCancelEditing,
    onConfirmEdit,
    onDelete,
    onAdd,
    onExport,
    fetchVariables,
  } = useVariablesState({
    getVariables,
    createVariable: (variable) => api.createCommonVariable(variable),
    updateVariable: (variable) => api.updateCommonVariable(variable),
    deleteVariables: (keys) => api.deleteCommonVariables(keys),
    exportVariables: async (keys) => {
      try {
        downloadFile(await api.exportVariables(keys, true));
        return true;
      } catch (error) {
        notificationService.requestFailed("Failed to export variables", error);
        return false;
      }
    },
  });

  const filteredVariables = useMemo(
    () =>
      variables
        .filter((v) => variableMatchesSearch(v, searchTerm))
        .filter((v) => matchFilters(v)),
    [variables, searchTerm, matchFilters],
  );

  const onDeleteSelected = async () => {
    try {
      const success = await api.deleteCommonVariables(selectedRowKeys);
      if (success) {
        message.success("Deleted selected variables");
        setSelectedRowKeys([]);
        await fetchVariables();
      } else {
        message.error("Failed to delete selected variables");
      }
    } catch (error) {
      console.error("Error deleting selected variables:", error);
      message.error("Failed to delete selected variables");
    }
  };

  return (
    <Flex vertical className={styles["container"]}>
      <AdminToolsHeader
        title="Common Variables"
        toolbar={
          <TableToolbar
            refresh={{
              onRefresh: fetchVariables,
              loading: isLoading,
              disabled: editingKey !== null || isAddingNew,
            }}
            variant="admin"
            search={{
              value: searchTerm,
              onChange: setSearchTerm,
              placeholder: "Search variables",
            }}
            filterButton={filterButton}
            actions={
              <>
                <ProtectedButton
                  require={{ commonVariable: ["export"] }}
                  tooltipProps={{
                    title: "Export selected variables",
                    placement: "bottom",
                  }}
                  buttonProps={{
                    iconName: "cloudDownload",
                    onClick: () => {
                      if (!selectedRowKeys.length) return;
                      void onExport(selectedRowKeys);
                    },
                    disabled: !selectedRowKeys.length,
                  }}
                />
                <ProtectedButton
                  require={{ commonVariable: ["import"] }}
                  tooltipProps={{
                    title: "Import variables",
                    placement: "bottom",
                  }}
                  buttonProps={{
                    iconName: "cloudUpload",
                    onClick: () =>
                      showModal({
                        component: (
                          <ImportVariablesModal
                            onSuccess={() => void fetchVariables()}
                          />
                        ),
                      }),
                  }}
                />
                <ProtectedButton
                  require={{ commonVariable: ["delete"] }}
                  tooltipProps={{
                    title: "Delete selected variables",
                    placement: "bottom",
                  }}
                  buttonProps={{
                    iconName: "delete",
                    onClick: () => {
                      if (!selectedRowKeys.length) return;
                      confirmAndRun({
                        title: `Delete ${selectedRowKeys.length} selected variable(s)?`,
                        content: `Are you sure you want to delete ${selectedRowKeys.length} variables(s)?`,
                        onOk: onDeleteSelected,
                        okText: "Delete",
                      });
                    },
                    disabled: !selectedRowKeys.length,
                  }}
                />
                <ProtectedButton
                  require={{ commonVariable: ["create"] }}
                  tooltipProps={{}}
                  buttonProps={{
                    type: "primary",
                    children: "Add Variable",
                    "data-testid": "common-variables-add",
                    onClick: () =>
                      showModal({
                        component: (
                          <AddVariableDialog
                            onSubmit={(kv) => onAdd(kv.key, kv.value)}
                          />
                        ),
                      }),
                  }}
                />
              </>
            }
          />
        }
      />
      <VariablesTable
        flex
        loading={isLoading}
        variables={filteredVariables}
        isAddingNew={isAddingNew}
        selectedKeys={selectedRowKeys}
        onSelectedChange={setSelectedRowKeys}
        editingKey={editingKey}
        editingValue={editingValue}
        onStartEditing={onStartEditing}
        onChangeEditingValue={onChangeEditingValue}
        onCancelEditing={onCancelEditing}
        onConfirmEdit={(key, value) => void onConfirmEdit(key, value)}
        onDelete={(key) => void onDelete(key)}
        onAdd={(key, value) => void onAdd(key, value)}
        enableKeySort
        enableValueSort
        isValueHidden={false}
        enableEdit={hasPermissions(permissions, { commonVariable: ["update"] })}
        enableDelete={hasPermissions(permissions, {
          commonVariable: ["delete"],
        })}
      />
    </Flex>
  );
};
