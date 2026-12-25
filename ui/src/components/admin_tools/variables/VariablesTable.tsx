import React, { useRef, useEffect } from "react";
import { Input, Button, Table, TableProps } from "antd";
import type { InputRef } from "antd";
import "./Resizable.css";
import { NEW_VARIABLE_KEY } from "./useVariablesState";
import styles from "./VariablesTable.module.css";
import { Variable } from "../../../api/apiTypes.ts";
import { OverridableIcon } from "../../../icons/IconProvider.tsx";
import { attachResizeToColumns } from "../../table/useTableColumnResize.tsx";
import { useTableConfiguration } from "../../table/useTableConfiguration.tsx";
import {
  createActionsSizing,
  DEFAULT_ACTIONS_COLUMN_WIDTH,
} from "../../table/actionsColumn.ts";
import { confirmAndRun } from "../../../misc/confirm-utils.tsx";
import { ProtectedButton } from "../../../permissions/ProtectedButton.tsx";
import { InlineEdit } from "../../InlineEdit.tsx";
import { TextAreaValueEdit } from "../../table/TextAreaValueEdit.tsx";

interface VariablesTableProps {
  variables: Variable[];
  selectedKeys: string[];
  onSelectedChange: (keys: string[]) => void;
  isValueHidden: boolean;
  isAddingNew: boolean;
  enableCreate?: boolean;
  onCreate?: () => void;
  onAdd: (key: string, value: string) => void;
  onDelete: (key: string) => void;
  onStartEditing: (key: string, value: string) => void;
  onCancelEditing: () => void;
  editingKey: string | null;
  editingValue: string;
  onChangeEditingValue: (value: string) => void;
  onConfirmEdit: (key: string, newValue: string) => Promise<void> | void;
  enableKeySort?: boolean;
  enableValueSort?: boolean;
  calculateScrollHeight?: () => number;
  flex?: boolean;
  enableEdit?: boolean;
  enableDelete?: boolean;
  storageKey?: string;
  loading?: boolean;
}

const VariableValue: React.FC<{ hidden: boolean; value?: string }> = ({
  hidden,
  value,
}) => (
  <div className={styles["value-text"]}>
    {hidden
      ? "*****"
      : `${value?.split("\n")[0]}${value?.includes("\n") || (value?.length ?? 0) > 40 ? "..." : ""}`}
  </div>
);

const VariablesTable: React.FC<VariablesTableProps> = ({
  variables,
  selectedKeys,
  onSelectedChange,
  isValueHidden,
  isAddingNew,
  enableCreate,
  onCreate,
  onAdd,
  onDelete,
  onConfirmEdit,
  enableKeySort,
  enableValueSort,
  flex,
  enableEdit = true,
  enableDelete = true,
  loading,
  storageKey = "commonVariablesTable",
}) => {
  const newKeyInputRef = useRef<InputRef>(null);

  const newRecord = useRef<{ key: string; value: string }>({
    key: "",
    value: "",
  });
  const {
    columnResize: variablesColumnResize,
    handleTableChange: handleConfiguredTableChange,
  } = useTableConfiguration<Variable>(
    undefined,
    {
      key: 300,
      value: 400,
    },
    {},
    storageKey,
  );

  useEffect(() => {
    if (isAddingNew && newKeyInputRef.current) {
      newKeyInputRef.current.focus();
    }
  }, [isAddingNew]);

  const addVariable = () => {
    if (newRecord.current.key && newRecord.current.key !== NEW_VARIABLE_KEY) {
      onAdd(newRecord.current.key, newRecord.current.value);
    }
  };

  const handleAddKeyChange = (e: React.ChangeEvent<HTMLInputElement>) => {
    newRecord.current.key = e.target.value;
  };

  const handleAddKeyDown = (e: React.KeyboardEvent<HTMLInputElement>) => {
    if (e.key === "Enter") {
      e.preventDefault();
      addVariable();
    }
  };

  const totalColumnsWidth =
    variablesColumnResize.totalColumnsWidth + DEFAULT_ACTIONS_COLUMN_WIDTH;

  /* Ant Design Table column/row types infer as error/any in strict mode; types are safe for Variable. */
  const columns: TableProps<Variable>["columns"] = [
    {
      title: "Key",
      dataIndex: "key",
      key: "key",
      width: variablesColumnResize.columnWidths.key,
      sorter: enableKeySort
        ? (a: Variable, b: Variable) => a.key.localeCompare(b.key)
        : undefined,
      render: (_: string, record: Variable) =>
        record.key === NEW_VARIABLE_KEY ? (
          <Input
            ref={newKeyInputRef}
            placeholder="Key"
            size="small"
            onChange={handleAddKeyChange}
            onKeyDown={handleAddKeyDown}
          />
        ) : (
          <div className={styles["key-text"]}>{record.key}</div>
        ),
    },
    {
      title: "Value",
      dataIndex: "value",
      key: "value",
      width: variablesColumnResize.columnWidths.value,
      sorter: enableValueSort
        ? (a: Variable, b: Variable) => a.value.localeCompare(b.value)
        : undefined,
      render: (_: string, record: Variable) => {
        const initialValue = isValueHidden ? "" : record.value;
        return enableEdit ? (
          <InlineEdit<{ value: string }>
            values={{ value: initialValue }}
            editor={
              <TextAreaValueEdit
                name="value"
                inputProps={{ autoSize: { minRows: 1, maxRows: 5 } }}
              />
            }
            viewer={
              <VariableValue hidden={isValueHidden} value={record.value} />
            }
            onSubmit={({ value }) => {
              if (value !== initialValue) {
                return onConfirmEdit(record.key, value);
              }
            }}
          />
        ) : (
          <VariableValue hidden={isValueHidden} value={record.value} />
        );
      },
    },
    {
      title: enableCreate && (
        <ProtectedButton
          require={{ securedVariable: ["create"] }}
          tooltipProps={{
            placement: "topRight",
            title: "Add variable",
          }}
          buttonProps={{
            iconName: "plus",
            "data-testid": "variable-create",
            size: "small",
            type: "text",
            onClick: () => onCreate?.(),
          }}
        />
      ),
      key: "actions",
      align: "right" as const,
      ...createActionsSizing<Variable>(),
      render: (_: unknown, record: Variable) =>
        record.key !== NEW_VARIABLE_KEY &&
        enableDelete && (
          <Button
            icon={<OverridableIcon name="delete" />}
            size="small"
            type="text"
            className={styles["delete-button"]}
            onClick={() =>
              confirmAndRun({
                title: "Delete key",
                content: "Are you sure to delete a key?",
                onOk: () => onDelete(record.key),
                okText: "Delete",
              })
            }
          />
        ),
    },
  ];
  const columnsWithResize = attachResizeToColumns(
    columns,
    variablesColumnResize.columnWidths,
    variablesColumnResize.createResizeHandlers,
    { minWidth: 80 },
  );
  const columnsWithResizeNoRightActionsHandle = columnsWithResize.map(
    (column) =>
      column.key === "value"
        ? {
            ...column,
            onHeaderCell: undefined,
          }
        : column,
  );

  const dataWithNewRow: Variable[] = [
    ...(isAddingNew ? [{ key: NEW_VARIABLE_KEY, value: "" }] : []),
    ...variables,
  ];

  return (
    <Table<Variable>
      className={flex ? "flex-table" : undefined}
      dataSource={dataWithNewRow}
      columns={columnsWithResizeNoRightActionsHandle}
      components={variablesColumnResize.resizableHeaderComponents}
      onChange={handleConfiguredTableChange}
      rowKey="key"
      pagination={false}
      size="small"
      loading={loading}
      rowClassName={() => styles["secret-row"]}
      scroll={{ x: totalColumnsWidth, y: flex ? "" : undefined }}
      rowSelection={{
        selectedRowKeys: selectedKeys,
        onChange: (newSelectedKeys) =>
          onSelectedChange(newSelectedKeys as string[]),
      }}
    />
  );
};

export default VariablesTable;
