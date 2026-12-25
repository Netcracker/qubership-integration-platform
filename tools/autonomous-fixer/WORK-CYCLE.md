# Local engineering workflow

The default local workflow, `fix-issue`, reads `.agents/skills/fix-issue/engineering.md` directly. The interactive `$fix-issue` command uses the same guide and accepts issues without a `ready-for-agent` label. One author runs the tests and delegates native reviews. The assignment includes the configured criteria, consumers, scenarios, and check commands alongside the task file. Jev runs separately during pre-ready triage and documentation review.

Local work uses Codex. For engineering runs on GitHub Actions, set `AGENT_MODE=hosted` to run OpenCode through OpenRouter and publish the PR from a separate job. See [Engineering on GitHub Actions](GITHUB-ACTIONS.md).

Set `task_kind` to `documentation` for the [documentation cycle](DOCUMENTATION-CYCLE.md).

## Run configuration

Use a clean, dedicated worktree, a task directory containing `task.md`, and a new output directory outside both. Set absolute paths for `workspace`, `task_directory`, `output_directory`, and `runtime_binary`. Use a native Codex executable and set `runtime_version` to its version. Provide the author profile, subscription login, and product environment. The following fragment explicitly sets the reviewer profile to the default used in the `fix-issue` workflow.

```json
{
  "workflow": "fix-issue",
  "profile": {"Runtime": "codex", "Model": "gpt-6-luna", "Effort": "high"},
  "review_profile": {"Runtime": "codex", "Model": "gpt-6-luna", "Effort": "xhigh"}
}
```

Launch a prepared job with:

```bash
go -C tools/autonomous-fixer run ./cmd/work /absolute/path/to/config.json
```

The author saves its outcome and evidence locally. `author-reported-fixed` records the author's assessment.

## Archived runs

Engineering runs accept `fix-issue` or an omitted `workflow`. To replay an older `agent` or `staged` run, check out the source revision recorded with that run and use its instructions and runtime. To start a new task, use the configuration above. Changing the workflow does not resume a saved session.

The current worker delegates reviews to the native agent. It ignores archived engineering triage and helper settings. You can still read saved results with `work-metrics`. Local documentation runs keep their [verification and assessment options](DOCUMENTATION-CYCLE.md).

## Keep the UI preview across stages

An operator can opt into `E2E_UI_PREVIEW_OWNER_PID` when several serial stages use the same checkout. The owner must be a separate process that stays alive until the controller exits. A short setup command's PID does not provide that lifetime.

The suite adopts only a recorded preview whose owner matches that live PID and whose process group still runs the preview command. Its teardown leaves the preview running. A stale bundle is rebuilt and the preview restarted under the same owner. A dead or mismatched owner, an unrelated process, or an unrecorded listener fails setup instead of silently changing ownership. Without this variable, setup and teardown keep their existing behavior.

Put the PID in `cfg.environment` as well as the operator's environment. The native adapter does not inherit arbitrary `E2E_*` variables from its parent. This executable Node 22 operator pattern keeps the owner alive through the Go controller and releases its preview in `finally`. Save it as `preview-owner.mjs` and run it only when a new model run is explicitly authorized:

```bash
node --experimental-transform-types preview-owner.mjs /path/to/config.json /path/to/work
```

```js
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { spawn } from "node:child_process";
import { registerHooks } from "node:module";
import { pathToFileURL } from "node:url";

registerHooks({ resolve(specifier, context, next) {
  try { return next(specifier, context); }
  catch (error) {
    if (specifier.endsWith(".js")) return next(specifier.slice(0, -3) + ".ts", context);
    throw error;
  }
} });
const [configPath, controller] = process.argv.slice(2);
if (!configPath || !controller) throw new Error("Expected config and controller paths");
const cfg = JSON.parse(fs.readFileSync(configPath, "utf8"));
const owner = process.pid;
cfg.environment = { ...cfg.environment, E2E_UI_PREVIEW_OWNER_PID: String(owner) };
Object.assign(process.env, cfg.environment, { CIP_REPO_ROOT: cfg.workspace });
const { ensureUiServer, releaseUiServer } = await import(
  pathToFileURL(path.join(cfg.workspace, "e2e/support/ui-server.ts")).href
);
const temporary = fs.mkdtempSync(path.join(os.tmpdir(), "qip-preview-owner-"));
const effectiveConfig = path.join(temporary, "config.json");
fs.writeFileSync(effectiveConfig, JSON.stringify(cfg), { mode: 0o600 });
let child;
let canceled = false;
let acquired = false;
const cancel = () => { canceled = true; child?.kill("SIGTERM"); };
process.on("SIGINT", cancel);
process.on("SIGTERM", cancel);
try {
  await ensureUiServer();
  acquired = true;
  if (canceled) process.exitCode = 130;
  else {
    child = spawn(controller, [effectiveConfig], { stdio: "inherit", env: process.env });
    process.exitCode = await new Promise((resolve, reject) => {
      child.once("error", reject);
      child.once("close", code => resolve(code ?? 1));
    });
  }
} finally {
  try { if (acquired) await releaseUiServer(owner); }
  finally { fs.rmSync(temporary, { recursive: true, force: true }); }
}
```

The original config stays unchanged. A controller failure or signal still reaches final cleanup after the child exits. Do not call the release function from a suite teardown, and do not run two suites concurrently under one owner.
