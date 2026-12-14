/**
 * Bring the suite's Kubernetes install to the commit under test, before any project starts.
 *
 * The developer installs the cluster and what runs cluster-wide: Istio with the Gateway API CRDs,
 * the camel-k operator, and metrics-server (`e2e/k8s/README.md`). This module checks for them, then
 * owns everything in namespace `cip-e2e`: it builds the images from the checkout, installs the chart
 * with `helm upgrade --install`, and waits until every role answers on its host port.
 *
 * Each image is tagged with a hash over its own inputs, so an image whose tag already exists is not
 * rebuilt, and Helm leaves a Deployment whose tag did not change alone. `E2E_BUILD` narrows the
 * images built from the checkout; omitted images use operator pins when configured, otherwise
 * their published `:latest` from GHCR.
 */
import fs from "node:fs";
import path from "node:path";
import type { ServiceRole } from "../index.js";
import { BROKER_PORT, hostPort, OVERLAY_NAMES, proxyPort, proxyUrl, ROLES } from "../containers.js";
import { brokersEnabled } from "../target.js";
import {
  deploymentOf,
  healthUrl,
  podImageId,
  K8S_OVERRIDES_FILE,
  kubectl,
  type Kubectl,
  NAMESPACE,
  RELEASE,
  restoreDeclared,
} from "../k8s.js";
import { capture, httpStatus, imageTag, pollUntil, repoRoot, stream } from "../host.js";
import { describeOverride, overrideNotice, readOverrides } from "../overrides.js";
import { apiPath } from "../api-routes.js";
import type { ProvisionMode, ProvisionReport, PublishedImage } from "../provision.js";
import { emptyProvisionReport, mavenInstall } from "./common.js";
import { provisionedSources } from "./compose.js";

const README = "e2e/k8s/README.md";

// ---------------------------------------------------------------------------
// Prerequisites
// ---------------------------------------------------------------------------

/** A cluster-wide prerequisite the suite does not install, and the README section that does. */
export interface Prerequisite {
  name: string;
  section: string;
  /** `null` when the prerequisite is in place, otherwise what is wrong. */
  check(kubectl: Kubectl): Promise<string | null>;
}

/** Whether `run(args)` exits zero: `kubectl`, or another command run through `capture`. */
async function answers(run: Kubectl, args: string[]): Promise<boolean> {
  return run(args).then(
    () => true,
    () => false,
  );
}

interface DeploymentStatusView {
  metadata: { name: string };
  status?: { availableReplicas?: number };
}

/** In the order they are checked. The run fails on the first one missing. */
const PREREQUISITES: Prerequisite[] = [
  {
    name: "a Kubernetes cluster",
    section: "cluster",
    async check(kubectl) {
      const context = await kubectl(["config", "current-context"]).then(
        (out) => out.trim(),
        () => "",
      );
      if (!context) return "kubectl has no current context";
      return (await answers(kubectl, ["get", "--raw", "/readyz"]))
        ? null
        : `the current kube-context ${context} does not answer`;
    },
  },
  {
    name: "the Gateway API CRDs",
    section: "gateway-api",
    async check(kubectl) {
      return (await answers(kubectl, ["get", "crd", "httproutes.gateway.networking.k8s.io"]))
        ? null
        : "the HTTPRoute CRD is not installed";
    },
  },
  {
    name: "Istio",
    section: "istio",
    async check(kubectl) {
      const raw = await kubectl(["get", "deploy", "istiod", "-n", "istio-system", "-o", "json"]).catch(
        () => null,
      );
      if (raw === null) return "no istiod Deployment in namespace istio-system";
      const istiod = JSON.parse(raw) as DeploymentStatusView;
      return istiod.status?.availableReplicas ? null : "istiod has no available replica";
    },
  },
  {
    name: "Istio ambient",
    section: "istio",
    async check(kubectl) {
      for (const name of ["istio-cni-node", "ztunnel"]) {
        const raw = await kubectl(["get", "ds", name, "-n", "istio-system", "-o", "json"]).catch(() => null);
        if (raw === null) return `no ${name} DaemonSet in namespace istio-system`;
        const { status } = JSON.parse(raw) as {
          status?: { desiredNumberScheduled?: number; numberReady?: number; updatedNumberScheduled?: number };
        };
        const desired = status?.desiredNumberScheduled ?? 0;
        if (!desired || status?.numberReady !== desired || status.updatedNumberScheduled !== desired) {
          return `${name} is not ready on every node`;
        }
      }
      return null;
    },
  },
  {
    name: "the camel-k operator",
    section: "camel-k",
    async check(kubectl) {
      if (!(await answers(kubectl, ["get", "crd", "integrations.camel.apache.org"]))) {
        return "the Integration CRD is not installed";
      }
      const raw = await kubectl([
        "get", "deploy", "-A", "-l", "app=camel-k,camel.apache.org/component=operator", "-o", "json",
      ]).catch(() => null);
      const operators = raw === null ? [] : (JSON.parse(raw) as { items: DeploymentStatusView[] }).items;
      return operators.some((each) => (each.status?.availableReplicas ?? 0) > 0)
        ? null
        : "no camel-k operator Deployment has an available replica";
    },
  },
  {
    name: "metrics-server",
    section: "metrics-server",
    async check(kubectl) {
      return (await answers(kubectl, ["get", "--raw", "/apis/metrics.k8s.io/v1beta1/nodes"]))
        ? null
        : "the metrics API does not answer, so kubectl top and the resource sampler cannot work";
    },
  },
];

/** The message a missing prerequisite fails the run with. */
function prerequisiteError(prerequisite: Prerequisite, problem: string): string {
  return (
    `The k8s target needs ${prerequisite.name}: ${problem}. Install it as ` +
    `${README}#${prerequisite.section} describes.`
  );
}

/** Checks every prerequisite in order and throws on the first one missing. */
export async function checkPrerequisites(run: Kubectl = kubectl): Promise<void> {
  for (const prerequisite of PREREQUISITES) {
    const problem = await prerequisite.check(run);
    if (problem !== null) throw new Error(prerequisiteError(prerequisite, problem));
  }
}

// ---------------------------------------------------------------------------
// The cluster kind
// ---------------------------------------------------------------------------

export type ClusterKind = "docker-desktop" | "kind" | "k3d";

/** What differs between the three cluster kinds the suite supports. */
export interface ClusterChoice {
  kind: ClusterKind;
  /** The cluster's own name, which `kind load` and `k3d image import` take. */
  name: string;
  /** How a host-built image reaches the node. */
  imageLoading: "host daemon" | "kind load docker-image" | "k3d image import";
  /** CoreDNS, for the nginx locations whose upstream is a variable. */
  resolver: string;
  /**
   * The name the proxy reaches the UI bundle on the host by, or `null` on kind, where it is the
   * gateway address of the `kind` Docker network, read when provisioning.
   */
  devServerHost: string | null;
  /**
   * How the fixed host ports reach the Services. Docker Desktop's kind-based cluster publishes a
   * LoadBalancer port on the host and no NodePort; kind and k3d map the NodePorts when the
   * cluster is created.
   */
  hostPorts: "LoadBalancer Services" | "NodePorts";
}

/** The cluster kind, read from the kube-context name. */
export function clusterChoice(context: string): ClusterChoice {
  if (context === "docker-desktop") {
    return {
      kind: "docker-desktop",
      name: "docker-desktop",
      imageLoading: "host daemon",
      resolver: "10.96.0.10",
      devServerHost: "host.docker.internal",
      hostPorts: "LoadBalancer Services",
    };
  }
  const kind = /^kind-(.+)$/.exec(context);
  if (kind) {
    return {
      kind: "kind",
      name: kind[1],
      imageLoading: "kind load docker-image",
      resolver: "10.96.0.10",
      devServerHost: null,
      hostPorts: "NodePorts",
    };
  }
  const k3d = /^k3d-(.+)$/.exec(context);
  if (k3d) {
    return {
      kind: "k3d",
      name: k3d[1],
      imageLoading: "k3d image import",
      resolver: "10.43.0.10",
      devServerHost: "host.k3d.internal",
      hostPorts: "NodePorts",
    };
  }
  throw new Error(
    `The kube-context ${JSON.stringify(context)} is none of docker-desktop, kind-<name>, or ` +
      `k3d-<name>, the clusters the k8s target supports. Switch with kubectl config use-context, ` +
      `or create one as ${README} describes.`,
  );
}

/** The choice in the words the provisioning log prints. */
function describeChoice(choice: ClusterChoice, devServerHost: string): string {
  return (
    `[provision] cluster ${choice.kind} (${choice.name}): images through ${choice.imageLoading}, ` +
    `host ports through ${choice.hostPorts}, resolver ${choice.resolver}, UI dev server on ` +
    `${devServerHost}`
  );
}

export async function kindDevServerHost(run: typeof capture = capture): Promise<string> {
  const operatingSystem = await run("docker", ["info", "--format", "{{.OperatingSystem}}"]);
  if (/Docker Desktop/i.test(operatingSystem)) return "host.docker.internal";
  const stdout = await run("docker", [
    "network", "inspect", "kind", "-f", "{{range .IPAM.Config}}{{.Gateway}} {{end}}",
  ]);
  const gateway = stdout.split(/\s+/).find((each) => /^\d+\.\d+\.\d+\.\d+$/.test(each));
  if (!gateway) throw new Error("The kind Docker network has no IPv4 gateway to reach the host by.");
  return gateway;
}

// ---------------------------------------------------------------------------
// The cluster bootstrap
// ---------------------------------------------------------------------------

/**
 * Waits for the cluster bootstrap that `_e2e-kind.yaml` starts in the background. The workflow
 * writes the output of `e2e/k8s/bootstrap-cluster.sh` to `log`, then its exit code to `<log>.exit`.
 * Exit code 0 prints the log in a collapsed group of the job log; any other code throws with the
 * log in the message.
 */
export async function awaitBootstrap(log: string, intervalMs = 2_000): Promise<void> {
  const exitFile = `${log}.exit`;
  const startedAt = Date.now();
  if (!fs.existsSync(exitFile)) console.log(`[provision] waiting for the cluster bootstrap, which writes ${log}`);
  while (!fs.existsSync(exitFile)) await new Promise((resolve) => setTimeout(resolve, intervalMs));
  const code = fs.readFileSync(exitFile, "utf-8").trim();
  const output = fs.readFileSync(log, "utf-8");
  if (code !== "0") {
    throw new Error(`The cluster bootstrap e2e/k8s/bootstrap-cluster.sh exited with ${code}. Its log:\n${output}`);
  }
  console.log(`::group::The cluster bootstrap, after ${Math.round((Date.now() - startedAt) / 1000)} s of waiting`);
  console.log(output);
  console.log("::endgroup::");
}

/** The cluster the run installs into, as the steps after the image builds address it. */
export interface ReadyCluster {
  choice: ClusterChoice;
  devServerHost: string;
}

/**
 * Checks the prerequisites and reads the cluster kind. With `bootstrapLog`, the bootstrap that
 * writes it has to finish first, because a cluster still being created fails the first check.
 */
export async function readyCluster(bootstrapLog: string | null, run: Kubectl = kubectl): Promise<ReadyCluster> {
  if (bootstrapLog) await awaitBootstrap(bootstrapLog);
  await checkPrerequisites(run);
  const choice = clusterChoice((await run(["config", "current-context"])).trim());
  const devServerHost = choice.devServerHost ?? (await kindDevServerHost());
  console.log(describeChoice(choice, devServerHost));
  return { choice, devServerHost };
}

// ---------------------------------------------------------------------------
// Images
// ---------------------------------------------------------------------------

/** An image the suite builds from the checkout, or the role or micro engine it runs. */
export type SuiteImageName = ServiceRole | "micro-engine";

/** An image the suite builds from the checkout. */
export interface SuiteImage {
  /** The role the image runs, or `micro-engine`, which the catalog deploys per micro domain. */
  name: SuiteImageName;
  repository: string;
  /** The module directory holding the Dockerfile, relative to the repository root. */
  context: string;
  /** Maven module to install before the image is built, when the Dockerfile copies `target/`. */
  mavenModule?: string;
  /** Extra Maven arguments for this module's build. They take part in the tag. */
  mavenArgs?: string[];
  /** What the tag is a hash over, relative to the repository root. */
  sources: string[];
}

const REPOSITORY = "ghcr.io/netcracker/qubership-integration";

/** The four platform images, with the Compose provisioner's sources, and the micro engine. */
export function suiteImages(): SuiteImage[] {
  const compose = new Map(provisionedSources().map((each) => [each.service, each]));
  const platform = ROLES.map((role): SuiteImage => {
    const entry = compose.get(`qip-${role}`);
    if (!entry) throw new Error(`the Compose provisioner has no entry for qip-${role}`);
    return {
      name: role,
      repository: `${REPOSITORY}-${role}`,
      context: role,
      mavenModule: entry.mavenModule,
      sources: entry.sources,
    };
  });
  return [
    ...platform,
    {
      name: "micro-engine",
      repository: `${REPOSITORY}-micro-engine`,
      context: "micro-engine",
      mavenModule: "micro-engine",
      // Quarkus fixes part of its configuration at build time. The default `prod` build needs a
      // DBaaS agent and an M2M Consul login, which the chart has neither of; micro-engine/README.md
      // gives these profiles for a local stack.
      mavenArgs: ["-Dquarkus.profile=development,no-m2m"],
      // The jar takes its Quarkus, Camel, and BOM versions from parents/quarkus and its plugin
      // versions from parents/base.
      sources: [
        "micro-engine/src",
        "micro-engine/pom.xml",
        "micro-engine/Dockerfile",
        "parents/quarkus/pom.xml",
        "parents/base/pom.xml",
      ],
    },
  ];
}

/** The tag of an image this run does not build: the one `_maven-module-release.yaml` publishes. */
export const PUBLISHED_TAG = "latest";

export const PINNED_IMAGES_FILE_ENV = "E2E_PINNED_IMAGES_FILE";
export type PinnedImageTags = Partial<Record<SuiteImageName, string>>;

export function readPinnedImageTags(
  images: readonly SuiteImage[],
  file: string | undefined = process.env[PINNED_IMAGES_FILE_ENV],
): PinnedImageTags | undefined {
  if (file === undefined) return undefined;
  const references: unknown = JSON.parse(fs.readFileSync(file, "utf-8"));
  if (!references || typeof references !== "object" || Array.isArray(references)) {
    throw new Error(`${PINNED_IMAGES_FILE_ENV} must name a JSON object of image references`);
  }
  const tags: PinnedImageTags = {};
  for (const [name, reference] of Object.entries(references)) {
    const image = images.find((entry) => entry.name === name);
    if (!image) throw new Error(`${PINNED_IMAGES_FILE_ENV} names unknown image ${name}`);
    const prefix = `${image.repository}:`;
    if (typeof reference !== "string" || !reference.startsWith(prefix) || reference.length === prefix.length) {
      throw new Error(`${PINNED_IMAGES_FILE_ENV} requires a ${prefix}<tag> reference for ${name}`);
    }
    tags[image.name] = reference.slice(prefix.length);
  }
  return tags;
}

/**
 * The images `E2E_BUILD` builds from the checkout: a comma list of image names, `all`, or `none`.
 * Unset or empty means `all`; `all` beside other names is still `all`, and `none` beside other
 * names adds nothing, so `none,micro-engine` builds the micro engine alone.
 */
export function imagesToBuild(raw: string | undefined = process.env.E2E_BUILD): Set<SuiteImageName> {
  const names: SuiteImageName[] = [...ROLES, "micro-engine"];
  const tokens = (raw ?? "").split(",").map((each) => each.trim()).filter(Boolean);
  const unknown = tokens.filter(
    (each) => each !== "all" && each !== "none" && !names.includes(each as SuiteImageName),
  );
  if (unknown.length) {
    throw new Error(
      `E2E_BUILD names ${unknown.join(", ")}, which the suite has no image for. It takes a comma ` +
        `list of ${names.join(", ")}, or all, or none.`,
    );
  }
  if (!tokens.length || tokens.includes("all")) return new Set(names);
  return new Set(tokens.filter((each) => each !== "none") as SuiteImageName[]);
}

/** Built images follow their sources; omitted images keep configured pins or use `latest`. */
export function imageTags(
  root: string,
  images: readonly SuiteImage[],
  build: ReadonlySet<SuiteImageName>,
  pinned?: Readonly<PinnedImageTags>,
): Record<SuiteImageName, string> {
  return Object.fromEntries(
    images.map((image) => {
      if (build.has(image.name)) return [image.name, imageTag(root, image.sources, image.mavenArgs)];
      if (pinned === undefined) return [image.name, PUBLISHED_TAG];
      const tag = pinned[image.name];
      if (!tag) throw new Error(`${PINNED_IMAGES_FILE_ENV} does not pin omitted image ${image.name}`);
      return [image.name, tag];
    }),
  ) as Record<SuiteImageName, string>;
}

/**
 * Refuses a run that selects a micro project without building the micro engine. The published
 * micro-engine image is a `prod` build, which the chart cannot start, so `seed-micro` would wait
 * for a pod that never serves.
 */
export function checkMicroBuild(
  build: ReadonlySet<SuiteImageName>,
  microProjects: readonly string[],
  pinned?: Readonly<PinnedImageTags>,
): void {
  if (build.has("micro-engine") || !microProjects.length) return;
  if (/^e2e-[a-f0-9]{12}$/.test(pinned?.["micro-engine"] ?? "")) return;
  throw new Error(
    `E2E_BUILD=${process.env.E2E_BUILD ?? ""} leaves out micro-engine, and this run selects ` +
      `${microProjects.join(", ")}, which run the micro engine. The published micro-engine image is a ` +
      `prod build the chart cannot start. Add micro-engine to E2E_BUILD, or select no micro project.`,
  );
}

/**
 * The one Maven run that installs every module behind `images`. The arguments of every module go
 * to the whole reactor; only the micro engine has any, and only Quarkus reads them.
 */
export function mavenReactor(images: readonly SuiteImage[]): { modules: string[]; args: string[] } | null {
  const modules = images.flatMap((image) => (image.mavenModule ? [image.mavenModule] : []));
  if (!modules.length) return null;
  const args = [...new Set(images.flatMap((image) => image.mavenArgs ?? []))];
  return { modules, args: ["-T", "1C", ...args] };
}

/** Only the Go image can build before Maven writes the jars that the Java images copy. */
export async function buildMissingImages(
  missing: SuiteImage[],
  parallel: boolean,
  install: typeof mavenInstall,
  build: (image: SuiteImage) => Promise<void>,
): Promise<void> {
  const reactor = mavenReactor(missing);
  const go = parallel && reactor ? missing.find((image) => image.name === "testing-service") : undefined;
  if (reactor) {
    const maven = install(reactor.modules, reactor.args);
    if (go) {
      // Wait for both processes so a failed build cannot outlive the provisioner.
      const results = await Promise.allSettled([maven, build(go)]);
      const failures = results.flatMap((result) => result.status === "rejected" ? [result.reason] : []);
      if (failures.length) throw new Error(failures.join("\n"));
    } else {
      await maven;
    }
  }
  for (const image of missing) {
    if (image !== go) await build(image);
  }
}

async function imageExists(reference: string): Promise<boolean> {
  return answers((args) => capture("docker", args), ["image", "inspect", reference]);
}

async function loadImage(choice: ClusterChoice, reference: string, root: string): Promise<void> {
  if (choice.kind === "kind") {
    await stream("kind", ["load", "docker-image", reference, "--name", choice.name], root);
  } else if (choice.kind === "k3d") {
    await stream("k3d", ["image", "import", reference, "-c", choice.name], root);
  }
}

// ---------------------------------------------------------------------------
// The install
// ---------------------------------------------------------------------------

/** The `helm upgrade --install` arguments for the images this run built and the cluster kind. */
export function helmArguments(options: {
  root: string;
  choice: ClusterChoice;
  devServerHost: string;
  tags: Record<SuiteImageName, string>;
}): string[] {
  const { root, choice, devServerHost, tags } = options;
  const filePath = (relative: string) => path.join(root, relative).split(path.sep).join("/");
  const args = [
    "upgrade", "--install", RELEASE, filePath("infrastructure/helm/cip-dev"),
    "-n", NAMESPACE,
    "-f", filePath("e2e/k8s/values.e2e.yaml"),
    "--set-string", `global.qip.ui.resolver=${choice.resolver}`,
    "--set-string", `global.qip.ui.devServer.host=${devServerHost}`,
    "--set-string", `global.qip.deploy.micro.image=${REPOSITORY}-micro-engine:${tags["micro-engine"]}`,
    // The catalog reads the micro image from a ConfigMap once, at startup. The annotation changes its
    // pod template with the tag, so Helm restarts it.
    "--set-string", `cip-runtime-catalog.podAnnotations.e2e-micro-engine-tag=${tags["micro-engine"]}`,
  ];
  for (const role of ROLES) args.push("--set-string", `cip-${role}.image.tag=${tags[role]}`);
  // The host ports the suite addresses, from the table its URLs are built from.
  for (const role of ROLES) args.push("--set", `cip-${role}.nodePort=${hostPort(role, "k8s")}`);
  args.push("--set", `global.qip.ui.port=${proxyPort("k8s")}`);
  if (choice.hostPorts === "LoadBalancer Services") {
    for (const role of ROLES) args.push("--set", `cip-${role}.loadBalancerPort=${hostPort(role, "k8s")}`);
    args.push("--set", `global.qip.ui.loadBalancerPort=${proxyPort("k8s")}`);
  }
  // Only `enabled` follows E2E_BROKERS, so a run without the brokers leaves the engine and the catalog alone.
  const hostPortKey = choice.hostPorts === "LoadBalancer Services" ? "loadBalancerPort" : "nodePort";
  for (const overlay of OVERLAY_NAMES) {
    args.push("--set", `${overlay}.enabled=${brokersEnabled()}`);
    args.push("--set", `${overlay}.${hostPortKey}=${BROKER_PORT[overlay].k8s}`);
  }
  args.push(
    "--set-file", `kafka.tls.serverCert=${filePath("infrastructure/docker/kafka-ssl/server/kafka.crt")}`,
    "--set-file", `kafka.tls.serverKey=${filePath("infrastructure/docker/kafka-ssl/server/kafka.key")}`,
    // Both engines trust the Kafka CA; a micro domain mounts the classic engine's Secret.
    "--set-file", `cip-engine.trustedCerts.ca\\.crt=${filePath("infrastructure/docker/kafka-ssl/client/ca.crt")}`,
    "--set", `cip-runtime-catalog.microDomainResources={secret:${RELEASE}-engine-certs@/app/cert/defaultsslcertificate}`,
    // A micro domain's root file system is read-only, and it writes its truststore here.
    "--set", "cip-runtime-catalog.microDomainEmptyDirs={truststore:/app/truststore}",
  );
  return args;
}

/** A route through the proxy that answers only once the catalog behind it does. */
function proxyProbe(): string {
  return `${proxyUrl()}${apiPath("runtime-catalog", "/v1/folders")}`;
}

/** The addresses that are not serving yet, each with what it answered. */
async function notServing(): Promise<string[]> {
  const down: string[] = [];
  for (const role of ROLES) {
    const got = await httpStatus(healthUrl(role));
    if (got !== 200) down.push(`${role} (${healthUrl(role)}: ${got || "no answer"})`);
  }
  const proxied = await httpStatus(proxyProbe());
  if (proxied !== 200) down.push(`proxy (${proxyProbe()}: ${proxied || "no answer"})`);
  return down;
}

/**
 * Waits until every role and the proxy answer. A cold install pulls nothing but starts OpenSearch,
 * Postgres, and four services behind their sidecars, so the budget is generous.
 */
async function waitServing(budgetMs = 600_000): Promise<void> {
  await pollUntil(
    budgetMs,
    5_000,
    async () => {
      const down = await notServing();
      return down.length ? down.join(", ") : null;
    },
    (last) =>
      `Not serving within ${budgetMs / 1000}s after the install into ${NAMESPACE}: ` +
      `${last}. kubectl get pods -n ${NAMESPACE} shows what is wrong.`,
  );
}

/**
 * The generation of each platform Deployment, which moves whenever Helm changes its spec, the image
 * and the rest of the pod template included. A Deployment that does not exist has none.
 */
async function deploymentGenerations(): Promise<Partial<Record<ServiceRole, string>>> {
  const generations: Partial<Record<ServiceRole, string>> = {};
  for (const role of ROLES) {
    const generation = await kubectl([
      "get", "deploy", deploymentOf(role), "-n", NAMESPACE, "-o", "jsonpath={.metadata.generation}",
    ]).catch(() => "");
    if (generation.trim()) generations[role] = generation.trim();
  }
  return generations;
}

async function ensureNamespace(): Promise<void> {
  if (!(await answers(kubectl, ["get", "namespace", NAMESPACE]))) {
    await kubectl(["create", "namespace", NAMESPACE]);
  }
  await kubectl([
    "label", "--overwrite", "namespace", NAMESPACE,
    "istio-injection-", "istio.io/dataplane-mode=ambient", "istio.io/use-waypoint=waypoint",
  ]);
}

/**
 * The image each role's pod runs, for the images this run did not build. The micro engine has no
 * pod until a micro domain is deployed, so its digest is `null`.
 */
async function publishedImages(
  images: readonly SuiteImage[],
  build: ReadonlySet<SuiteImageName>,
  tags: Readonly<Record<SuiteImageName, string>>,
  pinned?: Readonly<PinnedImageTags>,
): Promise<PublishedImage[]> {
  const published: PublishedImage[] = [];
  for (const image of images) {
    if (build.has(image.name)) continue;
    published.push({
      name: image.name,
      image: `${image.repository}:${tags[image.name]}`,
      imageId: image.name === "micro-engine" ? null : await podImageId(image.name),
      ...(pinned === undefined ? {} : { pinned: true }),
    });
  }
  return published;
}

/** `microProjects` are the projects of this run that run the micro engine. */
export async function provisionK8s(
  mode: ProvisionMode,
  microProjects: readonly string[],
): Promise<ProvisionReport> {
  const startedAt = Date.now();
  const report = emptyProvisionReport(mode);

  if (mode === "never") {
    for (const [role, override] of Object.entries(await readOverrides(K8S_OVERRIDES_FILE))) {
      console.error(overrideNotice(deploymentOf(role as ServiceRole), override, K8S_OVERRIDES_FILE));
    }
    const down = await notServing();
    if (down.length) {
      throw new Error(
        `E2E_PROVISION=never and these do not answer: ${down.join(", ")}. Unset E2E_PROVISION to ` +
          `let the suite install the chart into ${NAMESPACE}.`,
      );
    }
    report.untouched = [...ROLES];
    report.durationMs = Date.now() - startedAt;
    return report;
  }

  const build = imagesToBuild();
  const images = suiteImages();
  const pinned = readPinnedImageTags(images);
  checkMicroBuild(build, microProjects, pinned);
  // E2E_BOOTSTRAP_LOG names the log of a bootstrap still running, so the cluster is checked after
  // the image builds, which need no cluster. Otherwise it is checked first, before the long build.
  const bootstrapLog = process.env.E2E_BOOTSTRAP_LOG || null;
  let cluster = bootstrapLog ? null : await readyCluster(null);

  const root = repoRoot();
  const tags = imageTags(root, images, build, pinned);
  const built = images.filter((image) => build.has(image.name));
  const missing: SuiteImage[] = [];
  for (const image of built) {
    if (!(await imageExists(`${image.repository}:${tags[image.name]}`))) missing.push(image);
  }

  await buildMissingImages(missing, process.env.E2E_PARALLEL_GO === "1", mavenInstall, async (image) => {
    const reference = `${image.repository}:${tags[image.name]}`;
    console.log(`[provision] docker build: ${reference}`);
    await stream("docker", ["build", "-t", reference, path.join(root, image.context)], root);
  });
  report.built.push(...missing.flatMap((image) => image.mavenModule ?? []));
  report.rebuilt.push(...missing.map((image) => image.name));
  cluster ??= await readyCluster(bootstrapLog);
  const { choice, devServerHost } = cluster;
  // kind skips an image the node already holds; k3d imports it again, which costs seconds.
  for (const image of built) await loadImage(choice, `${image.repository}:${tags[image.name]}`, root);

  await ensureNamespace();
  // Before the upgrade. Helm applies server-side and merges its entry into a patched one, so over a
  // `replace` of TRACING_ENABLED the upgrade failed with "may not be specified when `value` is not
  // empty".
  for (const [role, override] of Object.entries(await readOverrides(K8S_OVERRIDES_FILE))) {
    console.log(`[provision] clearing ${describeOverride(deploymentOf(role as ServiceRole), override)}`);
    await restoreDeclared(role as ServiceRole);
    report.recreated.push(role);
  }
  const before = await deploymentGenerations();
  console.log(`[provision] helm upgrade --install ${RELEASE} -n ${NAMESPACE}`);
  await stream("helm", helmArguments({ root, choice, devServerHost, tags }), root);
  await stream("kubectl", [
    "wait", "--for=condition=Programmed", "gateway/waypoint", "-n", NAMESPACE, "--timeout=180s",
  ], root);
  // Helm returns once the objects are written. Under Recreate the old pod may still answer the
  // health poll, so the rollout is awaited first.
  for (const role of ROLES) {
    await stream(
      "kubectl",
      ["rollout", "status", `deploy/${deploymentOf(role)}`, "-n", NAMESPACE, "--timeout=600s"],
      root,
    );
  }
  await waitServing();

  // A Deployment that is new, or whose spec Helm changed, is reported as `started`.
  const after = await deploymentGenerations();
  for (const role of ROLES) {
    if (before[role] === after[role]) report.untouched.push(role);
    else report.started.push(role);
  }
  report.published = await publishedImages(images, build, tags, pinned);
  report.durationMs = Date.now() - startedAt;
  return report;
}
