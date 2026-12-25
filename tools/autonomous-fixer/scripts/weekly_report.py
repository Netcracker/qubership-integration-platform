import argparse
import json
import re
import subprocess
from collections import Counter, defaultdict
from concurrent.futures import ThreadPoolExecutor
from datetime import UTC, date, datetime, timedelta
from io import BytesIO
from pathlib import Path
from urllib.parse import urlencode
from zipfile import BadZipFile, ZipFile

from weekly_email import (
    Documentation,
    Engineering,
    Operations,
    ReportLinks,
    Workflow,
    render_email,
)

WORKFLOWS = {
    "agent-work.yaml": "Engineering work",
    "agent-control.yaml": "Controller",
    "agent-publish.yaml": "Engineering publication",
    "agent-ci.yaml": "CI observation",
    "agent-review-submitted.yaml": "Review events",
    "agent-docs-schedule.yaml": "Documentation queue",
    "agent-docs.yaml": "Manual documentation",
    "agent-pre-ready.yaml": "Issue triage",
}
WORK_TITLE = re.compile(r"qip-agent-work\|([1-9]\d*)\|[^|]+\|[1-9]\d*\|([1-9]\d*)")
PR_BRANCH = re.compile(
    r"agent/(?:fix/[1-9]\d*/[1-9]\d*-[1-9]\d*|docs/[1-9]\d*/[0-9a-f]{12})"
)
RUN_FAILURES = {
    "failure",
    "cancelled",
    "timed_out",
    "action_required",
    "startup_failure",
    "stale",
}
PREVIEW_TITLE = "QIP autonomous fixer report preview"


def previous_week(reference):
    end = reference - timedelta(days=reference.weekday())
    return end - timedelta(days=7), end - timedelta(days=1)


def utc_date(value):
    return date.fromisoformat(value[:10])


def in_week(value, start, end):
    return bool(value) and start <= utc_date(value) <= end


def attempt_url(run, attempt=None):
    return f"{run['html_url']}/attempts/{attempt}" if attempt else run["html_url"]


def did_run(step):
    return bool(step.get("started_at")) and step.get("conclusion") != "skipped"


def named_step(job, name):
    return next((step for step in job.get("steps", []) if step["name"] == name), {})


def hosted_attempts(jobs, metrics):
    attempts = set(metrics)
    attempts.update(
        job["run_attempt"]
        for job in jobs
        if did_run(named_step(job, "Run the author and reviewer"))
    )
    return sorted(attempts)


class GitHub:
    def __init__(self, repository):
        self.repository = repository
        self.url = f"https://github.com/{repository}"

    def get(self, endpoint, **query):
        suffix = f"?{urlencode(query)}" if query else ""
        return subprocess.check_output(
            [
                "gh",
                "api",
                "--method",
                "GET",
                f"repos/{self.repository}/{endpoint}{suffix}",
            ],
            timeout=30,
        )

    def pages(self, endpoint, key, **query):
        page = 1
        while True:
            data = json.loads(self.get(endpoint, per_page=100, page=page, **query))
            items = data[key] if key else data
            yield data, items
            if len(items) < 100:
                return
            page += 1

    def runs(self, workflow, start, end):
        endpoint = f"actions/workflows/{workflow}/runs"
        result = []
        for data, items in self.pages(
            endpoint, "workflow_runs", created=f"{start}..{end}"
        ):
            if data["total_count"] >= 1000:
                if start == end:
                    raise ValueError(
                        f"GitHub's run limit prevents a complete report for {workflow} on {start}."
                    )
                midpoint = start + (end - start) // 2
                return self.runs(workflow, start, midpoint) + self.runs(
                    workflow, midpoint + timedelta(days=1), end
                )
            result.extend(items)
        return [run for run in result if run["display_title"] != PREVIEW_TITLE]

    def jobs(self, run):
        return [
            job
            for _, items in self.pages(
                f"actions/runs/{run['id']}/jobs", "jobs", filter="all"
            )
            for job in items
            if job["conclusion"] != "skipped"
            and not job["name"].startswith("weekly-report / ")
        ]

    def legacy_issue(self, run):
        # Before the job name included the issue, the runner logged it in the step environment.
        try:
            stored = self.get(f"actions/runs/{run['id']}/logs")
            with ZipFile(BytesIO(stored)) as archive:
                for name in archive.namelist():
                    if re.fullmatch(r"[0-9]+_triage[.]txt", name):
                        with archive.open(name) as log:
                            for line in log:
                                match = re.fullmatch(
                                    rb"\S+ +ISSUE_NUMBER: ([1-9]\d*)", line.rstrip()
                                )
                                if match:
                                    return int(match[1])
        except (subprocess.CalledProcessError, subprocess.TimeoutExpired, BadZipFile):
            return None
        return None

    def fixer_prs(self, state, since=None):
        for _, items in self.pages(
            "pulls", None, state=state, sort="updated", direction="desc"
        ):
            for pr in items:
                if since and utc_date(pr["updated_at"]) < since:
                    return
                branch = pr["head"]["ref"]
                if (
                    PR_BRANCH.fullmatch(branch)
                    and (pr["head"].get("repo") or {}).get("full_name")
                    == self.repository
                ):
                    _, kind, issue, _ = branch.split("/")
                    yield kind, int(issue), pr

    def pull_requests(self, start, end):
        for kind, issue, pr in self.fixer_prs("all", start):
            if in_week(pr["created_at"], start, end) or in_week(
                pr["merged_at"], start, end
            ):
                yield kind, issue, pr

    def artifact_json(self, artifact_id, member):
        try:
            stored = self.get(f"actions/artifacts/{artifact_id}/zip")
            with ZipFile(BytesIO(stored)) as archive:
                return json.loads(archive.read(member))
        except (
            subprocess.CalledProcessError,
            subprocess.TimeoutExpired,
            BadZipFile,
            KeyError,
            ValueError,
        ):
            return {}

    def artifacts(self, run):
        return {
            item["name"]: item["id"]
            for _, items in self.pages(
                f"actions/runs/{run['id']}/artifacts", "artifacts"
            )
            for item in items
            if not item["expired"]
        }

    def engineering_metrics(self, run):
        prefix = f"agent-hosted-metrics-{run['id']}-"
        return {
            int(name.removeprefix(prefix)): self.artifact_json(
                artifact, "qip-hosted-metrics.json"
            )
            for name, artifact in self.artifacts(run).items()
            if name.startswith(prefix)
        }

    def documentation_publications(self, run):
        prefix = f"docs-publish-{run['id']}-"
        return [
            dict(item, publication_attempt=int(match[1]))
            for name, artifact in self.artifacts(run).items()
            if (match := re.fullmatch(re.escape(prefix) + r"([1-9]\d*)(?:-\d+)?", name))
            and (item := self.artifact_json(artifact, "publish.log"))
        ]


def job_seconds(job):
    if (
        not job.get("runner_id")
        or not job.get("completed_at")
        or not job.get("started_at")
    ):
        return 0
    return (
        datetime.fromisoformat(job["completed_at"])
        - datetime.fromisoformat(job["started_at"])
    ).total_seconds()


def pr_events(prs, kind, start, end):
    for key, label in (("created_at", "Opened"), ("merged_at", "Merged")):
        links = [
            f"[PR #{pr['number']}]({pr['html_url']}) (issue #{issue})"
            for group, issue, pr in prs
            if group == kind and in_week(pr[key], start, end)
        ]
        noun = "PR" if len(links) == 1 else "PRs"
        yield f"- {label} {len(links)} {noun} in the week." + (
            f" {', '.join(links)}." if links else ""
        )


def workflow_runs(api, start, end, pool):
    return dict(zip(WORKFLOWS, pool.map(lambda w: api.runs(w, start, end), WORKFLOWS)))


def previous_metrics(api, start, end):
    start, end = start - timedelta(days=7), end - timedelta(days=7)
    with ThreadPoolExecutor(max_workers=8) as pool:
        runs = workflow_runs(api, start, end, pool)
    counts = Counter(run["conclusion"] for group in runs.values() for run in group)
    return {
        "merged": sum(
            in_week(pr["merged_at"], start, end)
            for _, _, pr in api.pull_requests(start, end)
        ),
        "active": counts.total() - counts["skipped"],
        "passed": counts["success"],
        "manual": sum(r["conclusion"] != "skipped" for r in runs["agent-docs.yaml"]),
    }


def manual_docs_issue(run):
    match = re.fullmatch(r"qip-docs\|([1-9]\d*)\|run", run["display_title"])
    return int(match[1]) if match else None


def prior_failures(runs, jobs):
    failures = []
    for group in runs.values():
        for run in group:
            attempts = {
                job["run_attempt"]
                for job in jobs.get(run["id"], [])
                if job.get("conclusion") in RUN_FAILURES
                and job["run_attempt"] < run.get("run_attempt", 1)
            }
            for attempt in sorted(attempts):
                failures.append(
                    dict(
                        run,
                        html_url=attempt_url(run, attempt),
                        run_number=f"{run['run_number']}.{attempt}",
                        failed_attempt=attempt,
                    )
                )
    return failures


def recovered_docs(manual, publishing, receipts, earlier=()):
    # A successful preview or preparation cannot settle a failed publication.
    results = defaultdict(list)
    for run in manual + publishing:
        if run["conclusion"] != "success":
            continue
        for item in receipts.get(run["id"], []):
            issue = item.get("plan", {}).get("issue_number")
            if not issue or item.get("applied") is not True:
                continue
            if (
                item.get("status") == "completed"
                and item.get("decision") == "no_change"
            ):
                pr = None
            elif item.get("status") == "awaiting-merge" and item.get("pr_number"):
                pr = item["pr_number"]
            else:
                continue
            attempt = item.get("publication_attempt", run.get("run_attempt", 1))
            result = run
            if attempt > 1:
                result = dict(run, html_url=attempt_url(run, attempt))
            results[issue].append((result, pr, attempt))

    recovered = {}
    failed_runs = [r for r in manual if r["conclusion"] in RUN_FAILURES]
    for run in [*earlier, *failed_runs]:
        issue = manual_docs_issue(run)
        if not issue:
            continue
        for later, pr, attempt in results[issue]:
            if later["id"] == run["id"]:
                if attempt <= run.get("failed_attempt", 0):
                    continue
            elif run["updated_at"] > later["created_at"]:
                continue
            recovered.setdefault(issue, ([], later, pr))[0].append(run)
            break
    return recovered


def triage_activity(runs, jobs):
    rows = {
        label: ([], [])
        for label in (
            "Issue reads",
            "Classification attempts",
            "Classified",
            "Comments updated",
            "Skipped after reading",
            "Failed or interrupted",
        )
    }
    for run in runs:
        if run["event"] not in ("issues", "workflow_dispatch"):
            continue
        column = 0 if run["event"] == "issues" else 1
        for job in jobs.get(run["id"], []):
            match = re.fullmatch(r"Triage issue #([1-9]\d*)", job["name"])
            issue = int(match[1]) if match else run.get("triage_issue")
            read = named_step(job, "Read the issue").get("conclusion") == "success"
            classify = named_step(job, "Classify the issue")
            outcome = classify.get("conclusion")
            if read:
                rows["Issue reads"][column].append(issue)
            if did_run(classify) or outcome in ("success", "failure"):
                rows["Classification attempts"][column].append(issue)
                if outcome == "success":
                    rows["Classified"][column].append(issue)
                elif outcome in RUN_FAILURES:
                    rows["Failed or interrupted"][column].append(issue)
            elif read:
                rows["Skipped after reading"][column].append(issue)
            if (
                named_step(job, "Update the issue triage comment").get("conclusion")
                == "success"
            ):
                rows["Comments updated"][column].append(issue)
    return rows


def collect(api, start, end):
    with ThreadPoolExecutor(max_workers=8) as pool:
        runs = workflow_runs(api, start, end, pool)
        prs = list(api.pull_requests(start, end))
        active = [
            run
            for group in runs.values()
            for run in group
            if run["conclusion"] != "skipped"
        ]
        jobs = dict(zip((run["id"] for run in active), pool.map(api.jobs, active)))
        historical = [
            run
            for run in runs["agent-pre-ready.yaml"]
            if run["event"] in ("issues", "workflow_dispatch")
            and any(job["name"] == "triage" for job in jobs.get(run["id"], []))
        ]
        for run, issue in zip(historical, pool.map(api.legacy_issue, historical)):
            run["triage_issue"] = issue
        workers = [
            run
            for run in runs["agent-work.yaml"] + runs["agent-control.yaml"]
            if run["conclusion"] != "skipped"
            and (
                WORK_TITLE.fullmatch(run["display_title"])
                or run["display_title"].startswith(
                    ("qip-agent-auto-revise|", "qip-agent-revise|")
                )
            )
        ]
        metrics = dict(
            zip(
                (run["id"] for run in workers),
                pool.map(api.engineering_metrics, workers),
            )
        )
        queue_runs = runs["agent-docs-schedule.yaml"] + runs["agent-control.yaml"]
        publishing = [
            run
            for run in queue_runs
            if any(
                did_run(named_step(job, "Publish the documentation result"))
                for job in jobs.get(run["id"], [])
            )
        ]
        manual = [
            run
            for run in runs["agent-docs.yaml"]
            if run["conclusion"] == "success" and run["display_title"].endswith("|run")
        ]
        receipts = dict(
            zip(
                (run["id"] for run in publishing + manual),
                pool.map(api.documentation_publications, publishing + manual),
            )
        )
    return runs, prs, jobs, metrics, publishing, receipts


def render(api, start, end, collected, summary_url=None, *, previous=None, pending=()):
    runs, prs, jobs, metrics, publishing, receipts = collected
    lines = [
        "# Autonomous fixer weekly report",
        "",
        f"{start} to {end} (UTC)",
        "",
        "## Engineering",
        "",
    ]
    tasks = defaultdict(list)
    revisions = defaultdict(list)
    for run in runs["agent-work.yaml"] + runs["agent-control.yaml"]:
        by_attempt = metrics.get(run["id"], {})
        for attempt in hosted_attempts(jobs.get(run["id"], []), by_attempt):
            metric = by_attempt.get(attempt, {})
            title = run["display_title"]
            match = WORK_TITLE.fullmatch(title)
            if match:
                tasks[int(match[1])].append((int(match[2]), run, attempt, metric))
            elif title.startswith("qip-agent-auto-revise|"):
                revisions["Automatic"].append((run, attempt, metric))
            elif title.startswith("qip-agent-revise|"):
                revisions["Manual"].append((run, attempt, metric))
    attempts = [item for entries in tasks.values() for item in entries]
    versions = {
        (issue, version) for issue, entries in tasks.items() for version, *_ in entries
    }
    lines.append(
        f"| Issues | Issue and requirement-version pairs | Hosted work attempts | "
        "Repeat attempts on the same version |\n"
        f"| ---: | ---: | ---: | ---: |\n"
        f"| {len(tasks)} | {len(versions)} | {len(attempts)} | {len(attempts) - len(versions)} |"
    )
    lines.append("")
    for issue, entries in sorted(tasks.items()):
        links = []
        for version, run, attempt, metric in reversed(entries):
            outcome = metric.get("outcome") or "outcome unavailable"
            if not re.fullmatch(r"[a-z][a-z -]*", outcome):
                outcome = "outcome unavailable"
            links.append(
                f"[v{version}, run {run['id']} attempt {attempt}]({attempt_url(run, attempt)}) ({outcome})"
            )
        lines.append(
            f"- [Issue #{issue}]({api.url}/issues/{issue}). {', '.join(links)}."
        )
    for mode, entries in sorted(revisions.items()):
        links = [
            f"[Run {run['id']}]({attempt_url(run, attempt)})"
            for run, attempt, _ in entries
        ]
        lines.append(
            f"- {mode} revision attempts ({len(entries)}). {', '.join(links)}."
        )
    lines.extend(pr_events(prs, "fix", start, end))

    lines.extend(["", "## Documentation", ""])
    lines.extend(pr_events(prs, "docs", start, end))
    queue_runs = runs["agent-docs-schedule.yaml"] + runs["agent-control.yaml"]
    discoveries = [
        run
        for run in queue_runs
        if any(
            did_run(named_step(job, "Discover issues in documentation review"))
            for job in jobs.get(run["id"], [])
        )
    ]
    work_steps = [
        (run, named_step(job, "Run documentation work"))
        for run in queue_runs
        for job in jobs.get(run["id"], [])
    ]
    work = [(run, step) for run, step in work_steps if did_run(step)]
    work_failures = [run for run, step in work if step["conclusion"] in RUN_FAILURES]
    lines.append(
        f"- {len(discoveries)} queue runs reached discovery. "
        f"{len(work)} queue or command jobs reached documentation work."
    )
    if work_failures:
        lines.append(
            f"- {len(work_failures)} documentation work steps failed or were interrupted. "
            + ", ".join(
                f"[Run {run['id']}]({attempt_url(run)})" for run in work_failures[:5]
            )
            + "."
        )
    queue_receipts = [item for run in publishing for item in receipts[run["id"]]]
    lines.append(
        f"- {len(publishing)} queue or command runs reached publication. "
        f"{len(queue_receipts)} publication receipts are available."
    )
    applied = [
        item
        for group in receipts.values()
        for item in group
        if item.get("applied") is True
    ]
    completed = [
        item["plan"]["issue_number"]
        for item in applied
        if item.get("decision") == "no_change" and item.get("status") == "completed"
    ]
    awaiting = [
        item["pr_number"] for item in applied if item.get("status") == "awaiting-merge"
    ]
    lines.append(
        f"- Applied receipts. No-change decisions completed ({len(completed)}). "
        f"Awaiting a PR merge at publication time ({len(awaiting)})."
    )
    manual = runs["agent-docs.yaml"]
    prepares = sum(run["display_title"].endswith("|prepare") for run in manual)
    previews = []
    applied_manual = 0
    for run in manual:
        for item in receipts.get(run["id"], []):
            if item.get("applied") is True:
                applied_manual += 1
            elif item.get("status") == "planned" and item.get("applied") is False:
                previews.append(manual_docs_issue(run))
    lines.append(
        f"- Standalone documentation dispatches ({len(manual)}). Preparation only ({prepares}), "
        f"dry-run publication receipts ({len(previews)}), and applied publication receipts ({applied_manual}). "
        "The run title does not record apply mode."
    )

    earlier = prior_failures(runs, jobs)
    if earlier:
        lines.extend(["", "### Earlier failed attempts", ""])
        lines.extend(
            f"- [Run {r['id']}, attempt {r['failed_attempt']}]({r['html_url']})"
            for r in earlier
        )
    manual_ids = {r["id"] for r in manual}
    recovered = recovered_docs(
        manual, publishing, receipts, [r for r in earlier if r["id"] in manual_ids]
    )
    if recovered:
        lines.extend(["", "### Manual documentation runs with a later publication", ""])
        for issue, (failed, later, pr) in sorted(recovered.items()):
            failures = ", ".join(
                f"[{r['run_number']}]({r['html_url']})" for r in failed
            )
            outcome = f"[PR #{pr}]({api.url}/pull/{pr})" if pr else "No edits"
            lines.append(
                f"- [Issue #{issue}]({api.url}/issues/{issue}). Failed attempts {failures}. "
                f"[Later run]({later['html_url']}) · {outcome}."
            )

    triage_steps = triage_activity(runs["agent-pre-ready.yaml"], jobs)
    lines.extend(
        [
            "",
            "## Issue triage",
            "",
            "| Step | Automatic | Manual |",
            "| --- | ---: | ---: |",
        ]
    )
    for label, (automatic_issues, manual_issues) in triage_steps.items():
        lines.append(f"| {label} | {len(automatic_issues)} | {len(manual_issues)} |")

    lines.extend(
        [
            "",
            "## Operations",
            "",
            "| Workflow | Active runs | Skipped | Succeeded | Failed or interrupted | Other | Runner job minutes |",
            "| --- | ---: | ---: | ---: | ---: | ---: | ---: |",
        ]
    )
    operations = []
    runner_seconds = 0
    for workflow, label in WORKFLOWS.items():
        group = runs[workflow]
        counts = Counter(run["conclusion"] for run in group)
        failures = [run for run in group if run["conclusion"] in RUN_FAILURES]
        active = len(group) - counts["skipped"]
        other = active - counts["success"] - len(failures)
        operations.append(Workflow(label, active, failures))
        seconds = sum(
            job_seconds(job) for run in group for job in jobs.get(run["id"], [])
        )
        runner_seconds += seconds
        link = f"[{label}]({api.url}/actions/workflows/{workflow})"
        lines.append(
            f"| {link} | {active} | {counts['skipped']} | {counts['success']} | "
            f"{len(failures)} | {other} | {seconds / 60:.1f} |"
        )
    totals = Counter(run["conclusion"] for group in runs.values() for run in group)
    lines.extend(
        [
            "",
            f"Total runner job minutes: {runner_seconds / 60:.1f}.",
            "",
            (
                "Active runs exclude skipped workflows. "
                "Run counts use the latest workflow conclusion for runs created in the week. "
                "Runner job minutes sum completed job elapsed time across available attempts for those runs. "
                "Times can include overlapping jobs."
            ),
            "",
        ]
    )
    for workflow in operations:
        label, failures = workflow.name, workflow.failures
        if failures:
            links = ", ".join(
                f"[{run['conclusion']} {run['id']}]({attempt_url(run)})"
                for run in failures
            )
            lines.append(
                f"- {label} failures and interruptions ({len(failures)}). {links}."
            )
    waits = sum(
        job_seconds(job)
        for run in runs["agent-pre-ready.yaml"]
        for job in jobs.get(run["id"], [])
        if job["name"] == "wait-for-pr"
    )
    lines.append(
        f"- Issue triage spent {waits / 60:.1f} runner job minutes waiting for a pull request."
    )

    lines.extend(["", "## Measured engineering usage", ""])
    measured_attempts = attempts + [
        entry for entries in revisions.values() for entry in entries
    ]
    usage = [
        metric["openrouter"]
        for *_, metric in measured_attempts
        if metric.get("openrouter")
    ]
    if usage:
        cost = sum(item["known_cost_usd"] for item in usage)
        requests = sum(item["attempts"] for item in usage)
        unpriced = sum(item["unknown_costs"] for item in usage)
        lines.append(
            f"- Known OpenRouter charges (${cost:.2f}) and request attempts ({requests}). "
            f"Usage records cover {len(usage)} of {len(measured_attempts)} hosted work and revision attempts. "
            f"Entries without a recorded charge ({unpriced})."
        )
    else:
        lines.append(
            "- OpenRouter usage receipts are unavailable for the hosted work attempts in this report."
        )
    links = ReportLinks(api.url, summary_url)
    email = render_email(
        links=links,
        start=start,
        end=end,
        engineering=Engineering(tasks, len(attempts), usage, len(measured_attempts)),
        merged=[row for row in prs if in_week(row[2]["merged_at"], start, end)],
        previous=previous,
        pending=pending,
        triage=triage_steps,
        docs=Documentation(completed, awaiting, previews, recovered),
        operations=Operations(
            operations,
            totals["success"],
            totals["skipped"],
            runner_seconds / 60,
            sum(r["conclusion"] != "skipped" for r in manual),
            earlier,
        ),
    )
    if links.groups:
        lines[4:4] = ["## Report links", "", *links.markdown(), ""]
    return "\n".join(lines) + "\n", email


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--repository", required=True)
    parser.add_argument(
        "--reference-date",
        type=date.fromisoformat,
        default=datetime.now(UTC).date(),
    )
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--html", type=Path)
    parser.add_argument("--summary-url")
    parser.add_argument("--subject-file", type=Path)
    args = parser.parse_args()
    start, end = previous_week(args.reference_date)
    api = GitHub(args.repository)
    markdown, email = render(
        api,
        start,
        end,
        collect(api, start, end),
        args.summary_url,
        previous=previous_metrics(api, start, end) if args.html else None,
        pending=list(api.fixer_prs("open")) if args.html else (),
    )
    args.output.write_text(markdown, encoding="utf-8")
    if args.html:
        args.html.write_text(email, encoding="utf-8")
    if args.subject_file:
        with args.subject_file.open("a", encoding="utf-8") as output:
            output.write(
                f"subject=Autonomous fixer weekly report ({start} to {end} UTC)\n"
            )


if __name__ == "__main__":
    main()
