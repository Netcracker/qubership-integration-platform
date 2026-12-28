import { useEffect, useState } from "react";
import { api } from "../../../api/api";
import { getErrorMessage } from "../../../misc/error-utils";
import { useNotificationService } from "../../../hooks/useNotificationService";
import styles from "../Services.module.css";
import { Card, Checkbox, Spin, Typography } from "antd";
import type { ElementWithChainName } from "../../../api/apiTypes";

interface Props {
  externalRoutesOnly: boolean;
  onExternalChange: (external: boolean) => void;
  selected: ElementWithChainName[];
  onSelect: (selection: ElementWithChainName[]) => void;
}

export function ChainImportTab({
  externalRoutesOnly,
  onExternalChange,
  selected,
  onSelect,
}: Props) {
  const notify = useNotificationService();
  const [elements, setElements] = useState<ElementWithChainName[]>();
  useEffect(() => {
    let current = true;
    setElements(undefined);
    const filter = JSON.stringify({
      chainsWithHttpTriggers: true,
      externalRoutesOnly,
    });
    void Promise.all([
      api.getRootFolders(filter, ""),
      api.getElementsByType("any-chain", "http-trigger"),
    ])
      .then(([folders, triggers]) => {
        if (!current) return;
        const ids = new Set(folders.map((folder) => folder.id));
        setElements(
          triggers.filter(
            ({ properties, chainId }) =>
              properties &&
              (!properties["integrationOperationId"] ||
                !properties["integrationSpecificationGroupId"]) &&
              ids.has(chainId),
          ),
        );
      })
      .catch((error: unknown) => {
        if (!current) return;
        setElements([]);
        notify.requestFailed(
          getErrorMessage(error, "Failed to load chains"),
          error,
        );
      });
    return () => {
      current = false;
    };
  }, [externalRoutesOnly, notify]);
  return (
    <div>
      <Checkbox
        checked={externalRoutesOnly}
        onChange={(e) => onExternalChange(e.target.checked)}
        className={styles.checkboxMargin}
      >
        External routes only
      </Checkbox>
      {!elements ? (
        <Spin className={styles.spinCenter} />
      ) : (
        <div className={styles.chainsContainer}>
          {elements.length === 0 ? (
            <Typography.Text type="secondary">No chains found</Typography.Text>
          ) : (
            elements.map((element: ElementWithChainName) => (
              <Card key={element.id} className={styles.chainCard} size="small">
                <div className={styles.chainCardBody}>
                  <Checkbox
                    aria-label={element.chainName}
                    checked={selected.some((item) => item.id === element.id)}
                    onChange={(e) =>
                      onSelect(
                        e.target.checked
                          ? [...selected, element]
                          : selected.filter((item) => item.id !== element.id),
                      )
                    }
                    className={styles.checkboxRightMargin}
                  />
                  <div>
                    <Typography.Text strong>
                      <a
                        href={`/chains/${element.chainId}/graph`}
                        target="_blank"
                        rel="noopener noreferrer"
                        className={styles.chainNameLink}
                      >
                        {element.chainName}
                      </a>
                    </Typography.Text>
                    <Typography.Text className={styles.chainId}>
                      {element.chainId}
                    </Typography.Text>
                    <div>
                      <a
                        href={`/chains/${element.chainId}/graph/${element.id}`}
                        target="_blank"
                        rel="noopener noreferrer"
                        className={styles.triggerNameLink}
                      >
                        {element.name}
                      </a>
                    </div>
                  </div>
                </div>
              </Card>
            ))
          )}
        </div>
      )}
    </div>
  );
}
