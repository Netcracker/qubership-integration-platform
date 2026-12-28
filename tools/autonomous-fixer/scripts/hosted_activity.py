"""Render OpenCode tool events for the public Actions log."""

import os
import re
import stat
import subprocess
from pathlib import Path

from hosted_evidence import DIR_FLAGS, FILE_FLAGS, directory, json_object

PUBLIC_TOOLS = (
    "bash",
    "read",
    "edit",
    "write",
    "apply_patch",
    "grep",
    "glob",
    "task",
    "shell",
    "patch",
    "subagent",
)
CHECKS = ("npm test", "go test", "go vet", "go build", "mvn", "./mvnw", "kubectl")
MAX_RECORD = 1024 * 1024


class ActivityLog:
    def __init__(self, hosted, workspace, tracked):
        self.result = hosted / "result"
        self.workspace = workspace
        self.tracked = tracked
        self.offsets = {}
        self.skipping = set()

    @classmethod
    def from_checkout(cls, hosted, workspace, head, env):
        paths = subprocess.check_output(
            ["git", "ls-tree", "-rz", "--name-only", head], cwd=workspace, env=env
        )
        return cls(hosted, workspace, set(os.fsdecode(paths).split("\0")))

    def _format(self, stage, event):
        part = event.get("part")
        if event.get("type") != "tool_use" or not isinstance(part, dict):
            return None
        tool = part.get("tool")
        state = part.get("state")
        if tool not in PUBLIC_TOOLS or not isinstance(state, dict):
            return None
        status = state.get("status")
        if status not in ("pending", "running", "completed", "error", "failed"):
            return None
        if tool == "shell" and status == "completed":
            metadata = state.get("metadata")
            job = metadata.get("metadata") if isinstance(metadata, dict) else None
            if isinstance(job, dict) and job.get("status") == "running":
                status = "running"
        args = state.get("input")
        args = args if isinstance(args, dict) else {}
        detail = ""
        if tool in ("read", "edit", "write"):
            name = args.get("path") or args.get("filePath")
            if isinstance(name, str) and re.fullmatch(r"[a-zA-Z0-9_./@+ -]+", name):
                path = Path(name)
                if path.is_absolute():
                    path = (
                        path.relative_to(self.workspace)
                        if path.is_relative_to(self.workspace)
                        else None
                    )
                if path and str(path) in self.tracked:
                    detail = " " + str(path)
        elif tool in ("bash", "shell"):
            command = args.get("command")
            if isinstance(command, str):
                for check in CHECKS:
                    if command == check or command.startswith(check + " "):
                        detail = " " + check
                        break
        return f"{stage} | {tool}{detail} | {status}"

    def _read(self, stream, name, stage):
        stream.seek(self.offsets.get(name, 0))
        while chunk := stream.readline(MAX_RECORD):
            if not chunk.endswith(b"\n"):
                if len(chunk) == MAX_RECORD:
                    self.skipping.add(name)
                    self.offsets[name] = stream.tell()
                    continue
                break
            self.offsets[name] = stream.tell()
            if name in self.skipping:
                self.skipping.remove(name)
                continue
            if line := self._format(stage, json_object(chunk)):
                yield line

    def lines(self):
        try:
            root = os.open(self.result, DIR_FLAGS)
        except OSError:
            return
        try:
            for name in sorted(os.listdir(root)):
                match = re.fullmatch(r"step-[0-9]{4}-(author|review|verify)", name)
                if not match:
                    continue
                try:
                    with directory(root, (name,)) as step:
                        fd = os.open("stdout.jsonl", FILE_FLAGS, dir_fd=step)
                        with os.fdopen(fd, "rb") as stream:
                            if stat.S_ISREG(os.fstat(fd).st_mode):
                                yield from self._read(stream, name, match[1])
                except OSError:
                    continue
        finally:
            os.close(root)
