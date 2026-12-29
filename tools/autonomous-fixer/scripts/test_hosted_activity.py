import json
import tempfile
import unittest
from pathlib import Path

from hosted_activity import ActivityLog


class ActivityLogTest(unittest.TestCase):
    def test_reads_split_records_in_order_and_prints_only_public_fields(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            stage = root / "result/step-0001-author"
            stage.mkdir(parents=True)
            stream = stage / "stdout.jsonl"
            log = ActivityLog(root, root, {"ui/chip.css"})
            events = []
            for tool, args in (
                ("read", {"filePath": str(root / "ui/chip.css")}),
                ("write", {"filePath": "private", "content": "secret"}),
                ("bash", {"command": "npm test -- secret"}),
                ("task", {"prompt": "secret"}),
                ("shell", {"command": "go test ./... -- secret"}),
                ("read", {"path": "ui/chip.css"}),
                ("read", {"path": "/private/secret"}),
                ("patch", {"patch": "secret"}),
                ("subagent", {"prompt": "secret"}),
            ):
                part = {"tool": tool, "state": {"status": "completed", "input": args}}
                events.append(json.dumps({"type": "tool_use", "part": part}).encode())
            stream.write_bytes(events[0][:20])
            self.assertEqual(list(log.lines()), [])
            with stream.open("ab") as out:
                out.write(b"\n".join(events)[20:] + b"\n")
            self.assertEqual(
                list(log.lines()),
                [
                    "author | read ui/chip.css | completed",
                    "author | write | completed",
                    "author | bash npm test | completed",
                    "author | task | completed",
                    "author | shell go test | completed",
                    "author | read ui/chip.css | completed",
                    "author | read | completed",
                    "author | patch | completed",
                    "author | subagent | completed",
                ],
            )
            self.assertEqual(list(log.lines()), [])
            (root / "result/step-0002-author").symlink_to(stage)
            self.assertEqual(list(log.lines()), [])

    def test_background_shell_launch_does_not_report_completion(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            stage = root / "result/step-0001-author"
            stage.mkdir(parents=True)
            state = {
                "status": "completed",
                "input": {"command": "npm test -- secret"},
                "metadata": {"metadata": {"status": "running", "shellID": "sh_2"}},
            }
            event = {"type": "tool_use", "part": {"tool": "shell", "state": state}}
            (stage / "stdout.jsonl").write_text(json.dumps(event) + "\n")
            self.assertEqual(
                list(ActivityLog(root, root, set()).lines()),
                ["author | shell npm test | running"],
            )
