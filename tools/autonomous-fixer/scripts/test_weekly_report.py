import unittest
from datetime import date

from weekly_report import WORKFLOWS, GitHub, job_seconds, previous_week, render


class WeeklyReportTest(unittest.TestCase):
    def test_previous_week_uses_complete_monday_to_sunday_interval(self):
        expected = (date(2026, 12, 28), date(2027, 1, 3))
        self.assertEqual(previous_week(date(2027, 1, 4)), expected)
        self.assertEqual(previous_week(date(2027, 1, 10)), expected)

    def test_run_attempts_are_grouped_by_issue_and_requirement_version(self):
        def run(number, title):
            return {
                "id": number,
                "display_title": title,
                "html_url": f"https://github.com/actions/runs/{number}",
                "conclusion": "success",
            }

        def work(attempt):
            return {
                "run_attempt": attempt,
                "steps": [
                    {
                        "name": "Run the author and reviewer",
                        "started_at": "2026-12-07T08:03:00Z",
                        "conclusion": "success",
                    }
                ],
            }

        runs = {workflow: [] for workflow in WORKFLOWS}
        runs["agent-work.yaml"] = [
            run(1, "qip-agent-work|42|qip-42/execution/1|1|1"),
            run(2, "qip-agent-work|42|qip-42/execution/2|2|2"),
            run(3, "qip-agent-auto-revise|75|100"),
            run(4, "qip-agent-work|43|qip-43/execution/1|1|1"),
        ]
        runs["agent-control.yaml"] = [run(5, "qip-agent-revise|75|101")]
        runs["agent-docs.yaml"] = [
            run(6, "qip-docs|25|prepare"),
            run(7, "qip-docs|25|run"),
            run(8, "qip-docs|26|run"),
        ]
        jobs = {1: [work(1), work(2)], 2: [work(1)], 3: [work(1)], 5: [work(1)]}
        metrics = {
            1: {
                1: {
                    "outcome": "blocked",
                    "openrouter": {
                        "attempts": 3,
                        "known_cost_usd": 1.25,
                        "unknown_costs": 1,
                    },
                }
            }
        }
        receipts = {
            7: [{"status": "planned", "applied": False}],
            8: [{"status": "completed", "applied": True, "decision": "no_change"}],
        }
        api = GitHub("example/repository")
        start, end = previous_week(date(2026, 12, 14))
        prs = [
            (
                "fix",
                42,
                {
                    "title": "A < B & C",
                    "number": 123,
                    "html_url": api.url + "/pull/123",
                    "merged_at": "2026-12-10",
                    "created_at": "2026-12-09",
                },
            )
        ]
        report, email = render(
            api, start, end, (runs, prs, jobs, metrics, [], receipts)
        )
        self.assertIn("A &lt; B &amp; C", email)
        self.assertIn("$1.25", email)
        self.assertIn("https://github.com/actions/runs/2/attempts/1", email)
        self.assertNotIn("A < B", email)
        self.assertIn("| 1 | 2 | 3 | 1 |", report)
        self.assertIn("v1, run 1 attempt 2", report)
        self.assertIn("Automatic revision attempts (1)", report)
        self.assertIn("Manual revision attempts (1)", report)
        self.assertIn(
            "Usage records cover 1 of 5 hosted work and revision attempts", report
        )
        self.assertIn("No-change decisions completed (1)", report)
        self.assertIn("dry-run publication receipts (1)", report)
        self.assertNotIn("Issue #43", report)

    def test_empty_week_has_no_cost_estimate_and_links_to_summary(self):
        api = GitHub("example/repository")
        runs = {workflow: [] for workflow in WORKFLOWS}
        start, end = previous_week(date(2026, 12, 14))
        url = api.url + "/actions/runs/123"
        _, email = render(api, start, end, (runs, [], {}, {}, [], {}), url)
        self.assertIn("No fixer PRs merged this week.", email)
        self.assertIn(url, email)
        self.assertNotIn("$0.00", email)

    def test_job_duration_needs_an_assigned_runner_and_timestamps(self):
        job = {
            "runner_id": 9,
            "started_at": "2026-12-07T08:00:00Z",
            "completed_at": "2026-12-07T08:05:00Z",
        }
        self.assertEqual(job_seconds(job), 300)
        self.assertEqual(job_seconds(dict(job, runner_id=None)), 0)
        self.assertEqual(job_seconds(dict(job, completed_at=None)), 0)


if __name__ == "__main__":
    unittest.main()
