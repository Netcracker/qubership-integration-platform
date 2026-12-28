import { useState } from "react";
import {
  Alert,
  Button,
  Form,
  Input,
  Modal,
  Space,
  Spin,
  Tabs,
  Typography,
} from "antd";
import type { TabsProps } from "antd";
import { useModalContext } from "../../../ModalContextProvider";
import { api } from "../../../api/api";
import { getErrorMessage } from "../../../misc/error-utils";
import { useNotificationService } from "../../../hooks/useNotificationService";
import {
  ApiSpecificationType,
  ApiSpecificationFormat,
  type SpecApiFile,
  type ElementWithChainName,
} from "../../../api/apiTypes";
import { VSCodeExtensionApi } from "../../../api/rest/vscodeExtensionApi";
import styles from "../Services.module.css";
import { FileImportTab, type SelectedFile } from "./FileImportTab";
import { ApiImportTab } from "./ApiImportTab";
import { ChainImportTab } from "./ChainImportTab";

const POLLING_INTERVAL = 1200;

interface Props {
  systemId?: string;
  specificationGroupId?: string;
  groupMode?: boolean;
  onSuccess?: () => void;
  isImplementedService?: boolean;
}

async function pollStatus(importId: string) {
  while (true) {
    const result = await api.getImportSpecificationResult(importId);
    if (result.errorMessage) throw new Error(result.errorMessage);
    if (result.done) return result;
    await new Promise((resolve) => setTimeout(resolve, POLLING_INTERVAL));
  }
}

export function AddSpecificationModal({
  systemId,
  specificationGroupId,
  groupMode,
  onSuccess,
  isImplementedService,
}: Props) {
  const { closeContainingModal } = useModalContext();
  const notify = useNotificationService();
  const isGroupMode = groupMode ?? (!!systemId && !specificationGroupId);
  const isExtension = api instanceof VSCodeExtensionApi;
  const hasApiTab = isExtension && isGroupMode;
  const [activeTabKey, setActiveTabKey] = useState(hasApiTab ? "api" : "file");
  const [files, setFiles] = useState<SelectedFile[]>([]);
  const [contract, setContract] = useState<SpecApiFile>();
  const [selected, setSelected] = useState<ElementWithChainName[]>([]);
  const [externalRoutesOnly, setExternalRoutesOnly] = useState(true);
  const [name, setName] = useState("");
  const [nameTouched, setNameTouched] = useState(false);
  const [progressText, setProgressText] = useState("");
  const [invalidTriggers, setInvalidTriggers] = useState<
    ElementWithChainName[]
  >([]);
  const missingName = isGroupMode && !name.trim();
  const fromChains = activeTabKey === "chains";
  const fromApi = activeTabKey === "api";
  const hasSelection = fromChains
    ? selected.length > 0
    : fromApi
      ? !!contract
      : files.length > 0;

  const suggestName = (value: string) => {
    if (isGroupMode && (!nameTouched || !name.trim())) setName(value);
  };

  const handleImport = async () => {
    if (missingName) {
      setNameTouched(true);
      return;
    }
    if (fromChains) {
      const invalid = selected.filter((trigger) => {
        const methods = trigger.properties?.["httpMethodRestrict"];
        return typeof methods === "string" && methods.includes(",");
      });
      if (invalid.length) {
        setInvalidTriggers(invalid);
        return;
      }
    }
    try {
      if (!systemId) throw new Error("System ID is required for import");
      let sources: File[] = files;
      const triggerIds = selected.map((trigger) => trigger.id);
      if (fromChains) {
        setProgressText("Generating API definition...");
        sources = [
          await api.generateApiSpecification(
            [],
            [],
            [...new Set(selected.map((trigger) => trigger.chainId))],
            triggerIds,
            externalRoutesOnly,
            ApiSpecificationType.OpenAPI,
            ApiSpecificationFormat.YAML,
          ),
        ];
      } else if (fromApi && contract) {
        setProgressText("Reading API definition...");
        const content = await api.readSpecificationFileContent(
          contract.fileUri,
          contract.specificationFilePath,
        );
        const filename =
          contract.specificationFilePath.split("/").pop() ||
          "specification.yaml";
        sources = [new File([content], filename, { type: "text/yaml" })];
      }
      setProgressText("Uploading...");
      const job = isGroupMode
        ? await api.importSpecificationGroup(systemId, name.trim(), sources)
        : await api.importSpecification(
            specificationGroupId!,
            sources,
            systemId,
          );
      setProgressText("Processing...");
      const result = await pollStatus(job.id);
      if (fromChains)
        await api.modifyHttpTriggerProperties(
          "any-chain",
          isGroupMode ? job.specificationGroupId : specificationGroupId!,
          triggerIds,
        );
      closeContainingModal();
      onSuccess?.();
      if (result.warningMessage)
        notify.warning("Import completed with warnings", result.warningMessage);
    } catch (error) {
      notify.requestFailed(getErrorMessage(error, "Import failed"), error);
    } finally {
      setProgressText("");
    }
  };

  const tabItems: NonNullable<TabsProps["items"]> = [];
  if (hasApiTab)
    tabItems.push({
      key: "api",
      label: "From API",
      children: (
        <ApiImportTab
          selected={contract}
          onSelect={(file) => {
            setContract(file);
            if (file) suggestName(file.name);
          }}
        />
      ),
    });
  tabItems.push({
    key: "file",
    label: "From File",
    children: (
      <FileImportTab
        files={files}
        onChange={(next) => {
          setFiles(next);
          if (next.length) suggestName(next[0].name.replace(/\.[^.]+$/, ""));
        }}
      />
    ),
  });
  if (isImplementedService && !isExtension)
    tabItems.push({
      key: "chains",
      label: "From Chain",
      children: (
        <ChainImportTab
          externalRoutesOnly={externalRoutesOnly}
          onExternalChange={(value) => {
            setExternalRoutesOnly(value);
            setSelected([]);
            setInvalidTriggers([]);
          }}
          selected={selected}
          onSelect={setSelected}
        />
      ),
    });
  return (
    <Modal
      centered
      title={isGroupMode ? "Add API Group" : "Add API Version"}
      open
      onCancel={closeContainingModal}
      footer={null}
      width={600}
    >
      {isGroupMode && (
        <Form.Item
          label="Name"
          required
          validateStatus={missingName && nameTouched ? "error" : ""}
          help={missingName && nameTouched ? "Name is required" : undefined}
          className={styles.formItemMargin}
        >
          <Input
            value={name}
            onChange={(e) => {
              setName(e.target.value);
              setNameTouched(true);
            }}
            placeholder="Enter group name"
          />
        </Form.Item>
      )}
      {tabItems.length > 1 ? (
        <Tabs
          activeKey={activeTabKey}
          onChange={setActiveTabKey}
          items={tabItems}
        />
      ) : (
        tabItems[0].children
      )}
      {progressText && (
        <div className={styles.loadingContainer}>
          <Spin />
          <Typography.Text className={styles.loadingText}>
            {progressText}
          </Typography.Text>
        </div>
      )}
      <Space orientation="vertical" size="large" style={{ width: "100%" }}>
        <div className={styles.actionsContainer}>
          <Button onClick={closeContainingModal}>Cancel</Button>
          {fromChains && (
            <Button
              onClick={() => {
                setSelected([]);
                setInvalidTriggers([]);
              }}
              disabled={!selected.length}
            >
              Clear
            </Button>
          )}
          <Button
            type="primary"
            disabled={
              !hasSelection || !!progressText || (!fromChains && missingName)
            }
            onClick={() => void handleImport()}
          >
            Add
          </Button>
        </div>
        {fromChains && invalidTriggers.length > 0 && (
          <Alert
            type="warning"
            showIcon
            title="Single HTTP method has to be specified for next trigger(s):"
            closable
            onClose={() => setInvalidTriggers([])}
            description={
              <div>
                <ul className={styles.validationErrorList}>
                  {invalidTriggers.map((t) => (
                    <li key={t.id}>
                      <a
                        href={`/chains/${t.chainId}/graph/${t.id}`}
                        target="_blank"
                        rel="noopener noreferrer"
                      >
                        {t.name} on {t.chainName}
                      </a>
                    </li>
                  ))}
                </ul>
              </div>
            }
          />
        )}
      </Space>
    </Modal>
  );
}
