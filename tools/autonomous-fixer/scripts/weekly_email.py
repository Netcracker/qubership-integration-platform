"""Render the weekly digest with inline styles for mail clients."""

from html import escape


def link(url, label):
    return (
        '<a style="color:#2758c5;text-decoration:none;font-weight:bold" '
        f'href="{escape(url, quote=True)}">{escape(label)}</a>'
    )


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


def render_email(
    *,
    url,
    start,
    end,
    tasks,
    attempts,
    merged,
    triage,
    completed,
    awaiting,
    previews,
    operations,
    usage,
    measured,
    summary_url,
):
    date_range = f"{start:%d %b} – {end:%d %b %Y} UTC"
    cost = sum(item["known_cost_usd"] for item in usage)
    price = f"${cost:.2f}" if usage else "—"
    metrics = "".join(
        '<td width="33%" valign="top" style="padding-top:12px;color:#cbdaf7;font-size:13px">'
        f'<b style="font-size:29px;line-height:38px;color:#ffffff">{value}</b><br>{label}</td>'
        for value, label in [
            (len(merged), "PRs merged"),
            (len(tasks), "Issues handled"),
            (price, "Engineering cost"),
        ]
    )
    header = f"""<tr><td class="pad" bgcolor="#13264b"
    style="padding:28px 32px;background:#13264b;border-top:5px solid #40d2b3">
    <div style="font-size:12px;letter-spacing:1.6px;font-weight:bold;color:#67e5c7">
    QIP &nbsp; / &nbsp; AUTONOMOUS FIXER</div>
    <h1 style="font-size:30px;line-height:36px;margin:12px 0 4px;color:#fff">Weekly report</h1>
    <div style="color:#cbdaf7;font-size:14px;margin-bottom:24px">{date_range}</div>
    {table("<tr>"+metrics+"</tr>", "border-top:1px solid #405277;")}
    </td></tr>"""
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
    if len(tasks) > 10:
        notes += f" Showing 10 of {len(tasks)} issues."
    if any(item["unknown_costs"] for item in usage):
        notes += " Some requests have no recorded charge."
    engineering = (
        table("".join(activity))
        + f'<div style="font-size:13px;color:#5b6b85;line-height:20px;margin-top:8px">{notes}</div>'
    )
    stats = [
        ("Issues read", triage["Read the issue"]),
        ("Classifications completed", triage["Classify the issue"]),
        ("Triage comment updates", triage["Update the issue triage comment"]),
        ("Reviews closed without edits", completed),
        ("Docs PRs awaiting merge at publication", awaiting),
        ("Confirmed manual dry runs", previews),
    ]
    review = table(
        "".join(
            f'<tr><td style="padding:6px 0">{text}</td>'
            f'<td align="right" style="font-weight:bold;padding-left:12px">{value:,}</td></tr>'
            for text, value in stats
        )
    )
    total = sum(sum(counts) for _, _, counts in operations)
    totals = [sum(counts[i] for _, _, counts in operations) for i in range(4)]
    colors = ["#078776", "#c6d1e4", "#dc5560", "#e8aa45"]
    segments = "".join(
        f'<td bgcolor="{color}" width="{count * 100 / total:.2f}%" height="10" '
        'style="line-height:10px;font-size:1px">&nbsp;</td>'
        for color, count in zip(colors, totals)
        if count
    )
    legend = " &nbsp; ".join(
        f'<span style="white-space:nowrap"><b style="color:{color}">&#9632;</b> {count:,} {name}</span>'
        for name, color, count in zip(
            ["passed", "skipped", "failed or interrupted", "other"], colors, totals
        )
        if count
    )
    health = table(f"<tr>{segments}</tr>") if total else ""
    health += (
        f'<p style="font-size:13px;line-height:22px;margin:8px 0 12px">{legend}</p>'
    )
    for path, name, counts in operations:
        if counts[2]:
            workflow_link = link(url + "/actions/workflows/" + path, name)
            health += (
                f'<div style="padding:5px 0">{workflow_link} &nbsp; '
                f"{counts[2]} of {sum(counts)} failed or were interrupted.</div>"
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
        + section("Merged pull requests", shipped)
        + section("Engineering activity", engineering)
        + section("Triage and documentation", review)
        + section(f"Workflow runs &nbsp;·&nbsp; {total:,}", health)
        + footer
    )
    layout = "max-width:660px;text-align:left;background:#fff;font:15px/1.45 Arial,Helvetica,sans-serif;color:#273852;"
    return f"""<!doctype html><html lang="en"><head><meta charset="utf-8">
    <meta name="viewport" content="width=device-width, initial-scale=1">
    <title>QIP weekly report</title><style>@media only screen and (max-width:520px){{
    .pad{{padding:20px 16px!important}}.outer{{padding:0!important}}}}</style></head>
    <body style="margin:0;background:#edf1f7;color:#273852;font:15px/1.45 Arial,Helvetica,sans-serif">
    <div class="outer" style="padding:28px 8px"><center>
    <!--[if mso]><table width="660" role="presentation"><tr><td><![endif]-->
    {table(body, layout)}
    <!--[if mso]></td></tr></table><![endif]-->
    </center></div></body></html>"""
