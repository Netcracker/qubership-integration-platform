import base64
import unittest
from datetime import date
from io import BytesIO
from pathlib import Path
from unittest.mock import Mock, patch
from zipfile import ZipFile

from weekly_report import (
    WORKFLOWS,
    GitHub,
    check_worker_delivery,
    collect,
    delivery_checks,
    job_seconds,
    previous_metrics,
    previous_week,
    prior_failures,
    recovered_docs,
    render,
)


class DeliveryChecksTest(unittest.TestCase):
    def test_delivery_matches_the_admitted_attempt_after_a_rerun(self):
        api = GitHub("org/repo")
        state = (Path(__file__).parent / "testdata/queued-worker.json").read_bytes()
        comment = {
            "id": 55,
            "user": {"id": 99, "type": "Bot", "login": "github-actions[bot]"},
            "body": "<!-- qip-agent-state:v1 "
            + base64.b64encode(state).decode()
            + " -->",
        }
        run = {
            "id": 500,
            "display_title": "qip-agent-work|1|qip-1/execution/1|1|1",
            "run_attempt": 2,
            "status": "completed",
            "html_url": "worker",
        }
        unrelated = {**run, "id": 501}
        pending = {**run, "status": "in_progress", "run_attempt": 1}
        runs = {workflow: [] for workflow in WORKFLOWS}
        workers = [unrelated, run, pending]
        runs["agent-work.yaml"] = workers
        with patch.object(api, "pages", return_value=[({}, [comment])]):
            check_worker_delivery(api, workers)
        self.assertNotIn("delivery_warning", pending)
        self.assertNotIn("delivery_warning", unrelated)
        checks = delivery_checks(runs, {}, {})
        self.assertEqual(list(checks.values()), [[(1, "worker/attempts/1")]])
        self.assertIn("reconcile-run", next(iter(checks)))

    def test_recovery_uses_the_failed_attempt_time_before_a_rerun(self):
        manual = {
            "id": 20,
            "html_url": "manual",
            "run_attempt": 2,
            "run_number": 10,
            "display_title": "qip-docs|42|run",
            "conclusion": "success",
            "updated_at": "2026-12-22T11:00:00Z",
        }
        publication = {
            "id": 21,
            "conclusion": "success",
            "created_at": "2026-12-22T08:00:00Z",
        }
        jobs = {
            20: [
                {
                    "run_attempt": 1,
                    "conclusion": "failure",
                    "completed_at": "2026-12-22T09:00:00Z",
                }
            ],
            21: [
                {
                    "name": "Process documentation issue #42 / publish",
                    "run_attempt": 1,
                    "conclusion": "success",
                    "completed_at": "2026-12-22T10:00:00Z",
                }
            ],
        }
        receipts = {
            21: [
                {
                    "plan": {"issue_number": 42},
                    "applied": True,
                    "status": "completed",
                    "decision": "no_change",
                }
            ]
        }
        earlier = prior_failures({"agent-docs.yaml": [manual]}, jobs)
        recovered = recovered_docs([manual], [publication], receipts, earlier, jobs)
        self.assertEqual(set(recovered), {42})
        self.assertEqual(recovered[42][0][0]["html_url"], "manual/attempts/1")
        jobs[21][0]["completed_at"] = "2026-12-22T08:30:00Z"
        self.assertFalse(
            recovered_docs([manual], [publication], receipts, earlier, jobs)
        )

    def test_refresh_question_is_visible_after_a_successful_claim(self):
        runs = {workflow: [] for workflow in WORKFLOWS}
        runs["agent-control.yaml"] = [{"id": 50, "html_url": "command"}]
        prefix = "Documentation command / Documentation #1 / Recheck / Process documentation issue #1 / "
        job = {"conclusion": "success", "run_attempt": 1}
        jobs = {
            50: [
                {**job, "name": prefix + "Work on documentation issue #1"},
                {
                    **job,
                    "name": prefix + "record_stop",
                    "steps": [
                        {
                            "name": "Record a stopped documentation refresh",
                            "conclusion": "skipped",
                        },
                        {
                            "name": "Update the documentation claim",
                            "started_at": "2026-12-22T09:00:00Z",
                            "conclusion": "success",
                        },
                    ],
                },
            ]
        }
        self.assertEqual(
            list(delivery_checks(runs, jobs, {}).values()),
            [[(1, "command/attempts/1")]],
        )
        jobs[50][1]["name"] = "Process documentation issue #1 / record_stop"
        self.assertFalse(delivery_checks(runs, jobs, {}))

    def test_receipt_time_comes_from_the_publication_attempt(self):
        runs = {workflow: [] for workflow in WORKFLOWS}
        runs["agent-docs-schedule.yaml"] = [
            {"id": 21, "html_url": "queue", "created_at": "2026-12-22T09:00:00Z"}
        ]
        runs["agent-docs.yaml"] = [
            {"id": 20, "html_url": "manual", "created_at": "2026-12-21T09:00:00Z"}
        ]
        failure = {
            "name": "Documentation #42 / Process documentation issue #42 / publish",
            "conclusion": "failure",
            "completed_at": "2026-12-22T09:15:00Z",
            "run_attempt": 1,
        }
        success = {
            "name": "publish",
            "conclusion": "success",
            "completed_at": "2026-12-22T12:05:00Z",
            "run_attempt": 2,
        }
        jobs = {21: [failure], 20: [success]}
        receipt = {
            "publication_attempt": 2,
            "applied": True,
            "status": "completed",
            "decision": "no_change",
            "plan": {"issue_number": 42},
        }
        self.assertFalse(delivery_checks(runs, jobs, {20: [receipt]}))
        success["completed_at"] = "2026-12-22T08:05:00Z"
        self.assertEqual(
            list(delivery_checks(runs, jobs, {20: [receipt]}).values()),
            [[(42, "queue/attempts/1")]],
        )

    def test_refresh_hold_is_visible_even_when_the_job_succeeds(self):
        runs = {workflow: [] for workflow in WORKFLOWS}
        runs["agent-docs-schedule.yaml"] = [{"id": 21, "html_url": "queue"}]
        step = {
            "name": "Record a stopped documentation refresh",
            "started_at": "2026-12-22T10:00:00Z",
            "conclusion": "success",
        }
        job = {
            "name": "Documentation #42 / Recheck / Process documentation issue #42 / record_stop",
            "conclusion": "success",
            "run_attempt": 2,
            "steps": [step],
        }
        self.assertEqual(
            list(delivery_checks(runs, {21: [job]}, {}).values()),
            [[(42, "queue/attempts/2")]],
        )
        step["conclusion"] = "skipped"
        self.assertFalse(delivery_checks(runs, {21: [job]}, {}))

    def test_report_lists_unconfirmed_results_per_issue_and_links_the_run(self):
        api = GitHub("org/repo")
        runs = {workflow: [] for workflow in WORKFLOWS}

        def run(number, conclusion):
            return {
                "id": number,
                "run_number": number,
                "conclusion": conclusion,
                "run_attempt": 1,
                "html_url": f"{api.url}/actions/runs/{number}",
                "display_title": "QIP documentation queue",
            }

        worker = dict(
            run(10, "success"),
            display_title="qip-agent-work|888|qip-888/execution/1|1|1",
            delivery_warning="Worker finished but the issue still says working.",
        )
        runs["agent-work.yaml"] = [worker]
        failed, recovered = run(20, "failure"), run(21, "success")
        runs["agent-docs-schedule.yaml"] = [failed, recovered]
        jobs = {
            20: [
                {
                    "name": f"Process documentation issue #{issue} / {stage}",
                    "conclusion": "failure",
                    "run_attempt": 1,
                    "steps": [],
                }
                for issue, stage in [
                    (1613, "publish"),
                    (1598, "prepare"),
                    (1412, "publish"),
                ]
            ]
        }
        receipt = {
            "applied": True,
            "status": "completed",
            "decision": "no_change",
            "plan": {"issue_number": 1412},
        }
        data = (runs, [], jobs, {}, [failed, recovered], {20: [], 21: [receipt]})
        md, email = render(api, *previous_week(date(2026, 12, 28)), data)
        for text in (md, email):
            self.assertIn("Delivery checks", text)
            self.assertIn("still says working", text)
            self.assertIn("/issues/1613", text)
            self.assertIn("/issues/1598", text)
            self.assertIn("/actions/runs/20/attempts/1", text)
            self.assertEqual(text.count("Documentation publication failed"), 1)
        warnings = delivery_checks(runs, jobs, data[-1])
        self.assertEqual(
            {issue for group in warnings.values() for issue, _ in group},
            {888, 1598, 1613},
        )

    def test_fresh_publication_replaces_the_refresh_signal(self):
        api = GitHub("org/repo")
        artifacts = {"docs-publish-123-1-42": 7, "docs-publish-123-1-42-refresh": 8}
        with patch.object(api, "artifacts", return_value=artifacts), patch.object(
            api,
            "artifact_json",
            side_effect=[{"status": "refresh"}, {"status": "completed"}],
        ):
            self.assertEqual(
                api.documentation_publications({"id": 123}),
                [{"status": "completed", "publication_attempt": 1}],
            )


class WeeklyReportTest(unittest.TestCase):
    def test_triage_separates_manual_repeats_from_automatic_runs(self):
        runs = {workflow: [] for workflow in WORKFLOWS}
        runs["agent-pre-ready.yaml"] = [
            {"id": 1, "event": "issues", "conclusion": "success"},
            {"id": 2, "event": "workflow_dispatch", "conclusion": "success"},
            {"id": 3, "event": "workflow_dispatch", "conclusion": "success"},
            {
                "id": 4,
                "event": "workflow_dispatch",
                "conclusion": "failure",
                "run_number": 4,
                "html_url": "https://github.com/actions/runs/4",
            },
        ]
        read = {"name": "Read the issue", "conclusion": "success"}
        classify = {"name": "Classify the issue", "conclusion": "success"}
        update = {"name": "Update the issue triage comment", "conclusion": "success"}
        jobs = {
            1: [
                {
                    "name": "Triage issue #58",
                    "steps": [read, dict(classify, conclusion="skipped")],
                }
            ],
            2: [{"name": "Triage issue #29", "steps": [read, classify, update]}],
            3: [{"name": "Triage issue #29", "steps": [read, classify, update]}],
            4: [
                {
                    "name": "Triage issue #30",
                    "steps": [read, dict(classify, conclusion="failure")],
                }
            ],
        }
        api = GitHub("example/repository")
        start, end = previous_week(date(2026, 12, 14))
        report, email = render(api, start, end, (runs, [], jobs, {}, [], {}))
        for row in [
            "| Issue reads | 1 | 3 |",
            "| Classification attempts | 0 | 3 |",
            "| Classified | 0 | 2 |",
            "| Comments updated | 0 | 2 |",
            "| Skipped after reading | 1 | 0 |",
            "| Failed or interrupted | 0 | 1 |",
        ]:
            self.assertIn(row, report)
        self.assertIn("Automatic", email)
        self.assertIn("Manual", email)
        self.assertIn("**Issue reads (manual)**", report)
        self.assertIn("**Classification attempts (manual)**", report)
        self.assertEqual(email.count('/issues/29">1</a> distinct'), 2)
        self.assertIn('/issues/30">1</a>', email)
        self.assertIn('/issues/58">1</a>', email)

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
        # A renamed step still has an attempt-specific metrics receipt.
        jobs[1][0]["steps"][0]["name"] = "Run author and reviewer"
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
            7: [{"plan_id": "abc", "status": "planned", "applied": False}],
            8: [
                {
                    "plan": {"issue_number": 26},
                    "status": "completed",
                    "applied": True,
                    "decision": "no_change",
                },
                {"pr_number": 75, "status": "awaiting-merge", "applied": True},
            ],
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
        self.assertIn('/issues/25">1</a>', email)
        self.assertIn('/issues/26">1</a>', email)
        self.assertIn('/pull/75">1</a>', email)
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

    def test_manual_previews_use_the_run_title_when_publish_log_omits_plan(self):
        runs = {workflow: [] for workflow in WORKFLOWS}
        runs["agent-docs.yaml"] = [
            {"id": n, "display_title": title, "conclusion": "success"}
            for n, title in enumerate(
                ["qip-docs|811|run", "qip-docs|782|run", "qip-docs|1226|run"]
            )
        ]
        preview = {
            "updated_after_publication": False,
            "decision": "no_change",
            "plan_id": "a" * 64,
            "candidate_digest": "b" * 64,
            "status": "planned",
            "issue_comment": "The existing help covers this behavior.",
            "applied": False,
        }
        receipts = {0: [preview], 1: [dict(preview, decision="needed")]}
        report, email = render(
            GitHub("example/repository"),
            date(2026, 12, 7),
            date(2026, 12, 13),
            (runs, [], {}, {}, [], receipts),
        )
        self.assertIn("dry-run publication receipts (2)", report)
        self.assertIn('/issues/782"', email)
        self.assertIn('/issues/811"', email)
        self.assertNotIn("?q=", email)
        self.assertNotIn("1226", email)
        self.assertNotIn("Documentation recoveries", email)

    def test_triage_links_only_include_issues_that_reached_each_step(self):
        api = GitHub("example/repository")
        runs = {workflow: [] for workflow in WORKFLOWS}
        runs["agent-pre-ready.yaml"] = [
            {"id": n, "event": "issues", "conclusion": "success"} for n in (1, 2)
        ]
        read = {"name": "Read the issue", "conclusion": "success"}
        classify = {"name": "Classify the issue", "conclusion": "success"}
        update = {"name": "Update the issue triage comment", "conclusion": "success"}
        jobs = {
            1: [{"name": "Triage issue #13", "steps": [read, classify, update]}],
            2: [
                {
                    "name": "Triage issue #17",
                    "steps": [read, dict(classify, conclusion="skipped")],
                }
            ],
        }
        start, end = previous_week(date(2026, 12, 14))
        data = (runs, [], jobs, {}, [], {})
        report, email = render(api, start, end, data, api.url + "/actions/runs/99")
        self.assertIn('/actions/runs/99">2</a>', email)
        self.assertIn("[#13](https://github.com/example/repository/issues/13)", report)
        self.assertIn("[#17](https://github.com/example/repository/issues/17)", report)
        self.assertIn('/issues/17">1</a>', email)
        self.assertEqual(email.count('/issues/13">1</a>'), 3)
        jobs[2][0]["name"] = "triage"
        _, email = render(api, start, end, data)
        self.assertIn("2 (<a", email)
        self.assertIn(">1</a> linked)", email)

    def test_rerun_retains_failed_attempt_and_links_confirmed_publication(self):
        runs = {w: [] for w in WORKFLOWS}
        url = "https://github.com/org/repo/actions/runs/99"
        runs["agent-docs.yaml"] = [
            dict(
                id=99,
                run_number=12,
                run_attempt=2,
                display_title="qip-docs|592|run",
                conclusion="success",
                html_url=url,
            )
        ]
        jobs = {
            99: [
                dict(run_attempt=1, conclusion="failure"),
                dict(run_attempt=1, conclusion="failure"),
                dict(run_attempt=2, conclusion="success"),
            ]
        }
        receipt = dict(
            applied=True,
            plan={"issue_number": 592},
            status="awaiting-merge",
            pr_number=1497,
        )
        data = (runs, [], jobs, {}, [], {99: [receipt]})
        md, email = render(
            GitHub("org/repo"), date(2026, 12, 14), date(2026, 12, 20), data
        )
        for text in [md, email]:
            self.assertIn(url + "/attempts/1", text)
            self.assertIn(url + "/attempts/2", text)
        self.assertEqual(email.count(url + "/attempts/1"), 1)
        self.assertIn("100.0%", email)
        receipt["applied"] = False
        _, email = render(
            GitHub("org/repo"), date(2026, 12, 14), date(2026, 12, 20), data
        )
        self.assertNotIn("Documentation recoveries", email)
        self.assertIn(url + "/attempts/1", email)

    def test_old_job_uses_runner_environment_and_never_guesses_from_the_title(self):
        api = GitHub("org/repo")
        raw = BytesIO()
        with ZipFile(raw, "w") as archive:
            archive.writestr(
                "0_triage.txt", "2026-12-19T13:22:39Z   ISSUE_NUMBER: 1543\n"
            )
        with patch.object(api, "get", return_value=raw.getvalue()):
            self.assertEqual(api.legacy_issue({"id": 123}), 1543)
        with patch.object(api, "get", return_value=b"unavailable"):
            self.assertIsNone(api.legacy_issue({"id": 123}))

    def test_preview_does_not_make_an_earlier_publication_a_recovery(self):
        api = GitHub("org/repo")
        with patch.object(
            api, "artifacts", return_value={"docs-publish-123-1-42": 7}
        ), patch.object(
            api,
            "artifact_json",
            return_value={
                "applied": True,
                "plan": {"issue_number": 42},
                "status": "completed",
                "decision": "no_change",
            },
        ):
            run = dict(
                id=123,
                display_title="qip-docs|42|run",
                run_attempt=2,
                conclusion="success",
            )
            items = api.documentation_publications(run)
        self.assertFalse(
            recovered_docs([run], [], {123: items}, [dict(run, failed_attempt=1)])
        )

    def test_empty_week_has_no_cost_estimate_and_links_to_summary(self):
        api = GitHub("example/repository")
        runs = {workflow: [] for workflow in WORKFLOWS}
        start, end = previous_week(date(2026, 12, 14))
        url = api.url + "/actions/runs/123"
        _, email = render(api, start, end, (runs, [], {}, {}, [], {}), url)
        self.assertIn("No fixer PRs merged this week.", email)
        self.assertIn(url, email)
        self.assertNotIn("$0.00", email)
        self.assertNotIn("0 of 0", email)

    def test_operations_include_weekly_report_failures_but_skip_previews(self):
        api = GitHub("example/repository")
        failed = {
            "id": 91,
            "run_number": 10,
            "run_attempt": 1,
            "display_title": "QIP agent weekly report",
            "html_url": f"{api.url}/actions/runs/91",
            "conclusion": "failure",
        }
        preview = dict(
            failed,
            id=92,
            display_title="QIP autonomous fixer report preview",
            html_url=f"{api.url}/actions/runs/92",
        )
        job = {
            "name": "weekly-report / report",
            "run_attempt": 1,
            "conclusion": "failure",
            "runner_id": 1,
            "started_at": "2026-12-07T04:23:00Z",
            "completed_at": "2026-12-07T04:24:00Z",
        }

        def pages(endpoint, key, **_):
            if key == "jobs":
                return [({}, [job])]
            items = (
                [failed, preview]
                if endpoint == "actions/workflows/agent-weekly-report.yaml/runs"
                else []
            )
            return [({"total_count": len(items)}, items)]

        start, end = previous_week(date(2026, 12, 14))
        with (
            patch.object(api, "pages", pages),
            patch.object(api, "pull_requests", return_value=[]),
        ):
            report, email = render(api, start, end, collect(api, start, end))
        self.assertIn("agent-weekly-report.yaml) | 1 | 0 | 0 | 1 | 0 | 1.0 |", report)
        for output in (report, email):
            self.assertIn(failed["html_url"], output)
            self.assertNotIn(preview["html_url"], output)

    def test_active_runs_include_manual_docs_and_link_every_failure(self):
        api = Mock(spec=GitHub)
        api.url = "https://github.com/example/repository"
        runs = [
            {
                "id": n,
                "run_number": n + 100,
                "display_title": f"qip-docs|{n}|run",
                "html_url": f"{api.url}/actions/runs/{n}",
                "conclusion": "failure" if n <= 7 else "skipped",
            }
            for n in range(1, 9)
        ]
        api.runs.side_effect = lambda name, *_: (
            runs if name == "agent-docs.yaml" else []
        )
        api.pull_requests.return_value = []
        api.jobs.return_value = [
            {
                "runner_id": 1,
                "started_at": "2026-12-07T08:00:00Z",
                "completed_at": "2026-12-07T08:01:00Z",
            }
        ]
        start, end = previous_week(date(2026, 12, 14))
        report, email = render(api, start, end, collect(api, start, end))
        self.assertEqual(api.jobs.call_count, 7)
        self.assertIn("7.0 runner job minutes", email)
        self.assertIn("7 of 7 failed", email)
        self.assertIn("1 skipped", email)
        for run in runs[:7]:
            self.assertIn(run["html_url"], email)
            self.assertIn(run["html_url"], report)
        self.assertNotIn(runs[-1]["html_url"], email)

    def test_recovery_requires_a_later_applied_decision_for_the_same_issue(self):
        failed = dict(
            id=1,
            display_title="qip-docs|12|run",
            conclusion="failure",
            updated_at="2026-12-09",
        )
        later = dict(id=2, conclusion="success", created_at="2026-12-10")
        receipt = dict(
            plan={"issue_number": 12},
            applied=True,
            status="awaiting-merge",
            pr_number=33,
        )
        for change in [
            {"applied": False},
            {"status": "held"},
            {"plan": {"issue_number": 13}},
            {"pr_number": None},
        ]:
            self.assertFalse(
                recovered_docs([failed], [later], {2: [dict(receipt, **change)]})
            )
        self.assertFalse(
            recovered_docs(
                [failed], [dict(later, created_at="2026-12-08")], {2: [receipt]}
            )
        )
        self.assertEqual(
            recovered_docs([failed], [later], {2: [receipt]}),
            {12: ([failed], later, 33)},
        )
        no_change = dict(receipt, status="completed", decision="no_change")
        self.assertEqual(
            recovered_docs([failed, later], [], {2: [no_change]}),
            {12: ([failed], later, None)},
        )

    def test_comparison_uses_prior_week_without_collecting_job_details(self):
        api = Mock(spec=GitHub)
        api.runs.side_effect = lambda name, *_: (
            [{"conclusion": s} for s in ["skipped", "success", "failure"]]
            if name == "agent-docs.yaml"
            else []
        )
        api.pull_requests.return_value = [
            ("docs", 1, {"merged_at": "2026-12-03"}),
            ("fix", 2, {"merged_at": None}),
        ]
        result = previous_metrics(api, date(2026, 12, 7), date(2026, 12, 13))
        self.assertEqual(result, dict(active=2, passed=1, manual=2, merged=1))
        api.pull_requests.assert_called_once_with(date(2026, 11, 30), date(2026, 12, 6))
        api.jobs.assert_not_called()

    def test_attention_lists_open_fixer_prs_only_and_escapes_titles(self):
        api = GitHub("example/repository")
        pr = dict(
            number=99,
            html_url=api.url + "/pull/99",
            draft=True,
            title="<draft>",
            head={
                "ref": "agent/docs/42/abcdef123456",
                "repo": {"full_name": api.repository},
            },
        )
        foreign = dict(
            pr, head=dict(pr["head"], repo={"full_name": "another/repository"})
        )
        with patch.object(api, "pages", return_value=[({}, [pr, foreign])]):
            pending = list(api.fixer_prs("open"))
        self.assertEqual(len(pending), 1)
        data = ({name: [] for name in WORKFLOWS}, [], {}, {}, [], {})
        _, email = render(
            api,
            date(2026, 12, 7),
            date(2026, 12, 13),
            data,
            previous=dict(merged=0, active=0, passed=0, manual=0),
            pending=pending,
        )
        self.assertIn("DRAFT", email)
        self.assertIn("&lt;draft&gt;", email)
        self.assertNotIn("<draft>", email)
        self.assertIn("— last week", email)

    def test_job_duration_needs_an_assigned_runner_and_timestamps(self):
        job = {
            "runner_id": 9,
            "started_at": "2026-12-07T08:00:00Z",
            "completed_at": "2026-12-07T08:05:00Z",
        }
        self.assertEqual(job_seconds(job), 300)
        self.assertEqual(job_seconds(dict(job, runner_id=None)), 0)
        self.assertEqual(job_seconds(dict(job, completed_at=None)), 0)

    def test_collection_does_not_depend_on_the_author_step_title(self):
        class Runs(GitHub):
            def runs(self, workflow, start, end):
                if workflow == "agent-work.yaml":
                    return [
                        {
                            "id": 13,
                            "conclusion": "success",
                            "display_title": "qip-agent-work|42|qip-42/execution/1|1|1",
                        }
                    ]
                return []

            def jobs(self, run):
                return [{"name": "work", "run_attempt": 1, "steps": []}]

            def engineering_metrics(self, run):
                return {1: {"outcome": "author-reported-fixed"}}

            def pull_requests(self, start, end):
                return []

        start, end = previous_week(date(2026, 12, 14))
        _, _, _, metrics, _, _ = collect(Runs("example/repository"), start, end)
        self.assertEqual(metrics[13][1]["outcome"], "author-reported-fixed")


if __name__ == "__main__":
    unittest.main()
