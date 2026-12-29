import argparse
import json
import os
import signal
import stat
import subprocess
import time
from datetime import datetime, timezone
from pathlib import Path

from hosted_activity import PUBLIC_TOOLS, ActivityLog
from hosted_evidence import DIR_FLAGS, FILE_FLAGS, json_object

PRODUCT_ENVIRONMENT = {
    "CIP_TARGET",
    "E2E_BROKERS",
    "E2E_BUILD",
    "E2E_PROVISION",
    "E2E_WORKERS",
    "JAVA_HOME",
    "KUBECONFIG",
    "MAVEN_ARGS",
    "PLAYWRIGHT_BROWSERS_PATH",
    "npm_config_cache",
}
OPENCODE_VERSION = (
    (
        Path(__file__).resolve().parents[1]
        / "internal/experimentruntime/opencode.version"
    )
    .read_text(encoding="ascii")
    .strip()
)


def profile(settings, review=False):
    prefix = "QIP_AGENT_REVIEW_" if review else "QIP_AGENT_"
    model = settings[prefix + "MODEL"]
    if not model.startswith("openrouter/") or model.count("/") < 2:
        raise ValueError(f"{prefix}MODEL must name an OpenRouter model")
    return {
        "Runtime": "opencode",
        "Model": model,
        "Effort": settings.get(prefix + "EFFORT", ""),
    }


def product_environment(runner, workspace, preview_owner):
    if (
        runner["workspace"] != str(workspace)
        or runner["environment"]["CIP_TARGET"] != "k8s"
    ):
        raise ValueError(
            "The prepared cluster is bound to a different checkout or target"
        )
    return {
        **{key: runner["environment"][key] for key in PRODUCT_ENVIRONMENT},
        "E2E_UI_PREVIEW_OWNER_PID": str(preview_owner),
    }


def assignment_config(
    workspace, assignment, hosted, opencode, issue, runner, environment, settings
):
    return {
        "workflow": "fix-issue",
        "hosted": True,
        "workspace": str(workspace),
        "task_directory": str(assignment),
        "output_directory": str(hosted / "result"),
        "runtime_binary": str(opencode),
        "runtime_version": OPENCODE_VERSION,
        "profile": profile(settings),
        "review_profile": profile(settings, review=True),
        "task_id": issue["task_id"],
        "assignment_kind": issue["assignment_kind"],
        "environment_id": runner["environment_id"],
        "environment": environment,
    }


def progress_message(hosted):
    try:
        root = os.open(hosted / "result", DIR_FLAGS)
        try:
            fd = os.open("runtime-progress.json", FILE_FLAGS, dir_fd=root)
            with os.fdopen(fd, "rb") as stream:
                if not stat.S_ISREG(os.fstat(fd).st_mode):
                    return "Runtime progress unavailable"
                snapshot = json_object(stream.read(1024 * 1024))
        finally:
            os.close(root)
    except OSError:
        return "Runtime progress unavailable"

    stage = snapshot.get("stage")
    if stage not in ("author", "review", "verify", "declaration-correction"):
        return "Runtime progress unavailable"
    timestamp = snapshot.get("last_event_at")
    if not isinstance(timestamp, str):
        return f"{stage} | waiting for the first runtime event"
    try:
        observed = datetime.fromisoformat(timestamp.replace("Z", "+00:00"))
        when = observed.astimezone(timezone.utc).strftime("%H:%M:%S UTC")
    except (ValueError, OverflowError, OSError):
        return "Runtime progress unavailable"
    event = snapshot.get("last_event_type")
    if event == "tool_use":
        tool = snapshot.get("last_tool")
        event = tool if tool in PUBLIC_TOOLS else "tool use"
    elif event not in (
        "step_start",
        "step_finish",
        "reasoning",
        "text",
        "background_wait",
        "retry",
        "error",
    ):
        event = "runtime event"
    active = snapshot.get("active_commands")
    shell = (
        " | shell command in progress" if isinstance(active, list) and active else ""
    )
    return f"{stage} | last event: {event} at {when}{shell}"


def wait_with_progress(child, hosted, interval=60, activity=None):
    heartbeat = time.monotonic() + interval
    while True:
        finished = child.poll() is not None
        if activity:
            for line in activity.lines():
                print(line, flush=True)
        if finished:
            break
        try:
            child.wait(timeout=min(3, interval) if activity else interval)
        except subprocess.TimeoutExpired:
            if not activity or time.monotonic() >= heartbeat:
                print(progress_message(hosted), flush=True)
                heartbeat = time.monotonic() + interval
    print(progress_message(hosted), flush=True)
    return child.returncode


def launch(workspace, assignment, hosted, work, opencode, settings):
    issue = json.loads((assignment / "issue.json").read_text(encoding="utf-8"))
    runner = json.loads((hosted / "runner.json").read_text(encoding="utf-8"))
    environment = product_environment(runner, workspace, os.getpid())
    config = assignment_config(
        workspace, assignment, hosted, opencode, issue, runner, environment, settings
    )
    provider_key = settings["OPENROUTER_API_KEY"]
    if not provider_key:
        raise ValueError("OPENROUTER_API_KEY is required")

    private_home = hosted / "launcher-home"
    private_home.mkdir(mode=0o700)
    shell_env = {
        "HOME": str(private_home),
        "PATH": runner["path"],
        "LANG": "C.UTF-8",
        **environment,
    }
    head = subprocess.check_output(
        ["git", "rev-parse", "HEAD"], cwd=workspace, env=shell_env, text=True
    ).strip()
    status = subprocess.check_output(
        ["git", "status", "--porcelain"], cwd=workspace, env=shell_env
    )
    if head != issue["base_sha"] or status:
        raise ValueError(
            "The prepared checkout no longer matches the admitted base commit"
        )
    version = subprocess.check_output(
        [opencode, "--version"], cwd=workspace, env=shell_env, text=True
    ).strip()
    if version != OPENCODE_VERSION:
        raise ValueError(
            f"Install {OPENCODE_VERSION} before launching the hosted worker"
        )

    config_path = private_home / "config.json"
    with config_path.open("x", encoding="utf-8") as config_file:
        json.dump(config, config_file, indent=2)
        config_file.write("\n")

    activity = ActivityLog.from_checkout(hosted, workspace, head, shell_env)
    provisioner = Path(__file__).with_name("hosted_provision.mjs").resolve()
    preview_command = ["node", "--experimental-transform-types", str(provisioner)]
    stop_signal = None
    child = None

    def forward(signum, _frame):
        nonlocal stop_signal
        stop_signal = signum
        if child is not None and child.poll() is None:
            child.send_signal(signum)

    signal.signal(signal.SIGINT, forward)
    signal.signal(signal.SIGTERM, forward)
    preview_started = False
    try:
        subprocess.run(
            [*preview_command, "preview", workspace],
            cwd=workspace,
            env=shell_env,
            check=True,
        )
        preview_started = True
        if stop_signal is not None:
            return 128 + stop_signal
        with (hosted / "preparation" / "controller.log").open(
            "x", encoding="utf-8"
        ) as output:
            child = subprocess.Popen(
                [work, config_path],
                cwd=workspace,
                env={**shell_env, "OPENROUTER_API_KEY": provider_key},
                stdout=output,
                stderr=subprocess.STDOUT,
            )
            status = wait_with_progress(child, hosted, activity=activity)
        if status:
            print(
                "Hosted work ended before reporting a fix. See the run report and controller log.",
                flush=True,
            )
        return status if status >= 0 else 128 - status
    finally:
        if preview_started:
            subprocess.run(
                [*preview_command, "release", workspace],
                cwd=workspace,
                env=shell_env,
                check=True,
            )


def main():
    parser = argparse.ArgumentParser(
        description="Run the hosted OpenCode issue assignment against the prepared stack"
    )
    for field in ("workspace", "assignment", "hosted", "work", "opencode"):
        parser.add_argument(field, type=Path)
    args = parser.parse_args()
    try:
        paths = [path.resolve(strict=True) for path in vars(args).values()]
        raise SystemExit(launch(*paths, os.environ))
    except (KeyError, OSError, ValueError, subprocess.CalledProcessError) as error:
        parser.exit(1, f"{error}\n")


if __name__ == "__main__":
    main()
