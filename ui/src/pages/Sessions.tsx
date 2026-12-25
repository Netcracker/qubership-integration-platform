import { Alert, Table } from "antd";
import React, {
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
} from "react";
import { Flex } from "antd";
import { message } from "../misc/antd-app.ts";
import { useNavigate, useParams } from "react-router";
import {
  Checkpoint,
  CheckpointSession,
  DomainType,
  Session,
  SessionFilterAndSearchRequest,
  SessionFilterCondition,
  SessionFilterFeature,
  SessionFilterRequest,
} from "../api/apiTypes.ts";
import {
  capitalize,
  formatDuration,
  formatUTCSessionDate,
} from "../misc/format-utils.ts";
import { TableRowSelection } from "antd/lib/table/interface";
import { api } from "../api/api.ts";
import { SessionStatus } from "../components/sessions/SessionStatus.tsx";
import { useModalsContext } from "../Modals.tsx";
import { downloadFile } from "../misc/download-utils.ts";
import { ImportSessions } from "../components/modal/ImportSessions.tsx";
import { useNotificationService } from "../hooks/useNotificationService.tsx";
import { TablePageLayout } from "../components/TablePageLayout.tsx";
import { toStringIds } from "../misc/selection-utils.ts";
import { ChainHeaderActions } from "./ChainHeaderActionsContext.tsx";
import { confirmAndRun } from "../misc/confirm-utils.tsx";
import { ProtectedButton } from "../permissions/ProtectedButton.tsx";
import {
  ColumnsTypeWithSettings,
  useColumnSettingsBasedOnColumnsType,
} from "../components/table/useColumnSettingsButton.tsx";
import { tableScroll } from "../components/table/tableScroll.ts";
import {
  EXPAND_COLUMN_WIDTH,
  SELECTION_COLUMN_WIDTH,
  useTableConfiguration,
} from "../components/table/useTableConfiguration.tsx";
import { tableEmpty } from "../components/table/tableEmpty.tsx";
import commonStyles from "../components/admin_tools/CommonStyle.module.css";
import { TableToolbar } from "../components/table/TableToolbar.tsx";
import { AdminToolsHeader } from "../components/admin_tools/AdminToolsHeader.tsx";
import { useSessionsFilter } from "../hooks/filter/useSessionsFilter.ts";
import { getConfig, onConfigChange } from "../appConfig.ts";

type SessionWithCheckpoints = Session & {
  checkpoints?: Checkpoint[];
};

type SessionTableItem = SessionWithCheckpoints & {
  children?: SessionTableItem[];
};

function sortByStartTime(items?: SessionTableItem[]) {
  items?.sort((i1, i2) => compareTimestamps(i1.started, i2.started));
  items?.forEach((i) => sortByStartTime(i.children));
}

function isCorrelationItem(item: SessionTableItem) {
  return item.correlationId === item.id;
}

function compareTimestamps(s1: string, s2: string): number {
  return Date.parse(s2) - Date.parse(s1);
}

function groupBy<T, K>(array: T[], getKey: (item: T) => K): Map<K, T[]> {
  return array.reduce((accumulator, item) => {
    const key = getKey(item);
    if (!accumulator.has(key)) {
      accumulator.set(key, []);
    }
    accumulator.get(key)!.push(item);
    return accumulator;
  }, new Map<K, T[]>());
}

const INITIAL_PAGE_COUNT = 2;

export const SESSIONS_LOAD_SENTINEL_TEST_ID = "sessions-load-sentinel";

type SessionsProps = {
  variant?: "chain-tab" | "admin-page";
};

export const Sessions: React.FC<SessionsProps> = ({
  variant = "chain-tab",
}) => {
  const { chainId } = useParams<{ chainId: string }>();
  const { showModal } = useModalsContext();
  const navigate = useNavigate();
  const [isLoading, setIsLoading] = useState(true);
  const [sessions, setSessions] = useState<SessionWithCheckpoints[]>([]);
  const [selectedRowKeys, setSelectedRowKeys] = useState<React.Key[]>([]);
  const [offset, setOffset] = useState(0);
  const [allSessionsLoaded, setAllSessionsLoaded] = useState(false);
  const [searchString, setSearchString] = useState("");
  const { filters, filterButton } = useSessionsFilter(chainId);
  const notificationService = useNotificationService();
  const tableWrapperRef = useRef<HTMLDivElement>(null);
  // A filter, a search, or a refresh can start a load while another is in flight. Only the newest may write.
  const requestGenerationRef = useRef(0);
  const [isOpensearchKafkaEnabled, setIsOpensearchKafkaEnabled] =
    useState<boolean>(false);

  useEffect(() => {
    const updateOpensearchKafkaEnabled = (
      cfg: ReturnType<typeof getConfig>,
    ) => {
      setIsOpensearchKafkaEnabled(!!cfg.opensearchKafkaEnabled);
    };
    updateOpensearchKafkaEnabled(getConfig());
    return onConfigChange((config) => updateOpensearchKafkaEnabled(config));
  }, []);

  const tableData = useMemo<SessionTableItem[]>(() => {
    const rowMap = new Map<string, SessionTableItem>(
      sessions.map((session) => [session.id, { ...session }]),
    );
    const itemsByCorrelationId = new Map<string, SessionTableItem[]>();
    const items: SessionTableItem[] = [];
    Array.from(rowMap.values()).forEach((item) => {
      if (item.parentSessionId && rowMap.has(item.parentSessionId)) {
        const parentItem = rowMap.get(item.parentSessionId);
        parentItem!.children = parentItem?.children
          ? [...parentItem.children, item]
          : [item];
      } else if (item.correlationId) {
        if (itemsByCorrelationId.has(item.correlationId)) {
          itemsByCorrelationId.get(item.correlationId)?.push(item);
        } else {
          itemsByCorrelationId.set(item.correlationId, [item]);
        }
      } else {
        items.push(item);
      }
    });

    const correlationIdItems = Array.from(itemsByCorrelationId.entries()).map(
      ([correlationId, items]) => {
        const { started, finished } = items.reduce(
          (acc, item) => ({
            started:
              compareTimestamps(acc.started, item.started) > 0
                ? acc.started
                : item.started,
            finished:
              compareTimestamps(acc.finished, item.finished) < 0
                ? acc.finished
                : item.finished,
          }),
          { started: items[0].started, finished: items[0].finished },
        );
        const duration = Date.parse(finished) - Date.parse(started);
        return {
          ...items[0],
          id: correlationId,
          children: items,
          started,
          finished,
          duration,
          importedSession: false,
          externalSessionCipId: "",
          domain: "",
          engineAddress: "",
          loggingLevel: "",
          snapshotName: "",
          parentSessionId: "",
        };
      },
    );
    items.push(...correlationIdItems);

    sortByStartTime(items);
    return items;
  }, [sessions]);

  const filterRequestList = useMemo<SessionFilterRequest[]>(
    () =>
      filters.map((filter) => ({
        feature: filter.column as SessionFilterFeature,
        condition: filter.condition as SessionFilterCondition,
        value: filter.value ?? "",
      })),
    [filters],
  );

  const filterAndSearchRequest = useMemo<SessionFilterAndSearchRequest>(
    () => ({ filterRequestList, searchString }),
    [filterRequestList, searchString],
  );

  const fetchSessions = useCallback(
    async (initialOffset: number) => {
      const isInitialLoad = initialOffset === 0;
      const generation = ++requestGenerationRef.current;
      const isCurrent = () => generation === requestGenerationRef.current;
      setIsLoading(true);
      try {
        const pagesToFetch = isInitialLoad ? INITIAL_PAGE_COUNT : 1;
        const fetched: Session[] = [];
        let currentOffset = initialOffset;
        let reachedEnd = false;
        for (let i = 0; i < pagesToFetch; i++) {
          const response = await api.getSessions(
            chainId,
            filterAndSearchRequest,
            {
              offset: currentOffset,
            },
          );
          fetched.push(...response.sessions);
          currentOffset = response.offset;
          if (response.sessions.length === 0) {
            reachedEnd = true;
            break;
          }
        }

        // A failed domain, such as a deleted micro domain, leaves its sessions without checkpoints.
        const checkpointSessionsLists = await Promise.allSettled(
          Array.from(groupBy(fetched, (s) => s.domain).entries()).map(
            ([domainName, sessions]) => {
              const domainType = sessions[0].domainType;
              const ids = sessions.map((s) => s.id);
              return domainType === DomainType.MICRO
                ? api.getCheckpointSessionsForMicroDomain(domainName, ids)
                : api.getCheckpointSessions(ids);
            },
          ),
        );
        const checkpointSessions: CheckpointSession[] =
          checkpointSessionsLists.flatMap((result) =>
            result.status === "fulfilled" ? result.value : [],
          );
        const checkpointsById = new Map<string, Checkpoint[]>();
        checkpointSessions.forEach((cs) =>
          checkpointsById.set(cs.id, cs.checkpoints),
        );
        const withCheckpoints: SessionWithCheckpoints[] = fetched.map((s) => ({
          ...s,
          checkpoints: checkpointsById.get(s.id),
        }));
        if (!isCurrent()) return;

        setSessions((prev) =>
          isInitialLoad ? withCheckpoints : [...prev, ...withCheckpoints],
        );
        setOffset(currentOffset);
        setAllSessionsLoaded(reachedEnd);
      } catch (error) {
        if (!isCurrent()) return;
        notificationService.requestFailed("Failed to fetch sessions", error);
        setAllSessionsLoaded(true);
      } finally {
        if (isCurrent()) setIsLoading(false);
      }
    },
    [chainId, filterAndSearchRequest, notificationService],
  );

  const retryFromLastCheckpoint = useCallback(
    async (
      domainType: DomainType,
      domainName: string,
      chainId: string,
      sessionId: string,
    ) => {
      try {
        if (domainType === DomainType.MICRO) {
          await api.retrySessionFromCheckpointForMicroDomain(
            domainName,
            chainId,
            sessionId,
          );
        } else {
          await api.retrySessionFromCheckpoint(chainId, sessionId);
        }
        message.info(
          "Session was retried successfully. Please update table to see session result.",
        );
      } catch (error) {
        notificationService.requestFailed("Failed to retry session", error);
      }
    },
    [notificationService],
  );

  const tableColumnDefinitions = useMemo<
    ColumnsTypeWithSettings<SessionTableItem>
  >(
    () => [
      {
        title: "ID",
        dataIndex: "id",
        key: "id",
        settings: {
          visibilityLocked: true,
          orderLocked: true,
        },
        render: (_, item) =>
          isCorrelationItem(item) ? (
            <span style={{ fontWeight: 600 }}>{item.id}</span>
          ) : (
            <Flex gap={4}>
              <a
                onClick={() =>
                  void navigate(`/chains/${item.chainId}/sessions/${item.id}`)
                }
              >
                {item.id}
              </a>
              {item.checkpoints && item.checkpoints?.length > 0 ? (
                <ProtectedButton
                  require={{ session: ["execute"] }}
                  tooltipProps={{}}
                  buttonProps={{
                    size: "small",
                    type: "text",
                    iconName: "redo",
                    onClick: () =>
                      void retryFromLastCheckpoint(
                        item.domainType,
                        item.domain,
                        item.chainId,
                        item.id,
                      ),
                  }}
                />
              ) : null}
            </Flex>
          ),
      },
      ...(chainId
        ? []
        : [
            {
              title: "Chain",
              dataIndex: "chainName",
              key: "chainName",
              render: (_: unknown, item: SessionTableItem) => (
                <a onClick={() => void navigate(`/chains/${item.chainId}`)}>
                  {item.chainName}
                </a>
              ),
            },
          ]),
      {
        title: "Status",
        dataIndex: "executionStatus",
        key: "executionStatus",
        render: (_, item) =>
          isCorrelationItem(item) ? (
            <>{`${item.children?.length} session${item.children?.length === 1 ? "" : "s"}`}</>
          ) : (
            <SessionStatus status={item.executionStatus} />
          ),
      },
      {
        title: "Start time",
        dataIndex: "started",
        key: "started",
        render: (_, session) => (
          <>{formatUTCSessionDate(session.started, true)}</>
        ),
      },
      {
        title: "Finish time",
        dataIndex: "finished",
        key: "finished",
        render: (_, session) => (
          <>{formatUTCSessionDate(session.finished, true)}</>
        ),
      },
      {
        title: "Session level",
        dataIndex: "loggingLevel",
        key: "loggingLevel",
        render: (_, session) => <>{capitalize(session.loggingLevel)}</>,
      },
      {
        title: "Duration",
        dataIndex: "duration",
        key: "duration",
        render: (_, session) => <>{formatDuration(session.duration)}</>,
      },
      {
        title: "Snapshot",
        dataIndex: "snapshotName",
        key: "snapshotName",
        render: (_, session) => <>{session.snapshotName}</>,
      },
      {
        title: "Engine",
        dataIndex: "engineAddress",
        key: "engineAddress",
        render: (_, item) =>
          isCorrelationItem(item) ? (
            <></>
          ) : (
            <>{`${item.domain} (${item.engineAddress})`}</>
          ),
      },
    ],
    [chainId, navigate, retryFromLastCheckpoint],
  );

  const sessionsColumnSettingsKey = chainId
    ? "sessionsTableChain"
    : "sessionsTableAdmin";

  const { orderedColumns, columnSettingsButton } =
    useColumnSettingsBasedOnColumnsType<SessionTableItem>(
      sessionsColumnSettingsKey,
      tableColumnDefinitions,
    );

  const {
    columnsWithResize,
    scrollX,
    components,
    handleTableChange: handleConfiguredTableChange,
  } = useTableConfiguration(
    orderedColumns,
    {
      id: 220,
      chainName: 160,
      executionStatus: 140,
      started: 168,
      finished: 168,
      loggingLevel: 120,
      duration: 100,
      snapshotName: 110,
      engineAddress: 150,
    },
    {
      expandColumnWidth: EXPAND_COLUMN_WIDTH,
      selectionColumnWidth: SELECTION_COLUMN_WIDTH,
    },
    sessionsColumnSettingsKey,
  );

  /* Sentinel is appended as a sibling of `<table>` inside `.ant-table-body`
   * (not inside the table) because Antd's sticky table syncs header/body
   * column widths via a shared colgroup — any extra cell would desync them. */
  useEffect(() => {
    if (isLoading || allSessionsLoaded) return;
    const wrapper = tableWrapperRef.current;
    if (!wrapper) return;
    const root = wrapper.querySelector(".ant-table-body");
    if (!root) return;

    const sentinel = document.createElement("div");
    sentinel.dataset.testid = SESSIONS_LOAD_SENTINEL_TEST_ID;
    sentinel.style.height = "1px";
    root.appendChild(sentinel);

    // The load effect below runs after this one, so a filter or search that starts a load leaves this offset
    // behind. The observer can still fire after that, and its append must not supersede the new load.
    const generation = requestGenerationRef.current;
    const observer = new IntersectionObserver(
      (entries) => {
        if (
          generation === requestGenerationRef.current &&
          entries.some((entry) => entry.isIntersecting)
        ) {
          void fetchSessions(offset);
        }
      },
      { root, rootMargin: "200px" },
    );
    observer.observe(sentinel);

    return () => {
      observer.disconnect();
      sentinel.remove();
    };
  }, [isLoading, allSessionsLoaded, offset, fetchSessions]);

  // A correlation group row is not a session, so its key stays out of the selection.
  const onSelectChange = (newSelectedRowKeys: React.Key[]) => {
    const sessionIds = new Set(sessions.map((session) => session.id));
    setSelectedRowKeys(
      newSelectedRowKeys.filter((key) => sessionIds.has(String(key))),
    );
  };

  const hasSelection = selectedRowKeys.length > 0;

  const onRefreshSessions = useCallback(() => {
    setSelectedRowKeys([]);
    void fetchSessions(0);
  }, [fetchSessions]);

  const deleteSelectedSessions = useCallback(async () => {
    try {
      await api.deleteSessions(toStringIds(selectedRowKeys));
    } catch (error) {
      notificationService.requestFailed("Failed to delete sessions", error);
      return;
    }
    // The server pages by position, so the list reloads from the start to reach the sessions that remain.
    onRefreshSessions();
  }, [selectedRowKeys, notificationService, onRefreshSessions]);

  const onDeleteBtnClick = useCallback(() => {
    if (!hasSelection) return;
    confirmAndRun({
      title: "Delete Sessions",
      content: `Are you sure you want to delete ${selectedRowKeys.length} session(s)?`,
      onOk: deleteSelectedSessions,
    });
  }, [hasSelection, selectedRowKeys, deleteSelectedSessions]);

  const onExportBtnClick = useCallback(async () => {
    if (!hasSelection) return;
    try {
      const ids = toStringIds(selectedRowKeys);
      const file = await api.exportSessions(ids);
      downloadFile(file);
    } catch (error) {
      notificationService.requestFailed("Failed to export sessions", error);
    }
  }, [hasSelection, selectedRowKeys, notificationService]);

  const onImportBtnClick = useCallback(() => {
    showModal({
      component: (
        <ImportSessions
          onSuccess={(importedSessions) =>
            setSessions((prevSessions) => [
              ...importedSessions,
              ...prevSessions,
            ])
          }
        />
      ),
    });
  }, [showModal]);

  const rowSelection: TableRowSelection<SessionTableItem> = {
    type: "checkbox",
    selectedRowKeys,
    checkStrictly: false,
    onChange: onSelectChange,
  };

  useEffect(() => {
    void fetchSessions(0);
  }, [fetchSessions]);

  const sessionsToolbarActions = useMemo(
    () => (
      <>
        <ProtectedButton
          require={{ session: ["export"] }}
          tooltipProps={{ title: "Export selected sessions" }}
          buttonProps={{
            iconName: "cloudDownload",
            onClick: () => void onExportBtnClick(),
            disabled: !hasSelection,
          }}
        />
        {chainId ? null : (
          <ProtectedButton
            require={{ session: ["import"] }}
            tooltipProps={{ title: "Import sessions" }}
            buttonProps={{
              iconName: "cloudUpload",
              onClick: onImportBtnClick,
            }}
          />
        )}
        <ProtectedButton
          require={{ session: ["delete"] }}
          tooltipProps={{ title: "Delete selected sessions" }}
          buttonProps={{
            "data-testid": "sessions-delete",
            iconName: "delete",
            onClick: onDeleteBtnClick,
            disabled: !hasSelection,
          }}
        />
      </>
    ),
    [
      chainId,
      hasSelection,
      onDeleteBtnClick,
      onExportBtnClick,
      onImportBtnClick,
    ],
  );

  const sessionsToolbar = useMemo(
    () => (
      <TableToolbar
        refresh={{
          onRefresh: onRefreshSessions,
          loading: isLoading,
          require: { session: ["read"] },
          "data-testid": "sessions-refresh",
        }}
        variant={variant === "admin-page" ? "admin" : "chain-tab"}
        search={{
          value: searchString,
          onChange: setSearchString,
          placeholder: "Search sessions...",
        }}
        filterButton={filterButton}
        columnSettingsButton={columnSettingsButton}
        actions={sessionsToolbarActions}
      />
    ),
    [
      variant,
      searchString,
      filterButton,
      columnSettingsButton,
      sessionsToolbarActions,
      onRefreshSessions,
      isLoading,
    ],
  );

  const sessionsTable = (
    <TablePageLayout>
      <div
        ref={tableWrapperRef}
        style={{
          flex: 1,
          minHeight: 0,
          display: "flex",
          flexDirection: "column",
        }}
      >
        <Table<SessionTableItem>
          size="small"
          className="flex-table"
          columns={columnsWithResize}
          rowSelection={rowSelection}
          dataSource={tableData}
          pagination={false}
          loading={isLoading}
          rowKey="id"
          sticky
          style={{ flex: 1, minHeight: 0 }}
          locale={{ emptyText: tableEmpty("No sessions recorded") }}
          scroll={tableScroll(scrollX, tableData.length)}
          components={components}
          onChange={handleConfiguredTableChange}
        />
      </div>
    </TablePageLayout>
  );

  return (
    <>
      {variant === "admin-page" ? (
        <Flex vertical className={commonStyles.container}>
          <AdminToolsHeader title="Sessions" toolbar={sessionsToolbar} />
          {!isOpensearchKafkaEnabled && (
            <Alert
              type="warning"
              showIcon
              title={
                "In-memory sessions queue is configured in this environment. Please configure kafka sessions streaming."
              }
            />
          )}
          {sessionsTable}
        </Flex>
      ) : (
        <>
          <ChainHeaderActions>{sessionsToolbar}</ChainHeaderActions>
          {sessionsTable}
        </>
      )}
    </>
  );
};
