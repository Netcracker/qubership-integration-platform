"""Render the weekly digest with inline styles for mail clients."""

from dataclasses import dataclass, field
from html import escape


def link(url, label, color="#2758c5"):
    return (
        f'<a style="color:{color};text-decoration:none;font-weight:bold" '
        f'href="{escape(url, quote=True)}">{escape(label)}</a>'
    )


@dataclass
class Workflow:
    name: str
    active: int
    failures: list


@dataclass
class Operations:
    workflows: list[Workflow]
    passed: int
    skipped: int
    runner_minutes: float
    manual_runs: int
    earlier: list


@dataclass
class Engineering:
    tasks: dict
    attempts: int
    usage: list
    measured: int


@dataclass
class Documentation:
    completed: list
    awaiting: list
    previews: list
    recovered: dict


@dataclass
class ReportLinks:
    url: str
    summary_url: str | None
    groups: dict = field(default_factory=dict)

    def count(self, label, numbers, kind="issue", color="#2758c5"):
        path = "pull" if kind == "pr" else "issues"
        targets = {n: f"{self.url}/{path}/{n}" for n in sorted(set(numbers) - {None})}
        return self.link_targets(label, targets, len(numbers), None in numbers, color)

    def link_targets(self, label, targets, count, partial=False, color="#2758c5"):
        if not targets:
            return str(count)
        if len(targets) == 1:
            target = next(iter(targets.values()))
        else:
            self.groups[label] = targets
            target = self.summary_url or f"#group-{len(self.groups)}"
        result = link(target, str(len(targets)), color)
        if count == len(targets):
            return result
        qualifier = "linked" if partial else "distinct"
        return f"{count} ({result} {qualifier})"

    def markdown(self):
        for label, targets in self.groups.items():
            items = ", ".join(f"[#{n}]({url})" for n, url in targets.items())
            yield f"- **{label}** · {items}"

    def local_index(self):
        if self.summary_url or not self.groups:
            return ""
        rows = []
        for i, (label, targets) in enumerate(self.groups.items(), 1):
            items = " ".join(link(url, f"#{n}") for n, url in targets.items())
            rows.append(f'<p id="group-{i}"><b>{escape(label)}</b><br>{items}</p>')
        return section("Report links", "".join(rows))


def table(rows, style=""):
    return (
        '<table role="presentation" width="100%" cellpadding="0" cellspacing="0" border="0" '
        f'style="border-collapse:collapse;{style}">{rows}</table>'
    )


def section(title, content):
    return (
        '<tr><td class="pad" style="padding:24px 32px;border-top:1px solid #e1e6ef">'
        f'<h2 style="margin:0 0 14px;font-size:19px;color:#152341">{title}</h2>{content}</td></tr>'
    )


def note(text):
    return f'<div style="font-size:13px;line-height:20px;color:#526781;margin-top:10px">{text}</div>'


def rate(passed, total):
    return f"{passed/total:.1%}" if total else "—"


def headline(start, end, merged, active, passed, previous, measured, links):
    dates = f"{start:%d %b} – {end:%d %b %Y} UTC"
    comparison = ["", "", ""]
    if previous:
        comparison = [
            str(previous["merged"]),
            str(previous["active"]),
            rate(previous["passed"], previous["active"]),
        ]
    numbers = links.count(
        "PRs merged", [pr["number"] for _, _, pr in merged], "pr", "#ffffff"
    )
    cells = ""
    for value, label, prior in zip(
        (numbers, active, rate(passed, active)),
        ("PRs merged", "Active runs", "Runs passed"),
        comparison,
    ):
        before = f"<br>{prior} last week" if prior else ""
        cells += f"""<td width="33%" valign="top" style="padding-top:16px;color:#aabed5;font-size:12px">
        <b style="font-size:29px;line-height:38px;color:#fff">{value}</b><br>
        <span style="font-size:14px;color:#dae6f5">{label}</span>{before}</td>"""
    intro = (
        ""
        if measured
        else "<p style='margin:10px 0 0'>No engineering work or revisions ran this week.</p>"
    )
    return f"""<tr><td class="pad" bgcolor="#102743" style="padding:28px 34px;border-top:5px solid #40d2b3">
    <div style="font-size:12px;letter-spacing:1.6px;font-weight:bold;color:#67e5c7">
    <span style="background:#67e5c7;color:#102743;border-radius:4px;padding:4px 7px">QIP</span>
    &nbsp; AUTONOMOUS FIXER</div>
    <h1 style="font-size:31px;line-height:36px;margin:20px 0 6px;color:#fff">Weekly report</h1>
    <div style="color:#cbdaf7;font-size:14px;margin-bottom:20px">{dates}{intro}</div>
    {table("<tr>"+cells+"</tr>", "border-top:1px solid #405277;")}
    </td></tr>"""


def attention(url, pending):
    if not pending:
        return ""
    rows = ""
    for kind, issue, pr in pending[:10]:
        if pr["draft"]:
            tag, bg, ink = "DRAFT", "#ffedc7", "#8b4e07"
            action = "Check what remains before requesting review."
        else:
            tag, bg, ink = "REVIEW", "#d7f6ec", "#07634e"
            action = "Review the changes and check CI."
        topic = "Documentation" if kind == "docs" else "Engineering"
        issue_link = link(f"{url}/issues/{issue}", f"#{issue}")
        rows += f"""<tr><td valign="top" width="82" style="padding:14px 0;border-top:1px solid #e6ebf0">
        <span style="background:{bg};color:{ink};font-size:11px;font-weight:bold;
        padding:5px 8px;border-radius:5px">{tag}</span></td>
        <td style="padding:12px 0;border-top:1px solid #e6ebf0;font-size:14px;overflow-wrap:anywhere">
        {link(pr["html_url"], "#"+str(pr["number"]))} &nbsp; <b>{escape(pr["title"])}</b>
        {note(f'{topic} · {issue_link} · {action}')}</td></tr>"""
    caption = "Open fixer PRs when this report was generated, including earlier weeks."
    if len(pending) > 10:
        caption += " Showing the 10 most recently updated."
    return section(
        f"Needs attention &nbsp;·&nbsp; {len(pending)}", table(rows) + note(caption)
    )


def triage_funnel(links, rows):
    def cell(label, source, numbers, total):
        count = links.count(f"{label} ({source})", numbers)
        width = min(100, 100 * len(numbers) / total) if total else 0
        color = "#b5353f" if label == "Failed or interrupted" else "#2758c5"
        progress = ""
        if width:
            progress = table(
                f'<tr><td bgcolor="{color}" height="4" width="{width:.2f}%"></td><td></td></tr>'
            )
        return f'<td align="right" width="27%" style="padding:6px 0 6px 12px">{count}{progress}</td>'

    automatic, manual = rows["Issue reads"]
    header = '<tr><td></td><th align="right">Automatic</th><th align="right">Manual</th></tr>'
    body = "".join(
        f'<tr><td style="padding:6px 0;font-size:14px">{label}</td>'
        + cell(label, "automatic", opened, len(automatic))
        + cell(label, "manual", dispatched, len(manual))
        + "</tr>"
        for label, (opened, dispatched) in rows.items()
    )
    return section(
        "Issue triage",
        table(header + body)
        + note(
            "Automatic triage runs when an issue opens. Manual runs include repeat checks."
        ),
    )


def documentation(links, docs):
    cells = ""
    for label, numbers, kind, color in [
        ("Reviews closed without edits", docs.completed, "issue", "#ecf8f4"),
        ("PRs awaiting merge at publication", docs.awaiting, "pr", "#f0f3ff"),
    ]:
        cells += f"""<td valign="top" width="50%" bgcolor="{color}" style="padding:14px;font-size:14px">
        <b style="font-size:25px">{links.count(label, numbers, kind)}</b><br>{label}</td>"""
    content = table("<tr>" + cells + "</tr>") + note(
        "Confirmed manual dry runs · "
        + links.count("Confirmed manual dry runs", docs.previews)
    )
    targets = {n: f"{links.url}/issues/{n}" for n in docs.completed}
    targets.update({n: f"{links.url}/pull/{n}" for n in docs.awaiting})
    total = links.link_targets(
        "Documentation decisions", targets, len(docs.completed) + len(docs.awaiting)
    )
    return section(f"Documentation decisions &nbsp;·&nbsp; {total}", content)


def run_links(runs):
    return " &nbsp; ".join(link(r["html_url"], f"#{r['run_number']}") for r in runs)


def recoveries(url, recovered):
    if not recovered:
        return ""
    count = sum(len(failed) for failed, _, _ in recovered.values())
    rows = ""
    for issue, (failed, later, pr) in sorted(recovered.items()):
        outcome = link(f"{url}/pull/{pr}", f"PR #{pr}") if pr else "No edits"
        rows += f"""<tr><td style="padding:7px 4px">{link(f"{url}/issues/{issue}", f"#{issue}")}</td>
        <td>{run_links(failed)}</td><td>{link(later["html_url"], "Passed")} · {outcome}</td></tr>"""
    return f"""<div style="background:#eaf8f3;padding:11px 13px;border-left:3px solid #19a783;
    font-size:14px;margin:14px 0">
    <b>Documentation recoveries</b><br>Failed attempts · {count} &nbsp;
    Issues with a later publication · {len(recovered)}</div>""" + table(
        '<tr style="color:#526a83;font-size:12px"><td>Issue</td><td>Failed attempts</td><td>Later result</td></tr>'
        + rows,
        "font-size:14px;",
    )


def delivery_section(url, checks):
    if not checks:
        return ""
    rows = ""
    for message, entries in checks.items():
        targets = " &nbsp; ".join(
            f'<span style="white-space:nowrap">{link(f"{url}/issues/{issue}", f"#{issue}")} · {link(run, "Run")}</span>'
            for issue, run in entries
        )
        rows += f"""<tr><td style="padding:10px 12px;border-left:3px solid #d99018;background:#fff8e9;font-size:14px">
        <b>{escape(message)}</b><br><span style="line-height:26px">{targets}</span></td></tr>"""
    count = sum(map(len, checks.values()))
    return section(
        f"Delivery checks &nbsp;·&nbsp; {count}",
        table(rows)
        + note(
            "Worker phases are live. Documentation receipts cover runs started in the report week."
        ),
    )


def render_email(
    *,
    links,
    start,
    end,
    engineering,
    merged,
    previous,
    pending,
    triage,
    docs,
    operations,
    checks,
):
    url, summary_url = links.url, links.summary_url
    tasks, usage = engineering.tasks, engineering.usage
    measured, attempts = engineering.measured, engineering.attempts
    passed = operations.passed
    recovered = docs.recovered
    total = sum(w.active for w in operations.workflows)
    header = headline(start, end, merged, total, passed, previous, measured, links)
    rows = []
    for kind, issue, pr in merged[:10]:
        tag = "Docs" if kind == "docs" else "Code"
        bg, ink = ("#f1ebff", "#6348ae") if kind == "docs" else ("#daf6ec", "#07745f")
        rows.append(
            f"""<tr><td valign="top" width="60" style="padding:9px 0">
        <span style="border-radius:4px;padding:4px 8px;font-weight:bold;font-size:12px;
        background:{bg};color:{ink}">{tag}</span></td>
        <td style="padding:9px 0;line-height:21px;overflow-wrap:anywhere;word-break:break-word">
        {link(pr["html_url"], "#" + str(pr["number"]))} &nbsp;{escape(pr["title"])}
        <br><span style="font-size:12px;color:#61718b"><a href="{escape(url)}/issues/{issue}"
        style="color:#61718b;text-decoration:none">Issue #{issue}</a></span></td></tr>"""
        )
    shipped = table("".join(rows)) if rows else "No fixer PRs merged this week."
    if len(merged) > 10:
        shipped += f"<p>Showing 10 of {len(merged)} merged PRs.</p>"
    activity = []
    for issue, entries in sorted(tasks.items())[:10]:
        _, run, attempt, metric = max(
            entries, key=lambda item: (item[1]["id"], item[2])
        )
        outcome = metric.get("outcome", "")
        label, color = {
            "author-reported-fixed": ("Fix reported", "#087762"),
            "needs-human": ("Needs input", "#9c500c"),
            "blocked": ("Blocked", "#b5353f"),
        }.get(outcome, ("See run", "#50627e"))
        activity.append(
            f"""<tr><td style="padding:8px 0">{link(f"{url}/issues/{issue}", f"Issue #{issue}")}</td>
        <td style="color:#61718b">{len(entries)} {'attempt' if len(entries) == 1 else 'attempts'}</td>
        <td align="right"><a href="{escape(run['html_url'])}/attempts/{attempt}"
        style="color:{color};font-weight:bold;text-decoration:none">{label} &#8599;</a></td></tr>"""
        )
    notes = f"{attempts} engineering attempts. Cost data covers {len(usage)} of {measured} work and revision attempts."
    if usage:
        cost = sum(item["known_cost_usd"] for item in usage)
        notes += f" Recorded cost ${cost:.2f}."
    if len(tasks) > 10:
        notes += f" Showing 10 of {len(tasks)} issues."
    if any(item["unknown_costs"] for item in usage):
        notes += " Some requests have no recorded charge."
    activity_table = (
        table("".join(activity))
        + f'<div style="font-size:13px;color:#5b6b85;line-height:20px;margin-top:8px">{notes}</div>'
    )
    failed = sum(len(w.failures) for w in operations.workflows)
    totals = [passed, failed, total - passed - failed]
    colors = ["#078776", "#dc5560", "#e8aa45"]
    segments = "".join(
        f'<td bgcolor="{color}" width="{count * 100 / total:.2f}%" height="10" '
        'style="line-height:10px;font-size:1px">&nbsp;</td>'
        for color, count in zip(colors, totals)
        if count
    )
    legend = " &nbsp; ".join(
        f'<span style="white-space:nowrap"><b style="color:{color}">&#9632;</b> {count:,} {name}</span>'
        for name, color, count in zip(
            ["passed", "failed or interrupted", "other"], colors, totals
        )
        if count
    )
    health = table(f"<tr>{segments}</tr>") if total else ""
    health += (
        f'<p style="font-size:13px;line-height:22px;margin:8px 0 12px">{legend}</p>'
    )
    health += (
        f'<div style="font-size:13px;color:#5b6b85;margin-bottom:12px">'
        f"{operations.runner_minutes:,.1f} runner job minutes &nbsp;·&nbsp; "
        f"{operations.skipped:,} skipped runs excluded</div>"
    )
    recovered_urls = {
        r["html_url"] for failed_runs, _, _ in recovered.values() for r in failed_runs
    }
    if previous:
        health += note(
            f"Manual documentation runs · {operations.manual_runs} this week, {previous['manual']} last week."
        )
    health += recoveries(url, recovered)
    earlier = [r for r in operations.earlier if r["html_url"] not in recovered_urls]
    if earlier:
        health += note("Other earlier failed attempts · " + run_links(earlier))
    for workflow in operations.workflows:
        failures = workflow.failures
        remaining = [r for r in failures if r["html_url"] not in recovered_urls]
        if remaining:
            count = f"{len(failures)} of {workflow.active} failed or were interrupted."
            if len(remaining) != len(failures):
                count = f"{len(remaining)} without a confirmed later publication."
            health += (
                f'<div style="padding:7px 0"><b>{workflow.name}</b> &nbsp; {count}'
                f'<div style="font-size:13px;line-height:22px">{run_links(remaining)}</div></div>'
            )
    target = escape(summary_url or url + "/actions")
    button = "View full report" if summary_url else "View GitHub Actions"
    footer = (
        '<tr><td align="center" bgcolor="#eef3fc" style="padding:24px">'
        f'<a href="{target}" style="color:#fff;background:#2454bc;padding:12px 20px;'
        'display:inline-block;border-radius:6px;font-weight:bold;text-decoration:none">'
        f"{button} &#8594;</a></td></tr>"
    )
    body = (
        header
        + delivery_section(url, checks)
        + attention(url, pending)
        + (section("Engineering activity", activity_table) if measured else "")
        + triage_funnel(links, triage)
        + documentation(links, docs)
        + section("What merged", shipped)
        + section(f"Workflow health &nbsp;·&nbsp; {total:,} active runs", health)
        + links.local_index()
        + footer
    )
    layout = "max-width:740px;text-align:left;background:#fff;font:15px/1.45 Arial,Helvetica,sans-serif;color:#273852;"
    return f"""<!doctype html><html lang="en"><head><meta charset="utf-8">
    <meta name="viewport" content="width=device-width, initial-scale=1">
    <title>QIP weekly report</title><style>@media only screen and (max-width:520px){{
    .pad{{padding:20px 16px!important}}.outer{{padding:0!important}}}}</style></head>
    <body style="margin:0;background:#edf1f7;color:#273852;font:15px/1.45 Arial,Helvetica,sans-serif">
    <div class="outer" style="padding:28px 8px"><center>
    <!--[if mso]><table width="740" role="presentation"><tr><td><![endif]-->
    {table(body, layout)}
    <!--[if mso]></td></tr></table><![endif]-->
    </center></div></body></html>"""
