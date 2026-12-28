import json
import os
import subprocess
import tempfile
import unittest
from pathlib import Path
from textwrap import dedent

WORKFLOWS = Path(__file__).resolve().parents[3] / ".github/workflows"


class DocumentationWorkflowTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        self.output = self.root / "output"
        self.plan = self.root / "prepared/plan.json"
        self.plan.parent.mkdir()
        agent = self.root / "docs-agent"
        agent.write_text(
            "#!/bin/bash\n"
            "case $1 in\n"
            "prepare) echo '{\"publication_checks\":[]}' ;;\n"
            "record-stop) printf '%s\\n' \"$@\" > args; echo '{\"updated\":true}' ;;\n"
            "*) exit 1 ;;\nesac\n"
        )
        agent.chmod(0o700)

    def step(self, name, *, expected=0, **values):
        source = (WORKFLOWS / "agent-docs.yaml").read_text()
        step = source.split(f"      - name: {name}\n", 1)[1].partition("\n      - ")[0]
        header, script = step.split("        run: |\n", 1)
        if name == "Update the documentation claim":
            self.assertNotIn("\n        if:", "\n" + header)
        script = dedent(script.partition("\n\n  ")[0])
        self.output.write_text("")
        result = subprocess.run(
            ["bash", "-eo", "pipefail", "-c", script],
            cwd=self.root,
            env={
                "PATH": os.environ["PATH"],
                "RUNNER_TEMP": str(self.root),
                "GITHUB_OUTPUT": str(self.output),
                "GITHUB_STEP_SUMMARY": str(self.root / "summary"),
                "GITHUB_TOKEN": "fixture",
                "ISSUE": "1",
                "PROJECT_NUMBER": "12",
                "CLAIM_ATTEMPT": "1",
                **values,
            },
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertEqual(result.returncode, expected, (name, result.stderr))
        return dict(line.split("=", 1) for line in self.output.read_text().splitlines())

    def prepare(self, state, previous=""):
        self.plan.write_text(json.dumps({"issue_state": state, "base_sha": "a" * 40}))
        return self.step("Prepare trusted input", REFRESH_FROM_STATE=previous)

    def test_checkout_requests_only_one_refresh(self):
        source = self.root / "source"
        subprocess.run(["git", "init", "-q", str(source)], check=True)
        ref = source / ".git/refs/remotes/origin/main"
        ref.parent.mkdir(parents=True)
        ref.write_text("b" * 40 + "\n")
        step = "Check the queued documentation revision"
        stale = self.step(step, BASE="a" * 40, ALLOW_REFRESH="true")
        self.assertEqual(stale, {"refresh": "true"})
        self.assertEqual(self.step(step, BASE="b" * 40, ALLOW_REFRESH="false"), {})
        self.assertEqual(
            self.step(step, BASE="a" * 40, ALLOW_REFRESH="false", expected=1), {}
        )

    def test_reopened_issue_stops_before_a_second_claim(self):
        original = self.prepare("closed")
        self.assertEqual(original["base_sha"], "a" * 40)
        refreshed = self.prepare("open", original["issue_state"])
        self.assertNotIn("base_sha", refreshed)
        self.assertEqual(refreshed["skip_reason"], "issue-reopened")
        stop = self.step(
            "Record a stopped documentation refresh", REASON=refreshed["skip_reason"]
        )
        result = self.step(
            "Update the documentation claim", REFRESH_STOP=stop["reason"]
        )
        self.assertEqual(result["updated"], "true")
        args = (self.root / "args").read_text().splitlines()
        self.assertEqual(args[args.index("--reason") + 1], "refresh-issue-reopened")

    def test_open_issue_remains_eligible_on_refresh(self):
        original = self.prepare("open")
        self.assertEqual(original["issue_state"], "open")
        self.assertEqual(
            self.prepare("open", original["issue_state"])["base_sha"], "a" * 40
        )
