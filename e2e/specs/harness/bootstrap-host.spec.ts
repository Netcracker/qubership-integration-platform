import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { spawn, type ChildProcess } from "node:child_process";
import { test, expect } from "@playwright/test";
import { bashExecutable, repoRoot } from "../../env/host.js";
import { stopGroup } from "../../support/process-group.js";

const made: string[] = [];
const running = new Map<ChildProcess, Promise<number | null>>();

async function bootstrap(args: string[], { failCni = false, existing = false, gatewayFailures = 0 } = {}) {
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
      if (( HOST_GATEWAY_FAILURES > 0 )); then
        HOST_GATEWAY_FAILURES=$((HOST_GATEWAY_FAILURES - 1))
        echo 'curl: (22) The requested URL returned error: 618' >&2
        return 22
      fi
      echo 'kind: CustomResourceDefinition' > "$2"
      ;;
    "kubectl:apply --server-side --force-conflicts -f "*)
      if [[ "$5" == https://* ]]; then
        if (( HOST_GATEWAY_FAILURES > 0 )); then
          echo 'server reported 618' >&2
          return 1
        fi
      else
        [[ "$(cat "$5")" == 'kind: CustomResourceDefinition' ]] || return 23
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
      HOST_GATEWAY_FAILURES: String(gatewayFailures),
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

  test("a Gateway API retry requests a fresh asset URL", async () => {
    const result = await bootstrap([], { gatewayFailures: 1 });
    expect(result.status, result.stderr).toBe(0);
    const downloadUrls = result.commands.filter(([tool]) => tool === "curl").map((command) => new URL(command.at(-1)!));
    expect(downloadUrls).toHaveLength(2);
    expect(downloadUrls[0].origin + downloadUrls[0].pathname).toMatch(
      /^https:\/\/github\.com\/kubernetes-sigs\/gateway-api\/releases\/download\/v\d+\.\d+\.\d+\/standard-install\.yaml$/,
    );
    expect(downloadUrls[1].origin + downloadUrls[1].pathname).toBe(downloadUrls[0].origin + downloadUrls[0].pathname);
    expect(downloadUrls[0].search).not.toEqual(downloadUrls[1].search);
    expect(result.commands.filter(([tool, action, flag]) =>
      tool === "kubectl" && action === "apply" && flag === "--server-side")).toHaveLength(1);
  });

  test("three failed Gateway API downloads stop bootstrap", async () => {
    const result = await bootstrap([], { gatewayFailures: 3 });
    expect(result.status, result.stderr).toBe(1);
    expect(result.commands.filter(([tool]) => tool === "curl")).toHaveLength(3);
    expect(result.commands.some(([tool, action]) => tool === "kubectl" && action === "apply")).toBe(false);
    expect(result.commands.some(([tool]) => tool === "istioctl")).toBe(false);
  });

});
