import { expect } from "@playwright/test";
import { ApiAuthorizationError } from "../env/external-auth.js";
import { forgetResource, recordResource } from "./owned-resources.js";
import { HttpResponseError, type Catalog, type DomainType } from "./catalog.js";
import { readUntil } from "./poll.js";

export interface TestDeployment {
  domain: string;
  domainType?: DomainType;
  /** Reserve a fresh micro domain exclusively. Cleanup deletes the entire domain when true. */
  temporary?: boolean;
}

// Allow one wait each for reconciliation, startup, route or domain removal and deployment removal.
export function deploymentFixtureTimeout(wait: number): number {
  const setupAndCleanup = 120_000;
  return 4 * wait + setupAndCleanup;
}

export function connectionFailed(error: unknown): boolean {
  const message = String(error).split("\n", 1)[0];
  return /ENOTFOUND|EAI_AGAIN|ECONNRESET|ECONNREFUSED|socket hang up|TimeoutError|Timeout .* exceeded/.test(message);
}

export function validateTemporary(target: TestDeployment): void {
  if (target.temporary !== undefined && typeof target.temporary !== "boolean") {
    throw new Error("Set deployment.temporary to true or false, or omit it to keep the domain.");
  }
  if (!target.temporary) return;
  if (target.domainType !== "MICRO") throw new Error("Only a micro domain can be temporary.");
  // The catalog selects HTTPRoutes by a normalized label. A leading digit would alias another domain.
  if (typeof target.domain !== "string" || !/^[a-z](?:[a-z0-9-]{0,61}[a-z0-9])?$/.test(target.domain)) {
    throw new Error("Set deployment.domain to a name of at most 63 characters. Start with a lowercase letter and use only lowercase letters, digits and internal hyphens.");
  }
}

export async function checkDeploymentDomain(catalog: Catalog, target: TestDeployment): Promise<void> {
  if (target.domainType !== "MICRO") return;
  const existing = (await catalog.listDomains()).find(({ name }) => name === target.domain);
  if (target.temporary && existing) {
    throw new Error("The temporary micro domain already exists. Reserve a new domain for this run.");
  }
  if (!target.temporary && existing?.type !== "MICRO") {
    throw new Error("The borrowed micro domain is missing. Set deployment.domain to an existing micro domain.");
  }
}

export type RemoveDeployment = (waitForRemoval: () => Promise<void>) => Promise<void>;

export async function deployTestChain(
  catalog: Catalog,
  chainId: string,
  snapshotId: string,
  target: TestDeployment,
  timeout: number,
  run: string,
): Promise<RemoveDeployment> {
  const { domain, domainType, temporary } = target;
  await checkDeploymentDomain(catalog, target);

  const record = { kind: "deployment", id: chainId, snapshotId, domain, domainType, temporary: temporary === true };
  const journal = recordResource(record, run);
  const deployed = await catalog.deploy(chainId, snapshotId, domain, domainType).catch(async (error: unknown) => {
    if (error instanceof ApiAuthorizationError) {
      forgetResource(journal);
      throw error;
    }
    // A gateway can drop the reply after the catalog has applied the snapshot. Never replay the POST.
    const rejected = error instanceof HttpResponseError && error.status < 500;
    try {
      const found = await readUntil(
        async () => (await catalog.listDeployments(chainId)).find((row) =>
          row.snapshotId === snapshotId && row.domain === domain),
        (row) => row !== undefined, rejected ? 0 : timeout,
      );
      if (found) return found;
    } catch (lookupError) {
      throw unconfirmedDeployment(journal, lookupError);
    }
    throw unconfirmedDeployment(journal, error);
  });
  return async (waitForRemoval) => {
    if ((deployed.domainType ?? domainType) !== "MICRO") {
      await catalog.undeployAll(chainId);
      await waitForRemoval();
    } else {
      if (temporary) {
        await catalog.deleteCustomResource(domain);
        await expect.poll(async () => (await catalog.listDomains()).map(({ name }) => name), {
          timeout, message: `Wait for the catalog to remove domain ${domain}.`,
        }).not.toContain(domain);
      } else {
        await catalog.undeploy(chainId, deployed.id);
        await waitForRemoval();
      }
      await expect.poll(async () => (await catalog.listDeployments(chainId)).map((row) => row.id), {
        timeout, message: `Wait for the catalog to remove deployment ${deployed.id}.`,
      }).not.toContain(deployed.id);
    }
    forgetResource(journal);
  };
}

function unconfirmedDeployment(journal: string | undefined, cause: unknown): Error {
  return new Error(`Deployment cleanup is unconfirmed. Check the deployment against the record in owned/ before removing it. See ${journal}.`, { cause });
}
