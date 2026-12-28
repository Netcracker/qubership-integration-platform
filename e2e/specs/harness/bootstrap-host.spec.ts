import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { spawn, type ChildProcess } from "node:child_process";
import { test, expect } from "@playwright/test";
import { bashExecutable, repoRoot } from "../../env/host.js";
import { stopGroup } from "../../support/process-group.js";

const made: string[] = [];
const running = new Map<ChildProcess, Promise<number | null>>();

async function bootstrap(args: string[], { failCni = false, existing = false, asset = "", downloadFailures = 0 } = {}) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "e2e-bootstrap-"));
  made.push(dir);
  const log = path.join(dir, "commands");
  const stubs = path.join(dir, "tools.sh");
  fs.writeFileSync(log, "");
  // Source the stubs in Git Bash to avoid a Node startup for every command.
  fs.writeFileSync(stubs, String.raw`
fake_tool() {
  printf '%s\0' "$#" "$@" >> "$HOST_BOOTSTRAP_LOG"
  local tool="$1"
  shift
  if [[ -n "$HOST_FAIL_CNI" && "$tool" == kubectl ]]; then
    case " $* " in
      *" daemonset/istio-cni-node "*|*" daemonset/ztunnel "*) return 19 ;;
    esac
  fi
  case "$tool:$*" in
    "kind:get clusters")
      if [[ -n "$HOST_EXISTING_KIND" ]]; then echo qip; fi
      ;;
    "kubectl:config current-context") echo docker-desktop ;;
    kubectl:*" get deployment metrics-server "*) echo 'v0.9.0 --kubelet-insecure-tls' ;;
    curl:*)
      while (( $# > 0 )) && [[ "$1" != --output ]]; do shift; done
      [[ "$#" -ge 2 ]] || return 23
      if [[ "$3" == *"/$HOST_FAILED_ASSET?"* ]] && (( HOST_DOWNLOAD_FAILURES > 0 )); then
        HOST_DOWNLOAD_FAILURES=$((HOST_DOWNLOAD_FAILURES - 1))
        echo 'curl: (22) The requested URL returned error: 618' >&2
        return 22
      fi
      if [[ "$3" == */standard-install.yaml\?* ]]; then
        echo 'kind: CustomResourceDefinition' > "$2"
      else
        echo 'kind: Deployment' > "$2"
      fi
      ;;
    "kubectl:apply -f "*|"kubectl:apply --server-side --force-conflicts -f "*)
      local manifest="$3"
      if [[ "$2" == --server-side ]]; then manifest="$5"; fi
      if [[ "$manifest" == https://* ]]; then
        if [[ "$manifest" == */"$HOST_FAILED_ASSET" ]] && (( HOST_DOWNLOAD_FAILURES > 0 )); then
          echo 'server reported 618' >&2
          return 1
        fi
      elif [[ "$2" == --server-side ]]; then
        [[ "$(cat "$manifest")" == 'kind: CustomResourceDefinition' ]] || return 23
      else
        [[ "$(cat "$manifest")" == 'kind: Deployment' ]] || return 23
      fi
      ;;
  esac
}
curl() { fake_tool curl "$@"; }
kubectl() { fake_tool kubectl "$@"; }
kind() { fake_tool kind "$@"; }
helm() { fake_tool helm "$@"; }
istioctl() { fake_tool istioctl "$@"; }
sleep() { :; }
`);
  const bashPath = (file: string) => file.split(path.sep).join("/");
  const script = bashPath(path.join(repoRoot(), "e2e/k8s/bootstrap-cluster.sh"));
  const child = spawn(bashExecutable(), [
    "-ec", 'source "$1"; script="$2"; shift 2; source "$script" "$@"', "bootstrap-host", bashPath(stubs), script, ...args,
  ], {
    env: {
      ...process.env,
      HOST_BOOTSTRAP_LOG: bashPath(log),
      HOST_FAIL_CNI: failCni ? "1" : "",
      HOST_EXISTING_KIND: existing ? "1" : "",
      HOST_FAILED_ASSET: asset,
      HOST_DOWNLOAD_FAILURES: String(downloadFailures),
      E2E_ZTUNNEL_ORIG_SRC: "false",
    },
    detached: true,
    stdio: ["ignore", "ignore", "pipe"],
    windowsHide: true,
  });
  let stderr = "";
  child.stderr.setEncoding("utf8").on("data", (chunk: string) => { stderr += chunk; });
  const closed = new Promise<number | null>((resolve, reject) => {
    child.once("close", resolve);
    child.once("error", reject);
  });
  running.set(child, closed);
  try {
    const status = await closed;
    const fields = fs.readFileSync(log, "utf8").split("\0");
    const commands: string[][] = [];
    for (let i = 0; i < fields.length - 1;) {
      const count = Number(fields[i++]);
      commands.push(fields.slice(i, i + count));
      i += count;
    }
    return { status, stderr, commands };
  } finally {
    running.delete(child);
  }
}

test.describe("cluster bootstrap host", () => {
  test.afterEach(async () => {
    try {
      for (const [child, closed] of running) {
        if (child.pid !== undefined) await stopGroup(child.pid);
        await closed;
      }
    } finally {
      for (const dir of made.splice(0)) fs.rmSync(dir, { recursive: true, force: true });
    }
  });

  test("an explicit kind cluster leaves Docker Desktop untouched", async () => {
    const result = await bootstrap(["--kind"]);
    expect(result.status, result.stderr).toBe(0);
    expect(result.commands.some((args) => args[0] === "kind" && args[1] === "create")).toBe(true);
    expect(result.commands).toContainEqual(["kubectl", "-n", "istio-system", "set", "env", "daemonset/ztunnel", "ENABLE_ORIG_SRC=false"]);
    const reused = await bootstrap(["--kind"], { existing: true });
    expect(reused.status, reused.stderr).toBe(0);
    expect(reused.commands).toContainEqual(["kubectl", "config", "use-context", "kind-qip"]);
    expect(reused.commands.some((args) => args[0] === "kind" && args[1] === "create")).toBe(false);
  });

  test("a failed CNI rollout stops the cluster bootstrap", async () => {
    const result = await bootstrap([], { failCni: true });
    expect(result.status, result.stderr).toBe(19);
    expect(result.commands.some((args) => args[0] === "helm")).toBe(false);
  });

  for (const { name, repository, asset, apply } of [
    { name: "Gateway API", repository: "gateway-api", asset: "standard-install.yaml", apply: ["--server-side", "--force-conflicts", "-f"] },
    { name: "metrics-server", repository: "metrics-server", asset: "components.yaml", apply: ["-f"] },
  ]) {
    const release = `https://github.com/kubernetes-sigs/${repository}/releases/download/`;
    const downloads = (commands: string[][]) => commands
      .filter(([tool, ...args]) => tool === "curl" && args.at(-1)?.startsWith(release))
      .map((command) => new URL(command.at(-1)!));
    const applications = (commands: string[][]) => commands.filter(([tool, verb, ...args]) =>
      tool === "kubectl" && verb === "apply" && args.slice(0, -1).join(" ") === apply.join(" "));

    test(`a ${name} retry requests a fresh asset URL`, async () => {
      const result = await bootstrap([], { asset, downloadFailures: 1 });
      expect(result.status, result.stderr).toBe(0);
      const urls = downloads(result.commands);
      expect(urls).toHaveLength(2);
      expect(urls[0].pathname.split("/").slice(-2)).toEqual([expect.stringMatching(/^v\d+\.\d+\.\d+$/), asset]);
      expect(urls[1].pathname).toBe(urls[0].pathname);
      expect(urls[0].search).not.toEqual(urls[1].search);
      expect(applications(result.commands)).toHaveLength(1);
    });

    test(`three failed ${name} downloads stop bootstrap`, async () => {
      const result = await bootstrap([], { asset, downloadFailures: 3 });
      expect(result.status, result.stderr).toBe(1);
      expect(downloads(result.commands)).toHaveLength(3);
      expect(applications(result.commands)).toEqual([]);
      expect(result.stderr).toContain("The requested URL returned error: 618");
      expect(result.stderr).toContain(`Failed to download ${release}`);
    });
  }
});
