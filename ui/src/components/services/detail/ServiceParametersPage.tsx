import { BROWSER_TAB_DEFAULT_TITLE } from "../../../misc/browserTabTitle";
import { isVsCode } from "../../../api/rest/vscodeExtensionApi";
import { apiGroupsPath, apiVersionsPath } from "../../../misc/service-path.ts";
import React, {
  useEffect,
  useState,
  createContext,
  useContext,
  useCallback,
  type JSX,
} from "react";
import { Tabs, Typography, Breadcrumb, Flex } from "antd";
import { useParams, useLocation, useNavigate } from "react-router-dom";
import { formatTimestamp } from "../../../misc/format-utils.ts";
import { useService } from "./useService";
import { ServiceParametersTab } from "./ServiceParametersTab";
import { ServiceApiSpecsTab } from "./ServiceApiSpecsTab";
import { ServiceEnvironmentsTab } from "./ServiceEnvironmentsTab";
import { api } from "../../../api/api";
import { documentationService } from "../../../services/documentation/documentationService";
import { IntegrationSystem, BaseEntity } from "../../../api/apiTypes";
import styles from "../Services.module.css";
import {
  ServiceNameBreadcrumbItem,
  ServiceTypeBreadcrumbItem,
} from "./ServiceBreadcrumb.tsx";

const { Title } = Typography;

export const ServiceParametersToolbarContext = createContext<{
  setToolbar: (owner: string, node: React.ReactNode) => void;
} | null>(null);
export const useServiceParametersToolbar = () =>
  useContext(ServiceParametersToolbarContext);

export const sidePadding = 32;
export const ServiceContext = createContext<IntegrationSystem | null>(null);
export const useServiceContext = () => useContext(ServiceContext);

export const ChainsContext = createContext<BaseEntity[] | null>(null);
export const useChainsContext = () => useContext(ChainsContext);

type ServiceParametersPageLayoutProps = {
  children?: React.ReactNode;
};

export const ServiceParametersPageLayout: React.FC<
  ServiceParametersPageLayoutProps
> = (props: ServiceParametersPageLayoutProps): JSX.Element => {
  return (
    <div
      className={styles["variables-container"]}
      style={{
        display: "flex",
        flexDirection: "column",
        height: "100%",
        minHeight: 0,
      }}
    >
      <div
        style={{
          flex: 1,
          minHeight: 0,
          display: "flex",
          flexDirection: "column",
          background: "var(--vscode-editor-background, #ffffff)",
          zIndex: 2,
          paddingLeft: sidePadding,
        }}
      >
        {props.children}
      </div>
    </div>
  );
};

export const ServiceParametersPageHeader: React.FC = () => {
  return (
    <Flex
      justify="space-between"
      align="center"
      style={{ margin: "4px 0 8px", fontSize: 20 }}
    >
      <Title
        level={5}
        className={styles["variables-title"]}
        style={{ margin: 0, fontSize: 20 }}
      >
        Common Parameters
      </Title>
    </Flex>
  );
};

export const ServiceParametersPage: React.FC = () => {
  // Each tab writes its own toolbar slot, keyed by owner; the parent renders
  // only the active tab's slot. This keeps an inactive but still-mounted tab
  // from clearing the active tab's toolbar (root cause of #244).
  const [tabToolbars, setTabToolbars] = useState<
    Record<string, React.ReactNode>
  >({});
  const setToolbar = useCallback((owner: string, node: React.ReactNode) => {
    setTabToolbars((prev) => {
      if (prev[owner] === node) return prev;
      return { ...prev, [owner]: node };
    });
  }, []);

  const {
    systemId = "",
    groupId,
    specId,
    operationId,
  } = useParams<{
    systemId: string;
    groupId?: string;
    specId?: string;
    operationId?: string;
  }>();
  const location = useLocation();
  const service = useService(systemId);
  const { system, setSystem } = service;
  const [chains, setChains] = useState<BaseEntity[] | null>(null);
  const [groupName, setGroupName] = useState<string | null>(null);
  const [specName, setSpecName] = useState<string | null>(null);
  const navigate = useNavigate();

  useEffect(() => {
    if (system?.type && system.id === systemId) {
      documentationService.setServiceTypeOverride(system.id, system.type);
      return () => documentationService.clearServiceTypeOverride();
    }
    return undefined;
  }, [system?.id, system?.type, systemId]);

  useEffect(() => {
    if (isVsCode || operationId) return;
    document.title =
      (specId && specName) ||
      (groupId && groupName) ||
      system?.name ||
      BROWSER_TAB_DEFAULT_TITLE;
  }, [operationId, specId, specName, groupId, groupName, system?.name]);

  const getActiveTab = (pathname: string): string => {
    if (pathname.includes("/parameters")) return "parameters";
    if (pathname.includes("/environments")) return "environments";
    if (pathname.includes("/specificationGroups")) return "api-specs";
    return "api-specs"; // default
  };

  const activeTab = getActiveTab(location.pathname);

  useEffect(() => {
    if (activeTab !== "environments" || !systemId) return;
    let current = true;
    void api.getChainsUsedByService(systemId).then((value) => {
      if (current) setChains(value);
    });
    return () => {
      current = false;
      setChains(null);
    };
  }, [activeTab, systemId]);

  const handleTabChange = (key: string) => {
    let path = "";
    if (key === "parameters")
      path = `/services/systems/${encodeURIComponent(systemId)}/parameters`;
    else if (key === "api-specs") path = apiGroupsPath(systemId);
    else if (key === "environments")
      path = `/services/systems/${encodeURIComponent(systemId)}/environments`;
    void navigate(path);
  };

  const tabItems = [
    {
      key: "parameters",
      label: "Parameters",
      children: (
        <Flex justify={"start"}>
          <ServiceParametersTab
            service={service}
            systemId={systemId}
            activeTab={activeTab}
            formatTimestamp={formatTimestamp}
            sidePadding={sidePadding}
            styles={styles}
          />
        </Flex>
      ),
    },
    {
      key: "api-specs",
      label: "API Groups",
      children: (
        <ServiceApiSpecsTab
          onImport={service.reload}
          onGroupName={setGroupName}
          onVersionName={setSpecName}
        />
      ),
    },
    {
      key: "environments",
      label: "Environments",
      children: (
        <ServiceEnvironmentsTab
          formatTimestamp={formatTimestamp}
          setSystem={setSystem}
        />
      ),
    },
  ];

  const breadcrumbItems = [
    {
      title: <ServiceTypeBreadcrumbItem type={system?.type} />,
    },
    {
      title: (
        <ServiceNameBreadcrumbItem
          type={system?.type}
          id={systemId}
          name={system?.name}
        />
      ),
    },
    ...(groupId && groupName
      ? [
          {
            title: (
              <a
                onClick={(e) => {
                  e.preventDefault();
                  void navigate(apiVersionsPath(systemId, groupId));
                }}
                href={apiVersionsPath(systemId, groupId)}
              >
                {groupName}
              </a>
            ),
          },
        ]
      : []),
    ...(specId && specName
      ? [
          {
            title: <span>{specName}</span>,
          },
        ]
      : []),
  ];

  return (
    <ServiceContext.Provider value={system}>
      <ChainsContext.Provider value={chains}>
        <ServiceParametersToolbarContext.Provider value={{ setToolbar }}>
          <ServiceParametersPageLayout>
            <Flex vertical style={{ flex: 1, minHeight: 0 }}>
              <div style={{ flexShrink: 0 }}>
                <Breadcrumb items={breadcrumbItems} />
                <ServiceParametersPageHeader />
              </div>
              <Tabs
                className="flex-tabs"
                style={{ flex: 1, minHeight: 0 }}
                items={tabItems}
                activeKey={activeTab}
                onChange={handleTabChange}
                tabBarExtraContent={
                  tabToolbars[activeTab] ? (
                    <Flex gap={4} align="center">
                      {tabToolbars[activeTab]}
                    </Flex>
                  ) : null
                }
              />
            </Flex>
          </ServiceParametersPageLayout>
        </ServiceParametersToolbarContext.Provider>
      </ChainsContext.Provider>
    </ServiceContext.Provider>
  );
};
