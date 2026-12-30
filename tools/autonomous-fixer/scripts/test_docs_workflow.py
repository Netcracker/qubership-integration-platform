import json
import os
import subprocess
import tempfile
import unittest
from pathlib import Path
from textwrap import dedent

from weekly_report import WORKFLOWS as REPORT_WORKFLOWS
from weekly_report import delivery_checks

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
            'prepare) echo "$PREPARE_OUTPUT" ;;\n'
            """work) echo work >> calls; echo '{"publishable":true}' ;;\n"""
            'publish) echo "$PUBLISH_OUTPUT" ;;\n'
            "record-stop) printf '%s\\n' \"$@\" > args; echo '{\"updated\":true}' ;;\n"
            "*) exit 1 ;;\nesac\n"
        )
        agent.chmod(0o700)
        (self.plan.parent / "opencode.version").write_text("fixture")
        gh = self.root / "gh"
        gh.write_text(
            "#!/bin/bash\n"
            '[[ "$1 $2" == "api repos/org/repo/git/ref/heads/main" ]] || exit 2\n'
            'echo "$REMOTE_HEAD"\n'
        )
        gh.chmod(0o700)

    def step(self, name, *, expected=0, **values):
        source = (WORKFLOWS / "agent-docs-assess.yaml").read_text()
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
                "PATH": str(self.root) + os.pathsep + os.environ["PATH"],
                "GITHUB_REPOSITORY": "org/repo",
                "GITHUB_RUN_ATTEMPT": "1",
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
        self.assertEqual(
            result.returncode, expected, (name, result.stdout, result.stderr)
        )
        return dict(line.split("=", 1) for line in self.output.read_text().splitlines())

    def test_help_tools_use_locked_dependencies(self):
        lock = Path(__file__).resolve().parents[3] / "package-lock.json"
        (self.root / lock.name).write_bytes(lock.read_bytes())
        npm = self.root / "npm"
        npm.write_text(
            "#!/bin/bash\n"
            'mkdir -p "$RUNNER_TEMP/docs-lint/node_modules/.bin"\n'
            'ln -sf /bin/true "$RUNNER_TEMP/docs-lint/node_modules/.bin/markdownlint"\n'
        )
        npm.chmod(0o700)
        self.step("Prepare the help index and Markdown linter")
        original = json.loads(lock.read_text())["packages"]
        packages = json.loads((self.root / "docs-index" / lock.name).read_text())[
            "packages"
        ]
        for name in ("marked", "@ant-design/icons-svg"):
            with self.subTest(name=name):
                key = "node_modules/" + name
                self.assertEqual(packages[key], original[key])
                self.assertEqual(
                    packages[""]["dependencies"][name], original[key]["version"]
                )

    def prepare(self, state, basis, previous=None, **options):
        self.plan.write_text(json.dumps({"issue_state": state, "base_sha": "a" * 40}))
        return self.step(
            "Prepare trusted input",
            PREPARE_OUTPUT=json.dumps({"publication_checks": [], "basis": basis}),
            REFRESH_FROM_STATE=(previous or {}).get("issue_state", ""),
            REFRESH_BASIS=(previous or {}).get("basis", ""),
            **options,
        )

    def test_change_during_setup_skips_paid_work_and_refreshes_once(self):
        source = self.root / "source"
        subprocess.run(["git", "init", "-q", str(source)], check=True)
        ref = source / ".git/refs/remotes/origin/main"
        ref.parent.mkdir(parents=True)
        ref.write_text("a" * 40 + "\n")
        step = "Check the documentation revision"
        initial = self.prepare("closed", "b" * 64)
        stale = self.step(
            step, BASE=initial["base_sha"], REMOTE_HEAD="d" * 40, ALLOW_REFRESH="true"
        )
        self.assertEqual(stale, {"refresh": "true"})
        self.assertEqual(
            self.step(step, BASE="d" * 40, REMOTE_HEAD="d" * 40, ALLOW_REFRESH="false"),
            {},
        )
        self.assertEqual(
            self.step(
                step,
                BASE="d" * 40,
                REMOTE_HEAD="e" * 40,
                ALLOW_REFRESH="false",
                expected=1,
            ),
            {},
        )

    def test_missing_remote_revision_does_not_authorize_model_work(self):
        result = self.step(
            "Check the documentation revision",
            BASE="a" * 40,
            REMOTE_HEAD="",
            ALLOW_REFRESH="true",
            expected=1,
        )
        self.assertEqual(result, {})

    def test_manual_refresh_stops_on_a_changed_or_missing_basis(self):
        for old, new in (("c" * 64, "b" * 64), ("", "b" * 64)):
            with self.subTest(original=old, current=new):
                result = self.prepare(
                    "closed", new, {"basis": old, "issue_state": "closed"}, expected=1
                )
                self.assertNotIn("base_sha", result)
                self.assertEqual(result["skip_reason"], "basis-changed")

    def test_review_hold_fails_only_the_manual_reassessment(self):
        for state, queue, expected in (
            ("", "", 0),
            ("closed", "queued", 0),
            ("closed", "", 1),
        ):
            with self.subTest(previous=state, queue=queue):
                result = self.step(
                    "Prepare trusted input",
                    PREPARE_OUTPUT=json.dumps(
                        {"skip_reason": "outside-doc-review", "message": "Moved."}
                    ),
                    REFRESH_FROM_STATE=state,
                    BASIS=queue,
                    expected=expected,
                )
                self.assertEqual(result["skip_reason"], "outside-doc-review")
                self.assertNotIn("base_sha", result)

    def test_manual_refresh_reports_a_reopened_issue_after_stale_publication(self):
        initial = self.prepare("closed", "b" * 64)
        work = self.step("Run documentation work")
        self.assertEqual(work, {"publishable": "true"})
        publish = self.step(
            "Publish the documentation result",
            APPLY="true",
            PUBLISH_OUTPUT='{"status":"refresh"}',
        )
        self.assertEqual(publish["refresh"], "true")
        stopped = self.prepare("open", "b" * 64, initial, expected=1)
        self.assertEqual(stopped["skip_reason"], "issue-reopened")
        self.assertNotIn("base_sha", stopped)
        self.assertEqual((self.root / "calls").read_text().splitlines(), ["work"])
        runs = {workflow: [] for workflow in REPORT_WORKFLOWS}
        runs["agent-docs.yaml"] = [{"id": 9, "html_url": "manual"}]
        job = {
            "name": "Recheck / Process documentation issue #1 / prepare",
            "conclusion": "failure",
            "run_attempt": 1,
        }
        warnings = delivery_checks(runs, {9: [job]}, {})
        self.assertEqual(list(warnings.values()), [[(1, "manual/attempts/1")]])

    def test_reopened_issue_stops_before_a_second_claim(self):
        original = self.prepare("closed", "b" * 64)
        refreshed = self.prepare("open", "b" * 64, original, BASIS="queued")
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
        original = self.prepare("open", "b" * 64)
        self.assertEqual(original["issue_state"], "open")
        self.assertEqual(self.prepare("open", "b" * 64, original)["base_sha"], "a" * 40)
