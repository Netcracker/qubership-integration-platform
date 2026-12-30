# Engineering on GitHub Actions

In `hosted` mode, the engineering worker runs OpenCode 2.6.7 on a GitHub runner and calls the configured models through OpenRouter. The author follows the [engineering guide](../../.apm/skills/fix-issue/engineering.md), edits the candidate checkout, runs product checks on the runner's kind cluster, and delegates source reviews in OpenCode. A separate job validates the candidate and publishes the PR. Local engineering runs use Codex. Jev runs separately for pre-ready triage and documentation review.

## Repository setup

If the repository used the earlier experimental release, finish its outstanding runs and publications and close or merge its agent PRs before updating the workflows. Resume or apply older runs on the release that created them. Keep archived evidence with its original source revision.

Install the workflows, controller, product source, and agent skills on the repository's default branch. Enable Actions, create the `ready-for-agent` label, and make sure the runner can restore or download the QIP kind workflow's dependencies. A new fork may have cold caches. Configure the variables and secrets below, including the new `QIP_AGENT_*` names, then open a new issue to start work.

| Repository variable | Hosted setting |
| --- | --- |
| `AGENT_ENABLED` | `true` |
| `AGENT_MODE` | `hosted`. The default is the model-free `fake` worker. |
| `AGENT_ALLOWED_ACTORS` | Comma-separated GitHub logins allowed to assign, answer, and stop work. Their issue comments can supply context for a new assignment. |
| `AGENT_SCOPE_PATHS` | Optional comma-separated paths for new tasks. Defaults to the QIP product modules, including help, infrastructure and end-to-end tests, plus the root Maven, npm and Lombok build files. Set `ui,e2e` to limit changes to the UI and its end-to-end tests. |
| `QIP_AGENT_MODEL` (default) | `openrouter/openai/gpt-6-luna` |
| `QIP_AGENT_EFFORT` (default) | `high` |
| `QIP_AGENT_REVIEW_MODEL` (default) | `openrouter/openai/gpt-6-luna` |
| `QIP_AGENT_REVIEW_EFFORT` (default) | `xhigh` |
| `AGENT_USE_ORG_BOT` | Set to `true` to publish from the organization account. |
| `AGENT_ORG_BOT_LOGIN` | GitHub login that owns `GH_ACCESS_TOKEN`, for example `NetcrackerCLPLCI` in QIP. Required in organization account mode. The fixer skips commands, issue events and submitted reviews from this login before allocating a runner. |
| `AGENT_DOCS_PROJECT_NUMBER` | Optional. Project number under the repository owner. Defaults to `12`. Engineering and documentation use the same board. |
| `AGENT_AUTO_PUBLISH` | Set to `true` to publish a verified candidate automatically. Leave unset for manual publication of the selected worker run and attempt. |

| Repository secret | Where it is used |
| --- | --- |
| `AGENT_DOCS_GITHUB_TOKEN` | Optional for engineering. Grant write access to the selected project to move existing issue cards on admission and PR publication. Without it, engineering runs skip board updates. |
| `OPENROUTER_API_KEY` | Model calls in the worker. A dedicated key lets you track its usage and revoke it independently. |
| `AGENT_PUBLICATION_TOKEN` | Required for trusted engineering jobs when `AGENT_USE_ORG_BOT` is unset or disabled. Grant Variables read, Contents and Pull requests write, and Issues read on this repository. The publisher creates a branch and PR and reads the issue to confirm eligibility. |

With `AGENT_USE_ORG_BOT=true`, trusted jobs use the organization secret `GH_ACCESS_TOKEN`
for new issue comments, labels, branches, and PRs. Existing GitHub Actions comments keep their
original author when the fixer edits them. Actions still uses its workflow token to dispatch
work. Grant the organization token Variables read access. Trusted jobs reread the settings before admission
and publication. Initial fixes and revisions share a workflow queue before admission.
The worker prepares its checkpoint on the runner that consumes it.

Post clarifications before adding `ready-for-agent` or posting `/agent fix` to start a new task. The fixer replies to the command in the issue. The task comment links to the latest worker, including runs started by a label. If an answer starts a worker, the reply links to that run. When GitHub confirms a run later, the fixer updates the original reply.
The controller saves the text, author, and source of earlier comments from allowed users. It skips bot comments, agent commands, and edits made after the assignment trigger.
When an edit to the issue title or description starts a new requirements version, the controller captures the comments again as of that edit. Retries and pull request revisions keep the snapshot for their requirements version. Answer an open agent question with `/agent answer <answer>`. If several questions are open, use the number in the prompt. After resolving a technical blocker, use `/agent retry`.
If the serialized comments exceed the 16 KiB task state budget, move the longer requirements into the issue description, shorten the comments, and start again.

If you edit the issue while a worker is queued, the controller waits for that run to finish and queues the updated issue.
If the controller recorded the edit and the old run finished but the issue still shows `queued`, post `/agent retry`. The controller checks the recorded run and attempt before starting another worker.
If a completed run still needs processing, an allowed operator can run **QIP agent control** on the default branch.
Choose `reconcile-run` and enter the issue number, worker run ID, and attempt number from the worker link.
This operation processes the recorded completion. It can queue work for an edited issue or recover a candidate for manual publication.

For an initial hosted fix that failed after admission, an allowed operator can choose **Re-run failed jobs**.
The controller checks the failed attempt, current issue, settings, and operator before dispatching a fresh worker.
The rerun notifies the controller. The replacement execution appears as a separate Actions run with its own admission and checkpoint. A stop, a changed issue,
or an outstanding product decision still requires action on the issue. PR revisions use their existing revision flow. Finish active engineering runs and their PRs
before changing the organization login or turning organization mode off. Model jobs receive neither the organization's publication credential nor the project PAT.
See [documentation credentials](DOCS-GITHUB.md#repository-setup) before changing the publisher.

If the fork token cannot read the required Maven packages for the first issue, configure `QIP_AGENT_MAVEN_USERNAME` and the `QIP_AGENT_MAVEN_TOKEN` secret with Packages read access. The first issue's environment preparation and the trusted revision cache workflow use these credentials.

Hosted engineering runs use TinyFish for public web searches. OpenCode sends the search query to TinyFish without a separate API key. The author instructions exclude issue text, source code, logs, and credentials from searches. A search can hit a rate limit. The author can still read local files and fetch documentation by URL.

The inference process uses a loopback relay for its configured models. The real key is kept out of OpenCode's config and ordinary tool environment. Tools still have shell, Docker and Kubernetes access on that runner. The relay does not isolate secrets from a process controlling the host. The credential for publishing the PR belongs to a different job.

When `AGENT_DOCS_GITHUB_TOKEN` is configured, hosted worker admission moves an existing issue card from **Backlog** to **In progress**. Confirmed PR publication moves it from **In progress** to **In review**. Both use the project selected by `AGENT_DOCS_PROJECT_NUMBER` (default `12`). Other card statuses are preserved. A worker waiting for operator input records the question in the issue. If a board update fails, the Actions log reports a warning and the engineering task continues.

## First issue

Start with one issue and check disk use, the preparation log, billed OpenRouter usage, and the PR before assigning more. During rollout, verify repository permissions, concurrency, callback delivery, artifact provenance, cancellation, and recovery after an interrupted job.

1. Open a narrowly scoped issue in the repository. If `AGENT_PRE_READY_ON_OPEN` is set to `true`, this starts **QIP issue triage**. You can also record your assessment and run the workflow manually. Use its English summary as advice before assigning work. See [Pre-ready issue advice](JEV-ENGINEERING.md#pre-ready-issue-advice).
2. Add `ready-for-agent` as an allowed operator. Follow the controller's issue comment to **QIP agent work**. Compare the registered worker run and attempt, base commit, issue text, and any captured attachments.
3. Inspect the worker's preparation and author result. An `author-reported-fixed` outcome means the author reports that the checks and reviews completed. The proposed changes and evidence are available for human review. If the author needs a decision, answer the open question in the issue. A new execution starts with the recorded answer. Use `/agent stop` to stop work.
4. With automatic publication enabled, the publisher opens the PR ready for review. For manual publication, dispatch **QIP agent publish** with the issue number and exact candidate run and attempt. Inspect the changed files, evidence and ordinary PR CI before merging.

Before each review the author refreshes the diff against the admitted commit, including new files, and gives the reviewer the paths to the diff and the original assignment. The reviewer reads both files and the relevant source. The author runs any product checks the reviewer requests.

OpenCode runs reviews in the background. The author waits for all results before submitting `fixed`.
For a fix with delegated reviews, the worker checks delivery in the original OpenCode session.
An extra question sent to a busy reviewer shares the pending result. A new request after delivery starts another round.
If the session confirms one failed reviewer call and no results are pending, the worker resumes the author once
to request a fresh review of the current patch. This also applies when the author reports `blocked` or ends the first turn
without submitting a result. A maintainer question still stops the run. The author must receive the new result and process it before submitting.
A missing, late, or failed replacement review blocks publication. The warnings in `result/report.json`
identify the failed call and distinguish a tool error from a reviewer session error.
Use the author step's `provider-requests.json` to check for failed requests. The artifact excludes the private
session history. The worker checks delivery and timing. The author decides how to address each finding.

During **Run the author and reviewer**, the job logs the latest OpenCode event once a minute, with its UTC timestamp. A repeated timestamp means the worker has received no newer event. The log shows recognized tool names, including `shell`, `patch`, and `subagent`. A completed `subagent` call can mean the reviewer has just started. The log limits details to tracked file paths and recognized command names.

OpenCode can report a foreground shell command only after it finishes. While the command runs, the log can still show `step_start`. For background commands, `running` means OpenCode started the job. A `background_wait` event lists the jobs OpenCode is waiting for. The next turn can start without an exit code for each job.

The hosted author submits its decision through a local socket before returning its Markdown report. A verified fix uses `fixed`, a maintainer decision uses `needs-human` with a question, and a blocked check uses `blocked` with a reason. If OpenCode exits successfully without submitting a decision and no review needs recovery, the worker asks once in the same session for the result based on existing evidence.
If an interactive form interrupts the engineering author (`unanswered-form`), the worker discards any submission from that turn and resumes the original session once. The author finishes pending checks and submits a fresh result, including any unresolved maintainer question.
The worker reports a blocker in the issue if the form recurs, the session is unavailable, or the second turn ends without a decision. If OpenCode fails during recovery, check the provider error category or exit status in the issue and inspect `runtime-failure.json` in the author evidence.
The report preserves the author responses and describes why the worker stopped.

For a completed or failed author session, download `agent-hosted-evidence-<run-id>-<run-attempt>`.
Each author step has a `provider-requests.json` timeline.
Requests appear in start order, with UTC timestamps, duration, observed reasoning effort, upstream HTTP status, stream outcome, and token counts and cost when available.
The role follows OpenCode session headers: the root session is the author, its delegated session is the reviewer, and a request without a recognizable session has an unknown role.
Count overlapping intervals once when measuring elapsed time.
The root `provider-usage.json` holds the billed totals across unique generations from both turns when the author continues.

If OpenCode exits with an error, open `runtime-failure.json` in the failed author step under `result/` in the same artifact. It records the exit code and recognized diagnostics from the captured output, including the terminal event's timestamp, HTTP status and retry delay when present. An unrecognized cause is reported as unknown.

If a failed worker left changes within the admitted scope, download `agent-hosted-recovery-<run-id>-<run-attempt>`.
The recovery step logs the count of changed paths excluded by the scope policy.
The artifact's `candidate.patch` starts with a `Base-Commit` line.
To inspect the work, use a clean checkout at that exact commit, then run `git apply --check --index /path/to/candidate.patch` and `git apply --index /path/to/candidate.patch`.
The diagnostic patch is separate from the artifact authorized for publication. Publication requires a `fixed` submission and a successful exit from the final author turn.

For a new PR, the worker checks the title and section lengths before accepting the draft. The author can correct a rejected draft in the same turn. Use a scoped `fix` title of up to 95 characters and up to 2,000 characters per section. **Breaking changes** comes first when an upgrade requires action. **User-visible changes** follows **What** when callers can observe a change.

The PR draws its verification steps and observed results from the sealed author report. **How to verify** ends with the end-to-end decision. It names the regression test and target when the run needs that coverage, or explains why the change needs no end-to-end case. If an older or incomplete report lacks the decision, the PR description says so and links to the worker evidence. A publication retry keeps edits to an existing PR description.

## Request changes in the same PR

Submit a **Request changes** review on the current engineering PR head to ask the fixer to address it. The coordinator reads the submitted review and its inline comments from GitHub. It checks the reviewer's current write access and the live `AGENT_ALLOWED_ACTORS` list. Ordinary review comments remain available for discussion.

For automatic revisions, the receipt stores the accepted review IDs and CI failure keys. The worker reads the feedback from GitHub and checks it against the digest recorded at admission. This lets one revision carry reviews whose combined text exceeds the size of a GitHub comment. The worker includes up to 4,096 bytes from each review message and marks truncated excerpts.

To select individual comments yourself, leave a new top-level comment on the published engineering PR. Copy a link to each review comment, submitted review, or PR conversation comment that the author should address. For example:

```text
/agent revise #discussion_r123456 #issuecomment-234567
Keep the existing behavior for a chain opened directly from a link.
```

Select up to five feedback messages from that PR. A link to a submitted review includes its summary and inline comments. Link individual comments to request a smaller batch. Put any extra instruction on the next line. The operator needs repository write access and a place in `AGENT_ALLOWED_ACTORS`. Keep the source issue open and labeled `ready-for-agent`.

Manual and automatic revisions check for a Maven cache matching the default branch's POM files. An exact match proceeds directly to the worker. On a miss, the admission job dispatches **QIP agent control** once and links the cache run in its summary. The cache job verifies the active revision receipt, checks out the default-branch commit recorded at admission, builds the four Java services and saves their Maven repository.

The builder can reuse dependencies from an older cache. After saving, it looks up the exact key to confirm that the cache is available. The revision worker requires an exact match.

After recovery, the original run rereads repository settings and checks the request and PR head before starting work. A failed warm, changed head, closed PR or withdrawn authorization stops the revision before model use. Cancelling the parent also stops it from starting the author. A cache job already building dependencies can finish independently.

An allowed operator can still select `prewarm-revision-cache` on the default branch to prepare the cache manually. A private dependency introduced only in the candidate PR must be made available to the revision separately.

The receipt identifies the run and the PR head that the author will work from. Check the resulting commit
and its evidence before resolving review threads. If someone pushes a change while the author works, review
the new head before requesting another attempt. The branch update requires the expected head and rechecks
that the PR is open immediately before pushing. GitHub handles the branch update and PR closure separately.
If the publication job fails temporarily, the operator who posted the command can rerun the failed publisher
job to reuse the first worker artifact. The maintainer reviews the PR and decides when to merge it.

## Read CI and the final outcome

**QIP agent CI observation** records checks in the Actions summary and JSON artifact. The coordinator receives eligible PR numbers directly from this observation. See the PR Checks tab for pending and passing checks on the current head and test merge.
Check the SHA in the report when a new commit arrives. You can set `AGENT_CI_REQUIRED_CHECKS` to a list of expected job or status names, one per line, to supplement the branch rules available to Actions. If a branch rule requires an entire workflow, list its required job names in this variable.

The observer runs on PR changes and CI completions. A daily scan and manual dispatch can refresh the report if an event was missed. Reading checks uses no model calls.

With `AGENT_ENABLED=true` and `AGENT_MODE=hosted`, automatic follow-up applies to eligible open engineering PRs, including drafts already in the daily scan. To inspect the decision locally, run `go run ./cmd/agent-follow --preview` from `tools/autonomous-fixer` with the same repository, default ref, tokens, and `INPUT_PULL_REQUEST` as the follow job.

The coordinator waits for the required checks and includes failures from optional checks that have finished. If the branch has no required checks, it waits for all reported checks. When the same check runs on both the PR head and the test merge, the coordinator uses its test merge result. Checks that run only on the head still count.

After dispatch, the worker checks the requested failures again before accepting a revision. Only diagnostics still present in completed failing jobs qualify for admission. The worker rechecks the accepted diagnostics before publication. An unrelated optional workflow may rerun in the meantime. Explicitly required checks must still finish.

The engineering author receives the job link and diagnostic evidence for each identifiable test, build, or lint failure. When review feedback and CI failures arrive together, the author handles both in one revision. If a check has failed while another required check is running, the coordinator defers a new review. Once the review is ten minutes old, the next workflow event, manual run, or daily scan can send it to the author while CI finishes.

A confirmed runner or service failure can trigger one retry of the failed jobs without calling a model. The coordinator leaves a note on the PR when a failure needs manual diagnosis or the same diagnostic returns after an automatic repair. If another test starts failing in that job, the author can address the new test in the same pass. For source errors, the comparison uses the reported file and location. Moving the error to a different line can trigger a new repair.

An author can submit `no-change` after reviewing and verifying the unchanged PR head. The revision comment links to the evidence and summarizes the checks. The branch stays untouched. An empty `fixed` submission cannot authorize a retry.

For CI feedback, the author must report two passing runs of the failing scenario. The coordinator can retry one job and its dependents when a single Playwright case timed out waiting for deployment state and every missing chain had no runtime state. An explicit deployment failure in the same assertion requires a maintainer check. The same job must still be failing on its first attempt. The automatic revision must cover that failure alone. A repeated failure needs a maintainer check even when a new failure also triggers a revision.

If the head changes during a revision, the coordinator asks the reviewer to confirm any outstanding feedback on the old head. The maintainer resolves review threads and decides when to merge.

The `record` job in **QIP agent CI observation** records both merged and closed-unmerged PRs. Its comment and Actions artifact identify the published candidate, the last PR head, and the merge commit when applicable. The report timestamps the CI observation because checks can finish or rerun after closure. The comparison uses each version's patch against its own base. Missing historical evidence produces an unknown result. A changed patch can include work by the author, a maintainer, or both. Use the commit and discussion history when attributing a change.

## What crosses jobs

The worker seals its run identity and author report. For a claimed fix it also packages the candidate's
regular-file edits relative to the authorized commit. The publisher verifies the recorded artifact identity
and digest, reconstructs the actual tree in a temporary index against the trusted base, checks every changed
path against the issue scope, and compares the tree returned by GitHub. It seeds a run-specific branch from
an existing base commit and fast-forwards it to the validated candidate. When only the fixer tooling or its
engineering workflows advanced, it can seed from the current tip and replay the same product edits. The PR
body records both commits. A repeated publication reads back the same branch and PR. An unrelated commit on
the default branch leaves the pinned candidate intact. If the default branch has been rewritten and no
longer contains the admitted base, the publisher stops.

The runner is ephemeral. A restart gets a fresh checkout and stand. The first
[fork run](https://github.com/AkhDmitrii/qubership-integration-platform/actions/runs/44315529424) exercised
the real stand, author and reviewers. OpenRouter billed $0.35611274 for 74 requests.
[Draft PR #2](https://github.com/AkhDmitrii/qubership-integration-platform/pull/2) used the original
candidate after an operator reconciled the missing completion notification and retried publication. A later
run on [issue #8](https://github.com/AkhDmitrii/qubership-integration-platform/issues/8) published
[draft PR #9](https://github.com/AkhDmitrii/qubership-integration-platform/pull/9). Keep label-to-PR
delivery in the smoke test when deploying a new controller version.

## GitHub result signatures

The result publication follows the [AI agent comment signature specification](https://github.com/Netcracker/qubership-ai-packages/blob/main/research/ai-autonomous-design/README.md#ai-agent-comment-signatures).
A completed fix reports its usage on the last line of the PR description. When an author stops for help, its issue result comment carries the footer. The state comment tracks control events. It does not repeat the PR's charges.
If an initial run or revision fails after OpenRouter serves the author model, its result comment includes a footer when the run's usage measurements are available.

Each footer identifies the main model and sums the available runtime measurements for the execution, including reviewer and retry requests. Cache reads have their own counter. Output includes reasoning. A missing value means the runtime could not establish a complete total. API-equivalent price estimates are not provider charges.

To inspect the footer before delivery or recover it from a downloaded evidence artifact:

```bash
go -C tools/autonomous-fixer run ./cmd/agent-signature /absolute/path/to/result
```

## Weekly report

The Monday **QIP agent CI observation** run at 04:23 UTC summarizes the previous Monday through Sunday in UTC.
It writes the report to the Actions summary and emails the recipients in `EMAIL_TO` on the first attempt.
The email step uses the same SMTP settings as the scheduled end-to-end run. An empty recipient list skips delivery.

To preview the report, run **QIP agent CI observation** with `weekly_report_preview` selected and leave the pull request field blank.
A preview skips PR observation and email delivery. A rerun also skips delivery.

The report counts engineering issues separately from attempts and lists PRs opened or merged during the week.
The triage table separates automatic runs on issue creation from manual runs. Each repeat counts separately.
A read without a classification attempt counts as skipped, including comparisons with a stale snapshot.
It distinguishes available documentation publication receipts from dry runs. Missing receipts leave the outcome unknown.
The email compares merged PRs, active runs, and pass rates with the preceding UTC week. Active runs exclude skipped events.
**Delivery checks** links completed workers whose issue still says `queued` or `working` for that run and attempt.
The report script fetches issue comments for runs started in the report week. The controller reads the supplied comments
and matches the active execution to the exact completed attempt, including earlier attempts of a rerun.
It suggests `/agent retry` when an issue edit left that execution on an older requirements version.
For other unprocessed completions, use `reconcile-run` with the linked run and attempt.
The report lists queue failures and stopped reassessments, including requests for human input.
A later publication receipt for that issue clears the warning. Receipts cover runs started in the report week,
even if an attempt finished later.
It compares job completion times, including reruns. Check the current project status before acting on these entries.
**Needs attention** lists up to ten open fixer PRs at report time, including drafts from earlier weeks.
A count for one issue or PR links directly to it. Group counts open the Actions summary, which lists the exact links.
The triage chart counts classification steps that started, including failures before an HTTP request.
For older triage jobs, the report reads the issue number from the runner log when available.
A failed manual documentation run counts as recovered only if a successful run in the same report later
published a no-change decision or a PR for that issue. A successful rerun of the same workflow also counts
when its publication follows the failed attempt. Each run contributes its latest conclusion to the pass rate.
Earlier failed attempts have separate links and do not increase the run count.
Reported costs cover engineering attempts with available usage data. Runner minutes sum job durations, so parallel jobs count separately.
