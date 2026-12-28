import { useEffect, useReducer, useState } from "react";
import { api } from "../../../api/api";
import type { IntegrationSystem } from "../../../api/apiTypes";
import { getErrorMessage } from "../../../misc/error-utils";

export function useService(id: string) {
  const [revision, reload] = useReducer((value: number) => value + 1, 0);
  const [system, setSystem] = useState<IntegrationSystem | null>(null);
  const [error, setError] = useState<string>();
  useEffect(() => {
    let current = true;
    setError(undefined);
    if (!id) return;
    void api.getService(id).then(
      (service) => {
        if (current) setSystem(service);
      },
      (reason: unknown) => {
        if (current)
          setError(getErrorMessage(reason, "Failed to load service"));
      },
    );
    return () => {
      current = false;
    };
  }, [id, revision]);
  return {
    system: system?.id === id ? system : null,
    setSystem,
    error,
    reload,
  };
}
