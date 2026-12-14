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

from weekly_email import render_email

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


def hosted_jobs(jobs):
    return [
        job for job in jobs if did_run(named_step(job, "Run the author and reviewer"))
    ]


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

    def pull_requests(self, start, end):
        for _, items in self.pages(
            "pulls", None, state="all", sort="updated", direction="desc"
        ):
            for pr in items:
                if utc_date(pr["updated_at"]) < start:
                    return
                branch = pr["head"]["ref"]
                if (
                    not PR_BRANCH.fullmatch(branch)
                    or (pr["head"].get("repo") or {}).get("full_name")
                    != self.repository
                ):
                    continue
                if in_week(pr["created_at"], start, end) or in_week(
                    pr["merged_at"], start, end
                ):
                    _, kind, issue, _ = branch.split("/")
                    yield kind, int(issue), pr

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
            item
            for name, artifact in self.artifacts(run).items()
            if name.startswith(prefix)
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


def collect(api, start, end):
    with ThreadPoolExecutor(max_workers=8) as pool:
        runs = dict(
            zip(
                WORKFLOWS,
                pool.map(lambda workflow: api.runs(workflow, start, end), WORKFLOWS),
            )
        )
        prs = list(api.pull_requests(start, end))
        active = [
            run
            for workflow, group in runs.items()
            if workflow != "agent-docs.yaml"
            for run in group
            if run["conclusion"] != "skipped"
        ]
        jobs = dict(zip((run["id"] for run in active), pool.map(api.jobs, active)))
        workers = [
            run
            for run in runs["agent-work.yaml"] + runs["agent-control.yaml"]
            if hosted_jobs(jobs.get(run["id"], []))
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


def render(api, start, end, collected, summary_url=None):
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
        for job in hosted_jobs(jobs.get(run["id"], [])):
            attempt = job["run_attempt"]
            metric = metrics.get(run["id"], {}).get(attempt, {})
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
    completed = sum(
        item.get("decision") == "no_change" and item.get("status") == "completed"
        for item in applied
    )
    awaiting = sum(item.get("status") == "awaiting-merge" for item in applied)
    lines.append(
        f"- Applied receipts. No-change decisions completed ({completed}). "
        f"Awaiting a PR merge at publication time ({awaiting})."
    )
    manual = runs["agent-docs.yaml"]
    prepares = sum(run["display_title"].endswith("|prepare") for run in manual)
    manual_receipts = [item for run in manual for item in receipts.get(run["id"], [])]
    previews = sum(
        item.get("status") == "planned" and item.get("applied") is False
        for item in manual_receipts
    )
    applied_manual = sum(item.get("applied") is True for item in manual_receipts)
    lines.append(
        f"- Standalone documentation dispatches ({len(manual)}). Preparation only ({prepares}), "
        f"dry-run publication receipts ({previews}), and applied publication receipts ({applied_manual}). "
        "The run title does not record apply mode."
    )

    lines.extend(["", "## Issue triage", ""])
    triage_steps = Counter(
        step["name"]
        for run in runs["agent-pre-ready.yaml"]
        if run["event"] == "issues"
        for job in jobs.get(run["id"], [])
        for step in job["steps"]
        if step["conclusion"] == "success"
    )
    lines.append(
        f"- {triage_steps['Read the issue']} issue reads, "
        f"{triage_steps['Classify the issue']} successful classifications, "
        f"and {triage_steps['Update the issue triage comment']} successful comment steps after issue-open events."
    )

    lines.extend(
        [
            "",
            "## Operations",
            "",
            "| Workflow | Runs | Skipped | Succeeded | Failed or interrupted | Other | Runner job minutes |",
            "| --- | ---: | ---: | ---: | ---: | ---: | ---: |",
        ]
    )
    operations = []
    for workflow, label in WORKFLOWS.items():
        group = runs[workflow]
        counts = Counter(run["conclusion"] for run in group)
        failed = sum(counts[status] for status in RUN_FAILURES)
        other = len(group) - counts["skipped"] - counts["success"] - failed
        operations.append(
            (workflow, label, (counts["success"], counts["skipped"], failed, other))
        )
        minutes = (
            sum(job_seconds(job) for run in group for job in jobs.get(run["id"], []))
            / 60
        )
        duration = "—" if workflow == "agent-docs.yaml" else f"{minutes:.1f}"
        link = f"[{label}]({api.url}/actions/workflows/{workflow})"
        lines.append(
            f"| {link} | {len(group)} | {counts['skipped']} | {counts['success']} | {failed} | {other} | {duration} |"
        )
    lines.extend(
        [
            "",
            (
                "Run counts use the latest workflow conclusion for runs created in the week. "
                "Runner job minutes sum completed job elapsed time across available attempts for those runs. "
                "Standalone documentation dispatches have run counts only. "
                "Times can include overlapping jobs."
            ),
            "",
        ]
    )
    for workflow, label in WORKFLOWS.items():
        failures = [run for run in runs[workflow] if run["conclusion"] in RUN_FAILURES]
        if failures:
            links = ", ".join(
                f"[{run['conclusion']} {run['id']}]({attempt_url(run)})"
                for run in failures[:5]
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
    email = render_email(
        url=api.url,
        start=start,
        end=end,
        tasks=tasks,
        attempts=len(attempts),
        merged=[row for row in prs if in_week(row[2]["merged_at"], start, end)],
        triage=triage_steps,
        completed=completed,
        awaiting=awaiting,
        previews=previews,
        operations=operations,
        usage=usage,
        measured=len(measured_attempts),
        summary_url=summary_url,
    )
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
        api, start, end, collect(api, start, end), args.summary_url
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
