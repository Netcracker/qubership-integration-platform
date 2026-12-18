import "@xyflow/react/dist/style.css";
import {
  Breadcrumb,
  Col,
  Flex,
  Row,
  Result,
  Button,
  Tabs,
  Tag,
  Typography,
} from "antd";
import { ChainHeaderSlotProvider } from "./ChainHeaderActionsContext.tsx";
import { Outlet, useLocation, useNavigate, useParams } from "react-router";
import { useChain } from "../hooks/useChain.tsx";
import styles from "./Chain.module.css";
import {
  type FC,
  createContext,
  useCallback,
  useEffect,
  useRef,
  useState,
} from "react";
import { Chain } from "../api/apiTypes.ts";
import { BreadcrumbProps } from "antd/es/breadcrumb/Breadcrumb";
import {
  isVsCode,
  ResourceRecoveryCancelledError,
} from "../api/rest/vscodeExtensionApi.ts";
import { OverridableIcon } from "../icons/IconProvider.tsx";
import { useChainFullscreenContext } from "./ChainFullscreenContext.tsx";
import { useNotificationService } from "../hooks/useNotificationService.tsx";
import { useCatalogRefresh } from "../hooks/useCatalogRefresh.ts";
import { RestApiError } from "../api/apiTypes.ts";
import { useTestingServiceAvailability } from "../hooks/useTestingServiceAvailability.ts";
import { BROWSER_TAB_DEFAULT_TITLE } from "../misc/browserTabTitle.ts";

export type ChainContextData = {
  chain: Chain | undefined;
  update: (changes: Partial<Chain>) => Promise<void>;
  refresh: () => Promise<void>;
  graphRefreshVersion?: number;
  beginLocalOperation?: () => () => void;
  deleted?: boolean;
};

export const ChainContext = createContext<ChainContextData | undefined>(
  undefined,
);

const ChainPage = () => {
  const { chainId, sessionId } = useParams();
  const [pathItems, setPathItems] = useState<BreadcrumbProps["items"]>([]);
  const [headerSlot, setHeaderSlot] = useState<HTMLElement | null>(null);
  const notificationService = useNotificationService();
  const { isAvailable: isTestingAvailable } = useTestingServiceAvailability();
  const [graphRefreshVersion, setGraphRefreshVersion] = useState(0);
  const [localOperations, setLocalOperations] = useState(0);
  const operationsRef = useRef(0);
  const [deleted, setDeleted] = useState(false);
  const externalRefreshRef = useRef(false);
  const beginLocalOperation = useCallback(() => {
    operationsRef.current += 1;
    setLocalOperations(operationsRef.current);
    let finished = false;
    return () => {
      if (finished) return;
      finished = true;
      operationsRef.current -= 1;
      setLocalOperations(operationsRef.current);
    };
  }, []);

  const location = useLocation();
  const { pathname } = location;
  const navigate = useNavigate();
  const activeKey = getActiveTabKey(pathname);

  const { chain, setChain, updateChain, getChain, isLoading, error } =
    useChain(chainId);

  useEffect(() => {
    if (!isVsCode) {
      document.title =
        error || !chain?.name ? BROWSER_TAB_DEFAULT_TITLE : chain.name;
    }
  }, [chainId, chain?.name, error]);

  const { refresh: refreshChain } = useCatalogRefresh(
    chainId ?? "",
    (change) => {
      const matches = Boolean(
        chainId &&
          (change.chainIds === null || change.chainIds.includes(chainId)),
      );
      if (matches) externalRefreshRef.current = true;
      return matches;
    },
    async (isCurrent) => {
      const rebuildGraph = externalRefreshRef.current;
      externalRefreshRef.current = false;
      try {
        const updated = await getChain(true, isCurrent);
        if (!isCurrent() || operationsRef.current > 0) {
          externalRefreshRef.current ||= rebuildGraph;
          return;
        }
        if (updated) {
          setChain(updated);
          setDeleted(false);
          if (rebuildGraph) setGraphRefreshVersion((version) => version + 1);
        }
      } catch (failure) {
        if (!isCurrent()) return;
        if (failure instanceof RestApiError && failure.responseCode === 404) {
          setDeleted(true);
          return;
        }
        notificationService.requestFailed(
          "Failed to refresh chain; the previous view is preserved",
          failure,
          () => void refreshChain().catch(() => undefined),
        );
        externalRefreshRef.current ||= rebuildGraph;
        throw failure;
      }
    },
    localOperations > 0,
  );
  useEffect(() => {
    setDeleted(false);
  }, [chainId]);

  useEffect(() => {
    const link = (href: string, content: React.ReactNode) => (
      <a
        href={href}
        onClick={(e) => {
          e.preventDefault();
          void navigate(href);
        }}
      >
        {content}
      </a>
    );

    const navigationItems = Object.entries(chain?.navigationPath ?? [])
      .reverse()
      .map(([key, value], index, arr) => ({
        title:
          index < arr.length - 1 ? (
            <span className={styles.breadcrumbItem}>
              {link(`/chains?folder=${key}`, value)}
            </span>
          ) : (
            <span className={styles.breadcrumbItem}>{value}</span>
          ),
      }));

    setPathItems([
      {
        title: (
          <span className={`${styles.breadcrumbItem} ${styles.breadcrumbHome}`}>
            {link("/chains", "Chains")}
          </span>
        ),
      },
      ...navigationItems,
      ...(sessionId
        ? [
            {
              title: (
                <span className={styles.breadcrumbItem}>
                  {link(`/chains/${chainId}/sessions`, "Sessions")}
                </span>
              ),
            },
            {
              title: <span className={styles.breadcrumbItem}>{sessionId}</span>,
            },
          ]
        : []),
    ]);
  }, [chain, chainId, sessionId, navigate]);

  const handleTabClick = (key: string) => {
    const target = `/chains/${chainId}/${key}`;
    if (pathname === target) return;
    void navigate(target);
  };

  const tabItems = [
    { key: "graph", label: "Graph" },
    ...(isVsCode
      ? []
      : [
          { key: "snapshots", label: "Snapshots" },
          { key: "deployments", label: "Deployments" },
          { key: "sessions", label: "Sessions" },
          {
            key: "logging-settings",
            label: "Logging",
          },
          ...(isTestingAvailable ? [{ key: "testing", label: "Testing" }] : []),
        ]),
    { key: "masking", label: "Masking" },
    { key: "properties", label: "Properties" },
  ];

  if (isLoading && !chain) {
    return (
      <Flex className={styles.stretched} gap={"middle"} vertical>
        <Row className={styles.stretched}>
          <Col span={24}>
            <div style={{ textAlign: "center", padding: "50px" }}>
              Loading chain...
            </div>
          </Col>
        </Row>
      </Flex>
    );
  }

  if (error instanceof ResourceRecoveryCancelledError) {
    return (
      <Result
        status="error"
        title="Failed to open chain"
        subTitle={error.message}
        extra={
          <Button type="primary" onClick={() => void getChain()}>
            Try again
          </Button>
        }
      />
    );
  }

  if (error || !chain || (deleted && activeKey !== "properties")) {
    return (
      <Flex className={styles.stretched} gap={"middle"} vertical>
        <Row className={styles.stretched}>
          <Col span={24}>
            <Result
              status="404"
              title={deleted ? "Chain deleted" : "Chain Not Found"}
              subTitle={
                deleted
                  ? "This chain was deleted from the catalog."
                  : `Chain with ID "${chainId}" does not exist.`
              }
              extra={[
                <Button
                  type="primary"
                  key="back"
                  onClick={() => void navigate("/chains")}
                >
                  Back to Chains
                </Button>,
              ]}
            />
          </Col>
        </Row>
      </Flex>
    );
  }

  return (
    <ChainHeaderSlotProvider value={headerSlot}>
      <ChainContext.Provider
        value={{
          chain,
          update: async (changes) => {
            const finish = beginLocalOperation();
            try {
              const updated = await updateChain(changes);
              if (updated) setChain(updated);
            } finally {
              finish();
            }
          },
          refresh: refreshChain,
          graphRefreshVersion,
          beginLocalOperation,
          deleted,
        }}
      >
        <Flex className={styles.stretched} gap={4} vertical>
          <ChainPageHeader
            activeKey={activeKey}
            tabItems={tabItems}
            headerSlotRef={setHeaderSlot}
            pathItems={pathItems}
            chainName={chain.name}
            parentFolderId={chain.parentId}
            onTabClick={handleTabClick}
            showUnsavedChanges={!isVsCode && chain.unsavedChanges}
          />
          <Flex className={styles.stretched}>
            <Outlet />
          </Flex>
        </Flex>
      </ChainContext.Provider>
    </ChainHeaderSlotProvider>
  );
};

type ChainPageHeaderProps = {
  activeKey: string;
  tabItems: { key: string; label: string }[];
  headerSlotRef: (slot: HTMLElement | null) => void;
  pathItems: BreadcrumbProps["items"];
  chainName: string;
  parentFolderId?: string;
  onTabClick: (key: string) => void;
  showUnsavedChanges: boolean;
};

const ChainPageHeader: FC<ChainPageHeaderProps> = ({
  activeKey,
  tabItems,
  headerSlotRef,
  pathItems,
  chainName,
  parentFolderId,
  onTabClick,
  showUnsavedChanges,
}) => {
  const navigate = useNavigate();
  const fullscreenCtx = useChainFullscreenContext();
  if (fullscreenCtx?.fullscreen) return null;

  if (isVsCode) {
    return (
      <Tabs
        className={styles.chainPageTabs}
        activeKey={activeKey}
        onTabClick={onTabClick}
        items={tabItems}
        style={{ marginBottom: 0 }}
        tabBarExtraContent={
          <div className={styles.chainTabBarExtra} ref={headerSlotRef} />
        }
      />
    );
  }

  const tabsBarExtra = (
    <div className={styles.chainTabBarExtra} ref={headerSlotRef} />
  );
  const backLabel = parentFolderId ? "Back to folder" : "Back to Chains";

  return (
    <div className={styles.chainPageHeader}>
      <Row
        className={styles.chainPageHeaderRow}
        justify="space-between"
        align="middle"
      >
        <Col flex="auto">
          <Breadcrumb items={pathItems} className={styles.breadcrumb} />
        </Col>
        {showUnsavedChanges ? (
          <Col flex="none">
            <Tag
              color="warning"
              className={styles.unsavedChangesTag}
              data-testid="chain-unsaved-changes"
            >
              Unsaved changes
            </Tag>
          </Col>
        ) : null}
      </Row>
      <Flex className={styles.chainTitleRow} align="center" gap={8}>
        <Button
          type="text"
          icon={
            <OverridableIcon
              name="arrowLeft"
              style={{
                color: "var(--vscode-textLink-foreground)",
                fontSize: 20,
              }}
            />
          }
          aria-label={backLabel}
          title={backLabel}
          data-testid="chain-back"
          onClick={() =>
            void navigate(
              parentFolderId ? `/chains?folder=${parentFolderId}` : "/chains",
            )
          }
        />
        <Typography.Title level={1} className={styles.chainTitle}>
          {chainName}
        </Typography.Title>
      </Flex>
      <Tabs
        className={styles.chainPageTabs}
        activeKey={activeKey}
        onTabClick={onTabClick}
        items={tabItems}
        tabBarExtraContent={tabsBarExtra}
      />
    </div>
  );
};

function getActiveTabKey(path: string) {
  const segment = path?.split("/")[3];
  return segment ?? "graph";
}

export default ChainPage;
