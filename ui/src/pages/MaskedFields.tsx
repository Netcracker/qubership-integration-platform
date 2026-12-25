import { Table, Typography } from "antd";
import React, { useCallback, useMemo, useState } from "react";
import { MaskedFieldV3 } from "../api/apiTypes.ts";
import {
  getTextColumnFilterFn,
  TextColumnFilterDropdown,
} from "../components/table/TextColumnFilterDropdown.tsx";
import { TableRowSelection } from "antd/lib/table/interface";
import { TextValueEdit } from "../components/table/TextValueEdit.tsx";
import { InlineEdit } from "../components/InlineEdit.tsx";
import { TableProps } from "antd/lib/table";
import { TablePageLayout } from "../components/TablePageLayout.tsx";
import { v4 as uuidv4 } from "uuid";
import { Require } from "../permissions/Require.tsx";
import { tableEmpty } from "../components/table/tableEmpty.tsx";
import { matchesByFields } from "../components/table/tableSearch.ts";
import { ProtectedButton } from "../permissions/ProtectedButton.tsx";
import { TableToolbar } from "../components/table/TableToolbar.tsx";

function maskedFieldMatchesSearch(field: MaskedFieldV3, term: string): boolean {
  return matchesByFields(term, [field.name]);
}

export type MaskedFieldRow = MaskedFieldV3 & { key: string };

export function createMaskedFieldRow(field: MaskedFieldV3): MaskedFieldRow {
  return { ...field, key: uuidv4() };
}

export type MaskedFieldsProps = {
  disabled: boolean;
  loading: boolean;
  value?: MaskedFieldRow[];
  onChange?: (value: MaskedFieldRow[]) => void;
};

export const MaskedFields: React.FC<MaskedFieldsProps> = ({
  disabled,
  loading,
  value,
  onChange,
}): React.ReactNode => {
  const [selectedRowKeys, setSelectedRowKeys] = useState<React.Key[]>([]);
  const [searchTerm, setSearchTerm] = useState("");

  const filteredMaskedFields = useMemo(
    () =>
      value?.filter((row) => maskedFieldMatchesSearch(row, searchTerm)) ?? [],
    [value, searchTerm],
  );

  const updateMaskedField = useCallback(
    (key: string, name: string) => {
      onChange?.(
        value?.map((field) =>
          field.key === key ? { ...field, name } : field,
        ) ?? [],
      );
    },
    [onChange, value],
  );

  const createMaskedField = useCallback(() => {
    onChange?.([createMaskedFieldRow({ name: "" }), ...(value ?? [])]);
  }, [onChange, value]);

  const deleteSelectedMaskedFields = useCallback(() => {
    onChange?.(
      (value ?? []).filter((field) => !selectedRowKeys.includes(field.key)),
    );
    setSelectedRowKeys([]);
  }, [onChange, selectedRowKeys, value]);

  const columns: TableProps<MaskedFieldRow>["columns"] = [
    {
      title: "Field",
      dataIndex: "name",
      key: "name",
      width: "100%",
      sorter: (a, b) => a.name.localeCompare(b.name),
      filterDropdown: (props) => <TextColumnFilterDropdown {...props} />,
      onFilter: getTextColumnFilterFn((snapshot) => snapshot.name),
      render: (_, field) => (
        <Require
          permissions={{ maskedField: ["update"] }}
          fallback={field.name}
        >
          {disabled ? (
            field.name
          ) : (
            <InlineEdit<{ name: string }>
              values={{ name: field.name }}
              editor={<TextValueEdit name={"name"} />}
              viewer={field.name}
              onSubmit={({ name }) => {
                if (
                  field.key !== name &&
                  !value?.some((f) => f.name === name)
                ) {
                  updateMaskedField(field.key, name);
                }
              }}
            />
          )}
        </Require>
      ),
    },
  ];

  const onSelectChange = useCallback((newSelectedRowKeys: React.Key[]) => {
    setSelectedRowKeys(newSelectedRowKeys);
  }, []);

  const onCreateBtnClick = useCallback(() => {
    createMaskedField();
  }, [createMaskedField]);

  const onDeleteBtnClick = useCallback(() => {
    if (selectedRowKeys.length === 0) return;
    deleteSelectedMaskedFields();
  }, [deleteSelectedMaskedFields, selectedRowKeys]);

  const rowSelection: TableRowSelection<MaskedFieldRow> = useMemo(
    () => ({
      type: "checkbox",
      selectedRowKeys,
      onChange: onSelectChange,
    }),
    [onSelectChange, selectedRowKeys],
  );

  const chainTabToolbar = useMemo(
    () => (
      <TableToolbar
        leading={
          <Typography.Title level={5} style={{ marginTop: 8 }}>
            Masked fields
          </Typography.Title>
        }
        variant="chain-tab"
        search={{
          value: searchTerm,
          onChange: setSearchTerm,
          placeholder: "Search masked fields...",
          style: { minWidth: 160, maxWidth: 360, flex: "0 1 auto" },
        }}
        actions={
          <>
            <ProtectedButton
              require={{ maskedField: ["create"] }}
              tooltipProps={{ title: "Add new masked field" }}
              buttonProps={{
                iconName: "plus",
                onClick: () => void onCreateBtnClick(),
                disabled: disabled,
                "data-testid": "masking-create",
              }}
            />
            <ProtectedButton
              require={{ maskedField: ["delete"] }}
              tooltipProps={{ title: "Delete selected masked fields" }}
              buttonProps={{
                iconName: "delete",
                onClick: () => void onDeleteBtnClick(),
                disabled: selectedRowKeys.length === 0 || disabled,
                "data-testid": "masking-delete",
              }}
            />
          </>
        }
      />
    ),
    [
      disabled,
      searchTerm,
      selectedRowKeys.length,
      onDeleteBtnClick,
      onCreateBtnClick,
    ],
  );

  return (
    <TablePageLayout>
      {chainTabToolbar}
      <Table<MaskedFieldRow>
        size="small"
        columns={columns}
        rowSelection={rowSelection}
        dataSource={filteredMaskedFields}
        pagination={false}
        loading={loading}
        rowKey="key"
        className="flex-table"
        style={{ flex: 1, minHeight: 0 }}
        locale={{ emptyText: tableEmpty("No masked fields") }}
        scroll={{ y: "" }}
      />
    </TablePageLayout>
  );
};
