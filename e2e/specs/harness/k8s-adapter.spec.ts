/**
 * The Kubernetes adapter's logic that needs no cluster: the cluster kind read from the context, the
 * addresses per role and per engine kind, the micro state file a project names, the prerequisite
 * checks against a stubbed `kubectl`, the Helm arguments, `E2E_BUILD` and the Maven reactor it
 * builds, the refusal of a micro run without the micro engine, the micro-engine build profile, the
 * `kubectl top` parser, the broker overlay methods, the micro engine's address and restart, the
 * edges only the Kubernetes target adds, and the `env` patches a restart sends.
 * Shown failing: ignoring k8s' micro requirement lets its run pass the check without micro-engine.
 * Shown failing: replacing a supplied tag with `latest` broke the exact reference assertion.
 * Shown failing: falling back to `latest` for a missing pin let the build plan pass validation.
 * Shown failing: skipping the repository check let the pin file name a different repository.
 */
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { expect } from "@playwright/test";
import { platformTest as test } from "./platform-test.js";
import { K8sEnv, MICRO_LOG_HEAD_BYTES, recordedMicroDomain, type Kubectl } from "../../env/k8s.js";
import { runStateFile } from "../../env/external-settings.js";
import { readingOfTop } from "../../env/k8s-observer.js";
import {
  restartStamp,
  restorePatch,
  settingsPatch,
  type EnvVar,
} from "../../env/k8s-env-patch.js";
import {
  checkMicroBuild,
  checkPrerequisites,
  clusterChoice,
  helmArguments,
  imagesToBuild,
  imageTags,
  mavenReactor,
  readPinnedImageTags,
  suiteImages,
} from "../../env/provision/k8s.js";
import { microProjects } from "../../env/provision.js";
import { suiteProjects } from "../../playwright.config.js";
import { laneFlags } from "../../support/lanes.mjs";
import type { FullConfig } from "@playwright/test";
import { imageTag, repoRoot } from "../../env/host.js";
import { OVERLAY_READY_TIMEOUT } from "../../env/overlays.js";
import { targetSetup } from "../../env/target-setup.js";
import type { Overlay } from "../../env/index.js";
import { URL_OVERRIDES, withEnv } from "../../support/with-env.js";
import { projectCorpus, readCorpusState, seedChain } from "../../support/corpus.js";
import { BROKER_PROJECTS, K8S_PROJECTS, MICRO_BROKER_PROJECTS } from "./projects.js";
import type { Catalog } from "../../support/catalog.js";
import { deleteDomain, deployToDomain, dispatchToDomain, tokenedDomain } from "../../support/deployable.js";

const ON_K8S = {
  CIP_TARGET: "k8s",
  ...Object.fromEntries(URL_OVERRIDES.map((name) => [name, undefined])),
};

test.describe("k8s adapter", () => {
  /** A `kubectl` that answers the listed argument strings and fails every other call. */
  function stubKubectl(answers: Record<string, string>): Kubectl {
    return async (args) => {
      const key = args.join(" ");
      if (key in answers) return answers[key];
      throw new Error(`kubectl ${key}: not found`);
    };
  }

  /** A `kubectl` that records every call and answers `get pods` from `pods` in order, the last one repeated. */
  function recordingKubectl(pods: string[] = []): { calls: string[]; run: Kubectl } {
    const calls: string[] = [];
    let next = 0;
    return {
      calls,
      run: async (args) => {
        calls.push(args.join(" "));
        if (args[0] !== "get") return "";
        return pods[Math.min(next++, pods.length - 1)];
      },
    };
  }

  test.describe("provisioning", () => {
    test("reads the cluster kind off the kube-context name", () => {
      expect(clusterChoice("docker-desktop")).toMatchObject({
        kind: "docker-desktop",
        imageLoading: "host daemon",
        resolver: "10.96.0.10",
        devServerHost: "host.docker.internal",
        hostPorts: "LoadBalancer Services",
      });
      expect(clusterChoice("kind-qip")).toMatchObject({
        kind: "kind",
        name: "qip",
        imageLoading: "kind load docker-image",
        resolver: "10.96.0.10",
        // Read from the `kind` Docker network when provisioning.
        devServerHost: null,
        hostPorts: "NodePorts",
      });
      expect(clusterChoice("k3d-qip")).toMatchObject({
        kind: "k3d",
        name: "qip",
        imageLoading: "k3d image import",
        resolver: "10.43.0.10",
        devServerHost: "host.k3d.internal",
        hostPorts: "NodePorts",
      });
      for (const context of ["minikube", "kind-", "gke_project_zone_cluster", ""]) {
        expect(() => clusterChoice(context)).toThrow(/docker-desktop, kind-<name>, or k3d-<name>/);
      }
    });

    const ISTIOD = JSON.stringify({
      metadata: { name: "istiod" },
      status: { availableReplicas: 1 },
    });

    const OPERATORS = JSON.stringify({
      items: [
        {
          metadata: { name: "camel-k-operator" },
          status: { availableReplicas: 1 },
          spec: { template: { spec: { containers: [] } } },
        },
      ],
    });

    /** Every answer a cluster with all the prerequisites gives. */
    const COMPLETE: Record<string, string> = {
      "config current-context": "docker-desktop\n",
      "get --raw /readyz": "ok",
      "get crd httproutes.gateway.networking.k8s.io": "",
      "get deploy istiod -n istio-system -o json": ISTIOD,
      "get ds istio-cni-node -n istio-system -o json": JSON.stringify({ status: { desiredNumberScheduled: 1, numberReady: 1, updatedNumberScheduled: 1 } }),
      "get ds ztunnel -n istio-system -o json": JSON.stringify({ status: { desiredNumberScheduled: 1, numberReady: 1, updatedNumberScheduled: 1 } }),
      "get crd integrations.camel.apache.org": "",
      "get deploy -A -l app=camel-k,camel.apache.org/component=operator -o json": OPERATORS,
      "get --raw /apis/metrics.k8s.io/v1beta1/nodes": "{}",
    };

    function without(...keys: string[]): Record<string, string> {
      return Object.fromEntries(Object.entries(COMPLETE).filter(([key]) => !keys.includes(key)));
    }

    test("a missing prerequisite fails, naming its README section", async () => {
      await expect(checkPrerequisites(stubKubectl(COMPLETE))).resolves.toBeUndefined();

      const cases: Array<{ answers: Record<string, string>; message: RegExp }> = [
        {
          answers: without("config current-context"),
          message: /a Kubernetes cluster: kubectl has no current context\. .*README\.md#cluster/,
        },
        {
          answers: without("get --raw /readyz"),
          message: /a Kubernetes cluster: the current kube-context docker-desktop does not answer\. .*#cluster/,
        },
        {
          answers: without("get crd httproutes.gateway.networking.k8s.io"),
          message: /Gateway API CRDs: the HTTPRoute CRD is not installed\. .*#gateway-api/,
        },
        {
          answers: without("get deploy istiod -n istio-system -o json"),
          message: /Istio: no istiod Deployment in namespace istio-system\. .*#istio/,
        },
        {
          answers: {
            ...COMPLETE,
            "get deploy istiod -n istio-system -o json": ISTIOD.replace('"availableReplicas":1', '"availableReplicas":0'),
          },
          message: /Istio: istiod has no available replica\. .*#istio/,
        },
        {
          answers: without("get crd integrations.camel.apache.org"),
          message: /camel-k operator: the Integration CRD is not installed\. .*#camel-k/,
        },
        {
          answers: {
            ...COMPLETE,
            "get deploy -A -l app=camel-k,camel.apache.org/component=operator -o json": '{"items":[]}',
          },
          message: /camel-k operator: no camel-k operator Deployment has an available replica.*#camel-k/,
        },
        {
          answers: without("get --raw /apis/metrics.k8s.io/v1beta1/nodes"),
          message: /metrics-server: the metrics API does not answer.*#metrics-server/,
        },
      ];
      for (const name of ["istio-cni-node", "ztunnel"]) {
        const key = `get ds ${name} -n istio-system -o json`;
        cases.push({
          answers: without(key),
          message: new RegExp(`Istio ambient: no ${name} DaemonSet.*#istio`),
        });
        for (const status of [
          { desiredNumberScheduled: 0, numberReady: 0, updatedNumberScheduled: 0 },
          { desiredNumberScheduled: 2, numberReady: 1, updatedNumberScheduled: 2 },
          { desiredNumberScheduled: 2, numberReady: 2, updatedNumberScheduled: 1 },
        ]) {
          cases.push({
            answers: { ...COMPLETE, [key]: JSON.stringify({ status }) },
            message: new RegExp(`Istio ambient: ${name} is not ready on every node.*#istio`),
          });
        }
      }
      for (const each of cases) {
        await expect(checkPrerequisites(stubKubectl(each.answers))).rejects.toThrow(each.message);
      }

      // In order: with both the Gateway API and metrics-server missing, the Gateway API is named.
      await expect(
        checkPrerequisites(
          stubKubectl(
            without(
              "get crd httproutes.gateway.networking.k8s.io",
              "get --raw /apis/metrics.k8s.io/v1beta1/nodes",
            ),
          ),
        ),
      ).rejects.toThrow(/#gateway-api/);
    });

    // LoadBalancer ports go to Docker Desktop alone; every cluster kind gets the node ports.
    test("Helm arguments carry the tags, the values, and the ports", () => {
      const tags = {
        "runtime-catalog": "e2e-aaaaaaaaaaaa",
        engine: "e2e-bbbbbbbbbbbb",
        "sessions-management": "e2e-cccccccccccc",
        "testing-service": "e2e-dddddddddddd",
        "micro-engine": "e2e-eeeeeeeeeeee",
      };
      const desktop = helmArguments({
        root: "/repo",
        choice: clusterChoice("docker-desktop"),
        devServerHost: "host.docker.internal",
        tags,
      });
      expect(desktop.slice(0, 7)).toEqual([
        "upgrade", "--install", "cip", "/repo/infrastructure/helm/cip-dev", "-n", "cip-e2e", "-f",
      ]);
      expect(desktop).toContain("/repo/e2e/k8s/values.e2e.yaml");
      expect(desktop).toContain("cip-engine.image.tag=e2e-bbbbbbbbbbbb");
      expect(desktop).toContain("cip-testing-service.image.tag=e2e-dddddddddddd");
      expect(desktop).toContain(
        "global.qip.deploy.micro.image=ghcr.io/netcracker/qubership-integration-micro-engine:e2e-eeeeeeeeeeee",
      );
      expect(desktop).toContain("cip-runtime-catalog.podAnnotations.e2e-micro-engine-tag=e2e-eeeeeeeeeeee");
      expect(desktop).toContain("global.qip.ui.resolver=10.96.0.10");
      expect(desktop).toContain("global.qip.ui.devServer.host=host.docker.internal");
      expect(desktop).toContain("cip-runtime-catalog.loadBalancerPort=30091");
      expect(desktop).toContain("global.qip.ui.loadBalancerPort=30080");
      // The node ports are the host ports the suite's URLs name, on every cluster kind.
      expect(desktop).toContain("cip-sessions-management.nodePort=30093");

      const k3d = helmArguments({
        root: "/repo",
        choice: clusterChoice("k3d-qip"),
        devServerHost: "host.k3d.internal",
        tags,
      });
      expect(k3d).toContain("global.qip.ui.resolver=10.43.0.10");
      expect(k3d.filter((each) => each.includes("loadBalancerPort"))).toEqual([]);
      expect(k3d.filter((each) => /^cip-.*nodePort=|ui\.port=/.test(each))).toEqual([
        "cip-runtime-catalog.nodePort=30091",
        "cip-engine.nodePort=30092",
        "cip-sessions-management.nodePort=30093",
        "cip-testing-service.nodePort=30095",
        "global.qip.ui.port=30080",
      ]);
    });

    test("E2E_BROKERS switches only the brokers in the Helm arguments", () => {
      const tags = {
        "runtime-catalog": "e2e-aaaaaaaaaaaa",
        engine: "e2e-bbbbbbbbbbbb",
        "sessions-management": "e2e-cccccccccccc",
        "testing-service": "e2e-dddddddddddd",
        "micro-engine": "e2e-eeeeeeeeeeee",
      };
      const argumentsWith = (brokers: string | undefined, context: string) =>
        withEnv({ E2E_BROKERS: brokers }, () =>
          helmArguments({ root: "/repo", choice: clusterChoice(context), devServerHost: "host", tags }),
        );
      const on = argumentsWith(undefined, "kind-qip");
      expect(on.filter((each) => /^(kafka|rabbitmq|pubsub|sftp)\./.test(each))).toEqual([
        "kafka.enabled=true",
        "kafka.nodePort=30992",
        "pubsub.enabled=true",
        "pubsub.nodePort=30085",
        "rabbitmq.enabled=true",
        "rabbitmq.nodePort=30672",
        "sftp.enabled=true",
        "sftp.nodePort=30022",
        "kafka.tls.serverCert=/repo/infrastructure/docker/kafka-ssl/server/kafka.crt",
        "kafka.tls.serverKey=/repo/infrastructure/docker/kafka-ssl/server/kafka.key",
      ]);
      // Helm reads `\.` as a dot inside the key, so the Secret holds `ca.crt`.
      expect(on).toContain("cip-engine.trustedCerts.ca\\.crt=/repo/infrastructure/docker/kafka-ssl/client/ca.crt");
      expect(on).toContain(
        "cip-runtime-catalog.microDomainResources={secret:cip-engine-certs@/app/cert/defaultsslcertificate}",
      );
      expect(on).toContain("cip-runtime-catalog.microDomainEmptyDirs={truststore:/app/truststore}");
      // Each value file follows its flag: --set-file reads the path, --set would install the path itself.
      for (const file of on.filter((each) => each.includes("/repo/infrastructure/docker/kafka-ssl/"))) {
        expect(on[on.indexOf(file) - 1], file).toBe("--set-file");
      }

      const desktop = argumentsWith(undefined, "docker-desktop");
      expect(desktop).toContain("rabbitmq.loadBalancerPort=30672");
      expect(desktop.filter((each) => /^(kafka|rabbitmq|pubsub|sftp)\.nodePort/.test(each))).toEqual([]);

      // Off, only the switches differ: the engine and the catalog keep their pod templates.
      const off = argumentsWith("0", "kind-qip");
      expect(off.filter((each) => each.endsWith(".enabled=false"))).toEqual([
        "kafka.enabled=false",
        "pubsub.enabled=false",
        "rabbitmq.enabled=false",
        "sftp.enabled=false",
      ]);
      expect(off.map((each) => each.replace(/\.enabled=false$/, ".enabled=true"))).toEqual(on);
    });

    test("the micro engine tag follows its Quarkus profiles", () => {
      const micro = suiteImages().find((each) => each.name === "micro-engine");
      expect(micro?.mavenArgs).toEqual(["-Dquarkus.profile=development,no-m2m"]);
      // A tag over the sources alone would reuse an image built with the default `prod` profile.
      expect(imageTag(repoRoot(), micro!.sources, micro!.mavenArgs)).not.toBe(
        imageTag(repoRoot(), micro!.sources),
      );
    });

    test("E2E_BUILD names the images built from the checkout", () => {
      const every = ["runtime-catalog", "engine", "sessions-management", "testing-service", "micro-engine"];
      const built = (raw: string | undefined) => [...imagesToBuild(raw)].sort();
      expect(built(undefined)).toEqual([...every].sort());
      expect(built("")).toEqual([...every].sort());
      expect(built(" , ")).toEqual([...every].sort());
      expect(built("all")).toEqual([...every].sort());
      expect(built("all,micro-engine")).toEqual([...every].sort());
      expect(built("engine")).toEqual(["engine"]);
      expect(built(" engine, ,runtime-catalog ")).toEqual(["engine", "runtime-catalog"]);
      expect(built("none")).toEqual([]);
      expect(built("none,micro-engine")).toEqual(["micro-engine"]);
      expect(() => imagesToBuild("engine,ui")).toThrow(
        "E2E_BUILD names ui, which the suite has no image for. It takes a comma list of " +
          "runtime-catalog, engine, sessions-management, testing-service, micro-engine, or all, or none.",
      );
    });

    test("Helm tags a built image by its hash, the rest latest", () => {
      const images = suiteImages();
      const hashOf = (name: string) => {
        const image = images.find((each) => each.name === name)!;
        return imageTag(repoRoot(), image.sources, image.mavenArgs);
      };
      const tagArguments = (build: string | undefined) => {
        const tags = imageTags(repoRoot(), images, imagesToBuild(build));
        return helmArguments({ root: "/repo", choice: clusterChoice("kind-qip"), devServerHost: "host", tags }).filter(
          (each) => /\.image\.tag=|micro\.image=/.test(each),
        );
      };
      const expected = (built: string[]) => {
        const tag = (name: string) => (built.includes(name) ? hashOf(name) : "latest");
        return [
          `global.qip.deploy.micro.image=ghcr.io/netcracker/qubership-integration-micro-engine:${tag("micro-engine")}`,
          `cip-runtime-catalog.image.tag=${tag("runtime-catalog")}`,
          `cip-engine.image.tag=${tag("engine")}`,
          `cip-sessions-management.image.tag=${tag("sessions-management")}`,
          `cip-testing-service.image.tag=${tag("testing-service")}`,
        ];
      };
      const every = ["runtime-catalog", "engine", "sessions-management", "testing-service", "micro-engine"];
      expect(tagArguments("engine")).toEqual(expected(["engine"]));
      expect(tagArguments(undefined)).toEqual(expected(every));
      expect(tagArguments("")).toEqual(expected(every));
      expect(tagArguments("none")).toEqual(expected([]));
      expect(tagArguments("none,micro-engine")).toEqual(expected(["micro-engine"]));
      expect(tagArguments("all,micro-engine")).toEqual(expected(every));
      expect(() => tagArguments("engin")).toThrow(/E2E_BUILD names engin/);
    });

    test("a partial build keeps exact operator pins for omitted images", () => {
      const directory = fs.mkdtempSync(path.join(os.tmpdir(), "e2e-pinned-images-"));
      try {
        const images = suiteImages();
        const baselineTags = imageTags(repoRoot(), images, imagesToBuild("all"));
        const references = Object.fromEntries(images.map((image) => [image.name, `${image.repository}:${baselineTags[image.name]}`]));
        references.engine = "ghcr.io/netcracker/qubership-integration-engine:old-engine";
        const file = path.join(directory, "images.json");
        fs.writeFileSync(file, JSON.stringify(references));
        const pinned = readPinnedImageTags(images, file);
        const tags = imageTags(repoRoot(), images, imagesToBuild("engine"), pinned);
        expect(tags.engine).toBe(baselineTags.engine);
        for (const image of images.filter((entry) => entry.name !== "engine")) {
          expect(`${image.repository}:${tags[image.name]}`).toBe(references[image.name]);
        }
        const args = helmArguments({ root: "/repo", choice: clusterChoice("docker-desktop"), devServerHost: "host", tags });
        expect(args).toContain(`cip-runtime-catalog.image.tag=${baselineTags["runtime-catalog"]}`);
        expect(args).toContain(`global.qip.deploy.micro.image=${references["micro-engine"]}`);
        expect(args.some((argument) => argument.endsWith("=latest") || argument.endsWith(":latest"))).toBe(false);
        expect(imageTags(repoRoot(), images, imagesToBuild("none"), pinned)).toEqual(pinned);
        expect(() => checkMicroBuild(imagesToBuild("engine"), ["runtime-micro"], pinned)).not.toThrow();
      } finally {
        fs.rmSync(directory, { recursive: true, force: true });
      }
    });

    test("pin mode requires every omitted image", () => {
      const images = suiteImages();
      expect(() => imageTags(repoRoot(), images, imagesToBuild("engine"), {})).toThrow(
        "E2E_PINNED_IMAGES_FILE does not pin omitted image runtime-catalog",
      );
      expect(() => imageTags(repoRoot(), images, imagesToBuild("all"), {})).not.toThrow();
      expect(() => checkMicroBuild(imagesToBuild("engine"), ["runtime-micro"], { "micro-engine": "latest" })).toThrow(
        "leaves out micro-engine",
      );
    });

    test("pin files require known image repositories", () => {
      const directory = fs.mkdtempSync(path.join(os.tmpdir(), "e2e-pinned-images-"));
      try {
        const file = path.join(directory, "images.json");
        const images = suiteImages();
        expect(withEnv({ E2E_PINNED_IMAGES_FILE: undefined }, () => readPinnedImageTags(images))).toBeUndefined();
        fs.writeFileSync(file, JSON.stringify({ ui: "nginx:stable" }));
        expect(() => readPinnedImageTags(images, file)).toThrow("names unknown image ui");
        fs.writeFileSync(file, JSON.stringify({ engine: "other/engine:baseline" }));
        expect(() => readPinnedImageTags(images, file)).toThrow("requires a ghcr.io/netcracker/qubership-integration-engine:<tag>");
      } finally {
        fs.rmSync(directory, { recursive: true, force: true });
      }
    });

    test("one Maven reactor installs every module the build lists", () => {
      const images = suiteImages();
      const pick = (...names: string[]) => images.filter((each) => names.includes(each.name));
      expect(mavenReactor(pick("engine", "runtime-catalog"))).toEqual({
        modules: ["runtime-catalog", "engine"],
        args: ["-T", "1C"],
      });
      // The Quarkus profile goes to the whole reactor, and no Spring module reads it.
      expect(mavenReactor(pick("engine", "micro-engine"))).toEqual({
        modules: ["engine", "micro-engine"],
        args: ["-T", "1C", "-Dquarkus.profile=development,no-m2m"],
      });
      // The Go service's Dockerfile builds it, so Maven has nothing to do.
      expect(mavenReactor(pick("testing-service"))).toBeNull();
    });

    test("a micro project refuses a build without micro-engine", () => {
      /** The k8s projects, in the shape `FullConfig` carries them, for a command line. */
      const configFor = (...argv: string[]) => {
        const projects = withEnv({ E2E_BROKERS: undefined }, () => suiteProjects(targetSetup("k8s"))).map(
          (each) => ({ ...each, dependencies: each.dependencies ?? [], use: each.use ?? {}, metadata: each.metadata ?? {} }),
        );
        return { argv: ["node", "playwright", "test", ...argv], projects } as unknown as FullConfig;
      };
      expect(microProjects(configFor("--project=seed"))).toEqual([]);
      const customResources = microProjects(configFor("--project=k8s"));
      expect(() => checkMicroBuild(imagesToBuild("none"), customResources)).toThrow("leaves out micro-engine");
      expect(customResources).toEqual(["k8s"]);
      expect(() => checkMicroBuild(imagesToBuild("micro-engine"), customResources)).not.toThrow();
      expect(() => checkMicroBuild(imagesToBuild("none"), microProjects(configFor("--project=seed")))).not.toThrow();
      expect(microProjects(configFor(...laneFlags("classic")))).toEqual([]);
      expect(microProjects(configFor(...laneFlags("ui")))).toEqual([]);
      expect(microProjects(configFor(...laneFlags("micro"))).sort()).toEqual([
        "brokers-micro",
        "brokers-micro-seed",
        "k8s",
        "runtime-micro",
        "runtime-micro-redeploy",
        "seed-micro",
      ]);
      // A run that selects nothing runs every project, the micro ones among them.
      expect(microProjects(configFor())).toContain("env-micro");

      const engineOnly = imagesToBuild("engine");
      expect(() => checkMicroBuild(engineOnly, [])).not.toThrow();
      expect(() => checkMicroBuild(imagesToBuild("engine,micro-engine"), ["seed-micro"])).not.toThrow();
      expect(() =>
        withEnv({ E2E_BUILD: "engine" }, () => checkMicroBuild(engineOnly, ["seed-micro", "runtime-micro"])),
      ).toThrow(
        "E2E_BUILD=engine leaves out micro-engine, and this run selects seed-micro, runtime-micro, which run " +
          "the micro engine. The published micro-engine image is a prod build the chart cannot start. Add " +
          "micro-engine to E2E_BUILD, or select no micro project.",
      );
    });

    test("an image tag follows the contents of its sources only", () => {
      const root = fs.mkdtempSync(path.join(os.tmpdir(), "e2e-image-tag-"));
      try {
        fs.mkdirSync(path.join(root, "module/src"), { recursive: true });
        fs.writeFileSync(path.join(root, "module/src/Main.java"), "class Main {}");
        fs.writeFileSync(path.join(root, "module/pom.xml"), "<project/>");
        fs.writeFileSync(path.join(root, "module/README.md"), "notes");
        const sources = ["module/src", "module/pom.xml"];
        const first = imageTag(root, sources);
        expect(first).toMatch(/^e2e-[0-9a-f]{12}$/);

        fs.writeFileSync(path.join(root, "module/README.md"), "other notes");
        expect(imageTag(root, sources), "a file outside the sources changed the tag").toBe(first);

        fs.writeFileSync(path.join(root, "module/src/Main.java"), "class Main { int x; }");
        const edited = imageTag(root, sources);
        expect(edited, "a changed source file left the tag as it was").not.toBe(first);

        fs.writeFileSync(path.join(root, "module/src/Other.java"), "class Other {}");
        expect(imageTag(root, sources), "a new source file left the tag as it was").not.toBe(edited);
      } finally {
        fs.rmSync(root, { recursive: true, force: true });
      }
    });
  });

  test.describe("addresses", () => {
    test("addresses a chain on the engine kind the project runs", () => {
      withEnv(ON_K8S, () => {
        const classic = new K8sEnv({ engineKind: "classic" });
        expect(classic.apiUrl("runtime-catalog", "/v1/folders")).toMatch(/^http:\/\/localhost:30080\/api\//);
        expect(classic.uiUrl("chains")).toBe("http://localhost:30080/chains");
        expect(classic.chainUrl("e2e/echo")).toBe("http://localhost:30092/routes/e2e/echo");
        expect(classic.chainUrl("/e2e/echo")).toBe("http://localhost:30092/routes/e2e/echo");
        expect(classic.engineUrl()).toBe("http://localhost:30092");
        expect(classic.engineMetricsUrl()).toBe("http://localhost:30092/actuator/prometheus");

        // A micro domain has no host port; the proxy reaches its Service by the name the catalog gives it.
        const micro = new K8sEnv({ engineKind: "micro", microDomain: () => "e2e-run1-micro" });
        const microEngine = "http://localhost:30080/e2e/svc/cip-engine-e2e-run1-micro-v1";
        expect(micro.chainUrl("micro/e2e/echo")).toBe(`${microEngine}/routes/micro/e2e/echo`);
        expect(micro.engineUrl()).toBe(microEngine);
        expect(micro.engineMetricsUrl()).toBe(`${microEngine}/metrics`);
        expect(micro.url("engine")).toBe("http://localhost:30092");
        const unseeded = new K8sEnv({
          engineKind: "micro",
          microDomain: () => recordedMicroDomain(path.join(os.tmpdir(), "e2e-no-micro-corpus.json")),
        });
        expect(() => unseeded.chainUrl("x")).toThrow(/seed-micro/);
        expect(() => unseeded.engineUrl()).toThrow(/seed-micro/);
      });
    });

    function standaloneCorpus(file: string, runToken: string) {
      const settings = { run: "report-id", micro: { runToken } };
      fs.writeFileSync(file, JSON.stringify({ run: "ab12cd", domain: "own", chains: [], services: [] }));
      return withEnv({ QIP_E2E_EXTERNAL: JSON.stringify(settings) }, () =>
        readCorpusState({ engineKind: "micro", microDomainState: file }));
    }

    test("standalone micro accepts the fixture token", ({}, info) => {
      expect(standaloneCorpus(info.outputPath("micro.json"), "ab12cd").run).toBe("ab12cd");
    });

    test("standalone micro rejects a stale fixture token", ({}, info) => {
      expect(() => standaloneCorpus(info.outputPath("micro.json"), "cd34ab")).toThrow(/ab12cd.*cd34ab/);
    });

    test("external runs use their state directory", ({}, info) => {
      const stateDir = info.outputPath("state");
      withEnv({ QIP_E2E_EXTERNAL: JSON.stringify({ run: "other1", stateDir }) }, () => {
        expect(runStateFile("own-micro-corpus.json")).toBe(path.join(stateDir, "own-micro-corpus.json"));
      });
    });

    test("external runs reject a different corpus token", ({}, info) => {
      const file = info.outputPath("micro.json");
      fs.writeFileSync(file, JSON.stringify({ run: "run2", domain: "own", chains: [], services: [] }));
      withEnv({ QIP_E2E_EXTERNAL: JSON.stringify({ run: "other1" }) }, () => {
        expect(() => readCorpusState({ engineKind: "micro", microDomainState: file })).toThrow(/run2.*other1/);
      });
    });

    test("the full suite uses its fixture token before the report ID", ({}, info) => {
      const file = info.outputPath("micro.json");
      fs.writeFileSync(file, JSON.stringify({ run: "run2", domain: "own", chains: [], services: [] }));
      const settings = { run: "other1", full: { runToken: "run2" } };
      withEnv({ QIP_E2E_EXTERNAL: JSON.stringify(settings) }, () => {
        expect(readCorpusState({ engineKind: "micro", microDomainState: file }).run).toBe("run2");
      });
    });

    test("a micro project reads its domain from its state file", () => {
      const dir = fs.mkdtempSync(path.join(os.tmpdir(), "e2e-micro-state-"));
      try {
        const state = path.join(dir, "own-micro-corpus.json");
        const chains = [{ fixture: "http-echo", id: "c1" }, { fixture: "choice", id: "c2" }];
        fs.writeFileSync(state, JSON.stringify({ run: "run2", domain: "e2e-run2-own", chains, services: [] }));
        const ownEngine = "http://localhost:30080/e2e/svc/cip-engine-e2e-run2-own-v1";

        withEnv(ON_K8S, () => {
          expect(targetSetup("k8s").createEnv("micro", state).engineUrl()).toBe(ownEngine);
        });

        const use = { engineKind: "micro", microDomainState: state } as const;
        const corpus = readCorpusState(use);
        expect(corpus.run).toBe("run2");
        expect(seedChain(corpus, "http-echo").id).toBe("c1");
        const micro = projectCorpus(use);
        expect(micro.chains).toEqual(chains);
        expect(micro.domain).toBe("e2e-run2-own");
        // A chain with no HTTP route; a spec that lists the corpus meets it on both engines.
        expect(micro.fixtures).toContain("scheduler-basic");

        const missing = path.join(dir, "absent.json");
        expect(() => projectCorpus({ engineKind: "micro", microDomainState: missing })).toThrow(missing);
        expect(() => targetSetup("k8s").createEnv("micro", missing).engineUrl()).toThrow(missing);
      } finally {
        fs.rmSync(dir, { recursive: true, force: true });
      }
    });

    test("records a tokened domain until it is deleted", async () => {
      const dir = fs.mkdtempSync(path.join(os.tmpdir(), "e2e-tokened-domain-"));
      try {
        const record = path.join(dir, "redeploy.json");
        const target = tokenedDomain("run3", "placeholder-redeploy", record);
        expect(target.domain).toBe("e2e-run3-placeholder-redeploy");
        const calls: string[] = [];
        const catalog = {
          deployChains: async (ids: string[], domains: string[]) => {
            calls.push(`deployChains ${ids.join(",")} ${domains.join(",")}`);
            return ids.map((chainId) => ({ chainId, status: "CREATED" }));
          },
          deleteCustomResource: async (name: string) => {
            calls.push(`deleteCustomResource ${name}`);
          },
        } as unknown as Catalog;

        // A chain with no route, so the route poll has nothing to call.
        await deployToDomain(catalog, target, [{ id: "c1", name: "e2e-run3-x", contextPath: "" }]);
        withEnv(ON_K8S, () => {
          const engine = "http://localhost:30080/e2e/svc/cip-engine-e2e-run3-placeholder-redeploy-v1";
          expect(target.env.engineUrl()).toBe(engine);
          expect(targetSetup("k8s").createEnv("micro", record).engineUrl()).toBe(engine);
        });

        await deleteDomain(catalog, target);
        expect(fs.existsSync(record)).toBe(false);
        expect(calls).toEqual([
          "deployChains c1 e2e-run3-placeholder-redeploy",
          "deleteCustomResource e2e-run3-placeholder-redeploy",
        ]);
      } finally {
        fs.rmSync(dir, { recursive: true, force: true });
      }
    });

    // It waits for no route.
    test("a dispatch returns once the catalog accepts every chain", async () => {
      const target = tokenedDomain("run4", "broken-chain");
      const accepting = {
        deployChains: async (ids: string[]) => ids.map((chainId) => ({ chainId, status: "CREATED" })),
      } as unknown as Catalog;
      // Nothing answers on this route, so a route poll would run out its timeout.
      const routed = [{ id: "c1", name: "e2e-run4-x", contextPath: "e2e-run4-x" }];
      await dispatchToDomain(accepting, target, routed);

      const dropping = { deployChains: async () => [] } as unknown as Catalog;
      await expect(dispatchToDomain(dropping, target, routed)).rejects.toThrow("every chain needs one CREATED row");
    });
  });

  test.describe("broker overlays", () => {
    /** A broker pod as `kubectl get pods -o json` lists it, beside a terminating one the adapter skips. */
    function brokerPods(name: string, restartCount: number, ready: boolean): string {
      return JSON.stringify({
        items: [
          {
            metadata: { name: `${name}-old`, deletionTimestamp: "2026-10-13T00:00:00Z" },
            status: { containerStatuses: [{ name, restartCount: 0, ready: false }] },
          },
          {
            metadata: { name: `${name}-live` },
            status: { containerStatuses: [{ name, restartCount, ready }] },
          },
        ],
      });
    }

    /** A host probe that records, per call, how many `kubectl` calls ran before it, and reports ready. */
    function recordingProbe(calls: string[]): { probed: string[]; overlayReady: (overlay: Overlay) => () => Promise<null> } {
      const probed: string[] = [];
      return {
        probed,
        overlayReady: (overlay) => async () => {
          probed.push(`${overlay} after ${calls.length} kubectl calls`);
          return null;
        },
      };
    }

    test("ensureOverlay waits for the rollout, then the host port", async () => {
      const { calls, run } = recordingKubectl();
      const { probed, overlayReady } = recordingProbe(calls);
      const env = new K8sEnv({ engineKind: "classic", kubectl: run, overlayReady });
      await env.ensureOverlay("pubsub");
      expect(calls).toEqual([`rollout status deploy/pubsub -n cip-e2e --timeout=${OVERLAY_READY_TIMEOUT / 1000}s`]);
      expect(probed).toEqual(["pubsub after 1 kubectl calls"]);
    });

    test("restartOverlay waits for a new, Ready container", async () => {
      // Right after `kill 1` the old container can still read Ready with the same restartCount.
      const { calls, run } = recordingKubectl([
        brokerPods("kafka", 2, true),
        brokerPods("kafka", 2, true),
        brokerPods("kafka", 3, true),
      ]);
      const { probed, overlayReady } = recordingProbe(calls);
      const env = new K8sEnv({ engineKind: "classic", kubectl: run, overlayReady });
      await env.restartOverlay("kafka");
      expect(calls).toEqual([
        "get pods -n cip-e2e -l app=kafka -o json",
        "exec deploy/kafka -n cip-e2e -c kafka -- sh -c kill 1",
        "get pods -n cip-e2e -l app=kafka -o json",
        "get pods -n cip-e2e -l app=kafka -o json",
      ]);
      expect(probed).toEqual(["kafka after 4 kubectl calls"]);
    });

    test("restartOverlay polls while the container is not Ready", async () => {
      const { calls, run } = recordingKubectl([
        brokerPods("rabbitmq", 0, true),
        brokerPods("rabbitmq", 1, false),
        brokerPods("rabbitmq", 1, true),
      ]);
      const env = new K8sEnv({ engineKind: "classic", kubectl: run, overlayReady: () => async () => null });
      await env.restartOverlay("rabbitmq");
      expect(calls.filter((each) => each.startsWith("get pods"))).toHaveLength(3);
    });
  });

  test.describe("micro engine", () => {
    /** The pods of a micro domain as `kubectl get pods -o json` lists them, each `[name, deleted, integration Ready]`. */
    function microPods(...pods: [string, boolean, boolean][]): string {
      return JSON.stringify({
        items: pods.map(([name, deleted, ready]) => ({
          metadata: { name, ...(deleted ? { deletionTimestamp: "2026-10-14T00:00:00Z" } : {}) },
          status: {
            podIP: `ip-of-${name}`,
            containerStatuses: [
              { name: "istio-proxy", restartCount: 0, ready: true },
              { name: "integration", restartCount: 0, ready },
            ],
          },
        })),
      });
    }

    const MICRO_SELECTOR = "camel.apache.org/integration=cip-engine-e2e-run1-micro-v1";

    test("the engine address is the domain's live pod", async () => {
      const { calls, run } = recordingKubectl([microPods(["old", true, false], ["live", false, true])]);
      const env = new K8sEnv({ engineKind: "micro", microDomain: () => "e2e-run1-micro", kubectl: run });
      expect(await env.address("engine")).toBe("ip-of-live");
      expect(calls).toEqual([`get pods -n cip-e2e -l ${MICRO_SELECTOR} -o json`]);
    });

    test("a restart waits for a Ready replacement to answer", async () => {
      // The deleted pod is listed live at first; the replacement is then not Ready, then Ready while its
      // engine still answers 503.
      const { calls, run } = recordingKubectl([
        microPods(["old", false, true]),
        microPods(["old", false, true]),
        microPods(["old", true, true], ["new", false, false]),
        microPods(["new", false, true]),
      ]);
      const statuses = [503, 200];
      const probed: string[] = [];
      const env = new K8sEnv({
        engineKind: "micro",
        microDomain: () => "e2e-run1-micro",
        kubectl: run,
        httpStatus: async (url) => {
          probed.push(url);
          return statuses.shift() ?? 0;
        },
      });
      await env.restart("engine");
      expect(calls).toEqual([
        `get pods -n cip-e2e -l ${MICRO_SELECTOR} -o json`,
        "delete pod old -n cip-e2e --wait=false",
        `get pods -n cip-e2e -l ${MICRO_SELECTOR} -o json`,
        `get pods -n cip-e2e -l ${MICRO_SELECTOR} -o json`,
        `get pods -n cip-e2e -l ${MICRO_SELECTOR} -o json`,
        `get pods -n cip-e2e -l ${MICRO_SELECTOR} -o json`,
      ]);
      // Probed only once the replacement's engine container is Ready, and until it answers 200.
      expect(probed).toHaveLength(2);
      for (const url of probed) expect(url).toMatch(/\/e2e\/svc\/cip-engine-e2e-run1-micro-v1\/q\/health\/ready$/);
    });

    test("a restart fails unless one Ready pod replaces the old", async () => {
      const restart = async (replacements: string) => {
        const { run } = recordingKubectl([microPods(["old", false, true]), replacements]);
        const env = new K8sEnv({
          engineKind: "micro",
          microDomain: () => "e2e-run1-micro",
          kubectl: run,
          httpStatus: async () => 200,
          microRestartTimeout: 50,
        });
        return String(await env.restart("engine").catch((cause: unknown) => cause));
      };
      expect(await restart(microPods(["old", true, true], ["new", false, false]))).toContain(
        "micro pod old was deleted and no pod replaced it within 50ms (container integration of new is not Ready)",
      );
      expect(await restart(microPods(["new", false, true], ["newer", false, true]))).toContain("(2 pods replace old)");
    });

    const MICRO_LOG = "logs deploy/cip-engine-e2e-run1-micro-v1 -c integration";

    test("evidence holds the log, the pod, and the Integration", async () => {
      const run = stubKubectl({
        [`${MICRO_LOG} --limit-bytes=${MICRO_LOG_HEAD_BYTES} -n cip-e2e`]: "\u001b[38;5;231m[INFO ] the engine started",
        [`describe pods -l ${MICRO_SELECTOR} -n cip-e2e`]: "Events: Started",
        "get integrations.camel.apache.org cip-engine-e2e-run1-micro-v1 -o yaml -n cip-e2e": "phase: Running",
      });
      const env = new K8sEnv({ engineKind: "micro", microDomain: () => "e2e-run1-micro", kubectl: run });
      // The stub refuses `--previous`, as kubectl does for a container that never restarted.
      expect(await env.engineEvidence()).toEqual([
        { name: "micro-pod.log", body: "[INFO ] the engine started" },
        { name: "micro-pod.describe.txt", body: "Events: Started" },
        { name: "micro-integration.yaml", body: "phase: Running" },
      ]);
    });

    test("evidence holds a long log's ends and the previous log", async () => {
      const head = "s".repeat(MICRO_LOG_HEAD_BYTES);
      const run = stubKubectl({
        [`${MICRO_LOG} --limit-bytes=${MICRO_LOG_HEAD_BYTES} -n cip-e2e`]: head,
        [`${MICRO_LOG} --tail=1500 -n cip-e2e`]: "the last request failed",
        [`${MICRO_LOG} --previous --tail=1500 -n cip-e2e`]: "the container was killed",
      });
      const env = new K8sEnv({ engineKind: "micro", microDomain: () => "e2e-run1-micro", kubectl: run });
      const evidence = Object.fromEntries((await env.engineEvidence()).map((each) => [each.name, each.body]));
      expect(evidence["micro-pod.log"]).toBe(`${head}\n\n--- the last 1500 lines ---\nthe last request failed`);
      expect(evidence["micro-pod.previous.log"]).toBe("the container was killed");
      // A kubectl call that fails puts its error in the attachment, so the rest still arrives.
      expect(evidence["micro-integration.yaml"]).toMatch(/^kubectl get integrations\.camel\.apache\.org .* failed: /);
    });
  });

  test("kubectl top counts the service container, not the sidecar", () => {
    const reading = readingOfTop([
      "cip-engine-v1-7d9c9b7f5-abcde   cip-engine    250m   812Mi",
      "cip-engine-v1-7d9c9b7f5-abcde   istio-proxy   40m    60Mi",
      "cip-runtime-catalog-v1-5f7-xyz   cip-runtime-catalog   1   1Gi",
      "cip-postgres-6b8d-qwert   postgres   5m   40Mi",
      "",
    ]);
    expect(reading).toEqual([
      { role: "engine", memoryBytes: 812 * 1024 ** 2, cpuPercent: 25, samples: 1 },
      { role: "runtime-catalog", memoryBytes: 1024 ** 3, cpuPercent: 100, samples: 1 },
    ]);
  });

  test("the k8s target adds its projects with their edges", () => {
    const setup = withEnv({ E2E_BROKERS: undefined }, () => targetSetup("k8s"));
    expect(setup.projects.map((each) => each.name)).toEqual([...K8S_PROJECTS, ...BROKER_PROJECTS, ...MICRO_BROKER_PROJECTS]);
    // brokers-seed and brokers keep their Compose edges, which target.spec.ts pins.
    const k8sEdges = [...K8S_PROJECTS, "brokers-restart", ...MICRO_BROKER_PROJECTS];
    expect(
      setup.projects
        .filter((each) => k8sEdges.includes(each.name))
        .map((each) => ({
          name: each.name,
          dependencies: each.dependencies,
          teardown: each.teardown,
          engineKind: each.use?.engineKind,
        })),
    ).toEqual([
      { name: "k8s", dependencies: ["seed"], teardown: undefined, engineKind: undefined },
      { name: "seed-micro", dependencies: undefined, teardown: "suite-teardown", engineKind: "micro" },
      { name: "runtime-micro", dependencies: ["seed-micro", "tooling"], teardown: undefined, engineKind: "micro" },
      { name: "runtime-micro-redeploy", dependencies: ["seed-micro"], teardown: undefined, engineKind: "micro" },
      { name: "global-micro", dependencies: ["global", "seed-micro"], teardown: undefined, engineKind: "micro" },
      { name: "env-micro", dependencies: ["global-micro", "runtime-micro", "brokers-restart"], teardown: undefined, engineKind: "micro" },
      { name: "brokers-restart", dependencies: ["brokers", "brokers-micro", "global"], teardown: undefined, engineKind: undefined },
      { name: "brokers-micro-seed", dependencies: undefined, teardown: "suite-teardown", engineKind: "micro" },
      { name: "brokers-micro", dependencies: ["brokers-seed", "brokers-micro-seed"], teardown: undefined, engineKind: "micro" },
    ]);
    expect(setup.absent).toEqual([
      { name: "env: specs/env/ai-recovery-lifecycle.spec.ts", reason: "owned Compose AI-service lifecycle" },
    ]);
    // Only a tagged case stays classic: runtime-micro runs every file of specs/runtime/.
    const runtimeMicro = setup.projects.find((each) => each.name === "runtime-micro");
    expect(runtimeMicro?.grepInvert).toEqual(/@classic-only/);
    expect(runtimeMicro?.testIgnore).toBeUndefined();
  });

  test.describe("env patches", () => {
    /** The engine container's `env` as the chart renders it: a ConfigMap reference and a plain value. */
    const ENGINE_ENV: EnvVar[] = [
      { name: "CONSUL_URL", valueFrom: { configMapKeyRef: { name: "cip-env", key: "CONSUL_URL" } } },
      { name: "TRACING_ENABLED", valueFrom: { configMapKeyRef: { name: "cip-env", key: "TRACING_ENABLED" } } },
      { name: "MONITORING_ENABLED", value: "true" },
    ];

    test("adds an undeclared variable at the end of the env", () => {
      expect(settingsPatch(1, ENGINE_ENV, { CIP_EXPORT_LEGACY_FORMAT: "true" })).toEqual([
        {
          op: "add",
          path: "/spec/template/spec/containers/1/env/-",
          value: { name: "CIP_EXPORT_LEGACY_FORMAT", value: "true" },
        },
      ]);
    });

    // Replaced whole, so no valueFrom stays beside the value.
    test("replaces a configMapKeyRef variable whole", () => {
      expect(settingsPatch(0, ENGINE_ENV, { TRACING_ENABLED: "true" })).toEqual([
        {
          op: "replace",
          path: "/spec/template/spec/containers/0/env/1",
          value: { name: "TRACING_ENABLED", value: "true" },
        },
      ]);
    });

    test("replaces a plain variable at its own index", () => {
      expect(settingsPatch(0, ENGINE_ENV, { MONITORING_ENABLED: "false", NEW_ONE: "x" })).toEqual([
        {
          op: "replace",
          path: "/spec/template/spec/containers/0/env/2",
          value: { name: "MONITORING_ENABLED", value: "false" },
        },
        {
          op: "add",
          path: "/spec/template/spec/containers/0/env/-",
          value: { name: "NEW_ONE", value: "x" },
        },
      ]);
    });

    test("a restore replaces the env and keeps the annotations", () => {
      expect(restorePatch(0, ENGINE_ENV)).toEqual([
        { op: "replace", path: "/spec/template/spec/containers/0/env", value: ENGINE_ENV },
      ]);
      const now = "2026-09-25T00:00:00.000Z";
      // The chart's sidecar opt-out is one such annotation; an `add` of the whole map would drop it.
      expect(restartStamp({ "sidecar.istio.io/inject": "false" }, now)).toEqual({
        op: "add",
        path: "/spec/template/metadata/annotations/kubectl.kubernetes.io~1restartedAt",
        value: now,
      });
      expect(restartStamp(undefined, now)).toEqual({
        op: "add",
        path: "/spec/template/metadata/annotations",
        value: { "kubectl.kubernetes.io/restartedAt": now },
      });
    });
  });
});
