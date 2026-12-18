import { useEffect, useState } from "react";
import { useLocation } from "react-router";
import { api } from "../api/api.ts";
import {
  BROWSER_TAB_DEFAULT_TITLE,
  extractChainId,
  getStaticBrowserTabTitle,
  parseServiceRoute,
  OPERATION_INFO_TAB_TITLE,
} from "../misc/browserTabTitle.ts";

async function resolveServiceTabTitle(
  pathname: string,
): Promise<string | null> {
  const route = parseServiceRoute(pathname);
  if (!route || route.variant === "list" || !route.systemId) {
    return null;
  }

  if (route.variant === "systems") return null;
  try {
    const service =
      route.variant === "context"
        ? await api.getContextService(route.systemId)
        : await api.getMcpSystem(route.systemId);
    return service.name;
  } catch {
    return null;
  }
}

export function useBrowserTabTitle(): void {
  const { pathname, hash } = useLocation();
  const chainId = extractChainId(pathname);
  const [hashTick, setHashTick] = useState(0);

  useEffect(() => {
    const onHashChange = () => {
      setHashTick((tick) => tick + 1);
    };
    window.addEventListener("hashchange", onHashChange);
    return () => window.removeEventListener("hashchange", onHashChange);
  }, []);

  useEffect(() => {
    if (chainId) {
      document.title = BROWSER_TAB_DEFAULT_TITLE;
    }
  }, [chainId]);

  useEffect(() => {
    if (chainId) {
      return;
    }

    const route = parseServiceRoute(pathname);
    if (route?.variant === "systems") {
      if (route.operationId) document.title = OPERATION_INFO_TAB_TITLE;
      return;
    }
    let cancelled = false;

    const applyTitle = (title: string) => {
      if (!cancelled) {
        document.title = title;
      }
    };

    const resolve = async () => {
      const effectiveHash =
        window.location.hash.slice(1) || hash.replace(/^#/, "");
      const staticTitle = getStaticBrowserTabTitle(pathname, effectiveHash);
      if (staticTitle) {
        applyTitle(staticTitle);
        return;
      }

      const serviceTitle = await resolveServiceTabTitle(pathname);
      if (serviceTitle) {
        applyTitle(serviceTitle);
        return;
      }

      applyTitle(BROWSER_TAB_DEFAULT_TITLE);
    };

    void resolve();

    return () => {
      cancelled = true;
    };
  }, [pathname, hash, hashTick, chainId]);
}
