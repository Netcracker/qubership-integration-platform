# Documentation workflow

**QIP documentation agent** runs the documentation workflow on the default branch when `AGENT_DOCS_ENABLED` is `true`. The issue must be in **In doc review** on the configured project. The agent checks its merged implementation or, for a parent, duplicate, or issue closed as not planned, the relevant GitHub records described below.

Select **Run workflow**, enter the issue number, and choose an operation.

- Choose `prepare` to freeze the issue, source revision, and change packet for local model work. This operation reads GitHub only.
- Choose `run` to prepare the packet, run the documentation work, and validate a completed result. The publisher restores the exact candidate from the work artifact and checks it against the original preparation. With `apply` selected, it opens a documentation PR ready for review or records a no-change decision and completes the issue. If the work needs a decision, read the question in the run summary. Blocked verification fails the work job.
- Choose `reconcile` to inspect or recover a documentation publication. Reconciliation recovers the original plan from the publisher's GitHub state and validates the PR against it. Select `apply` to complete an eligible issue and move the project item to **Done**.

`apply` defaults to `false`. A new `run` dispatch starts a new plan and model run. To apply the exact result of a dry run, use the downloaded artifacts with the local publication command below.

Use `QIP agent control` with operation `check` to build and test the controller without model credentials. Its tests use fake adapters and local HTTP servers. The demo exercises dispatch, duplicate delivery, admission, stop, and stale completion. These checks do not establish that live workflow callbacks and publication work correctly.

## Repository setup

The publisher adds the `documentation` label to each new documentation PR. Set `AGENT_DOCS_REVIEWER` to request a review as well.

| Repository variable | Value |
| --- | --- |
| `AGENT_DOCS_REVIEWER` | Optional GitHub login to request a review from when the agent opens a documentation PR. The reviewer must have access to the repository. |
| `AGENT_DOCS_ENABLED` | Set to `true` to enable the workflow. |
| `AGENT_DOCS_PROJECT_NUMBER` | The number of the project linked to the issue. Defaults to `12`. |
| `AGENT_DOCS_PUBLISHER_LOGIN` | Publisher login for the single-PAT and GitHub App configurations. |
| `AGENT_ALLOWED_ACTORS` | Comma-separated GitHub logins allowed to run the workflow and publish. |
| `AGENT_DOCS_JEV_MODEL` | Optional classifier version for documentation, such as `typesafe/jev-1.16` (default). The issue triage workflow uses its own setting. |
| `AGENT_DOCS_MODEL` | OpenRouter model for the documentation author. Defaults to `openrouter/openai/gpt-6-luna`. |
| `AGENT_DOCS_EFFORT` | Reasoning effort for the documentation author. Defaults to `medium`. |

Set the `OPENROUTER_API_KEY` secret for `run`. Jev classifies the prepared packet and can complete an automatic no-change decision. Routes that need an author start one OpenCode 2.6.7 session through a loopback relay. In that session, the author assesses the issue, edits help when needed, and runs the documentation checks.

Choose one GitHub credential mode.

- **QIP organization account and project PAT.** Set `AGENT_USE_ORG_BOT=true` and
  `AGENT_ORG_BOT_LOGIN` to the GitHub login that owns `GH_ACCESS_TOKEN` (in QIP, `NetcrackerCLPLCI`).
  The fixer uses the organization secret `GH_ACCESS_TOKEN` to read repository variables, publish PRs and comments, and close issues.
  It uses `AGENT_DOCS_GITHUB_TOKEN` to find project items, read their status, and move them to
  **Done**. The project token needs access to the board and its linked issues. A classic PAT
  needs the `project` scope and its owner needs write access to the board. The same organization
  account can own both tokens.
  Before changing the publisher login, finish active documentation runs, reconcile interrupted
  publications, and merge or close outstanding documentation PRs under the previous identity.
  Follow the same procedure when switching back. Completed issues keep their original comments.
- **GitHub App.** Set variable `AGENT_DOCS_APP_ID` to the App ID and secret `AGENT_DOCS_APP_PRIVATE_KEY` to its private key. Install the App in the organization that owns the repository and project. Grant repository Contents, Issues, and Pull requests read and write, repository Variables read, and organization Projects read and write. Preparation and dry-run publication request a read-only token. Applied publication and reconciliation request write access. The App login must match `AGENT_DOCS_PUBLISHER_LOGIN`. If token creation fails, the job stops.
- **Personal access token.** Leave `AGENT_DOCS_APP_ID` unset. Set secret `AGENT_DOCS_GITHUB_TOKEN` to a dedicated token with access to repository variables and the write permissions needed to create branches and pull requests, post comments, close issues, and update the project. Its account must match `AGENT_DOCS_PUBLISHER_LOGIN`. If you also set `AGENT_DOCS_READ_TOKEN`, preparation and dry-run publication use that token for reads.

The publisher rereads the enable switch, actor allowlist, and publisher identity from GitHub before applying changes. The pinned App token action reads `INPUT_PERMISSION-VARIABLES` from its environment to request repository Variables read. Check that input when updating the action.

## Review documentation after a merge

When an operator merges an implementation PR into the default branch, **QIP documentation queue**
checks the issues that GitHub links to that PR for closure and the issues its commits explicitly
name in a subject or trailer such as `Refs #688`. It also reads closing references in the final
merge message. When you squash a PR, you can put each reference on its own line or write
`Fixes #688, fixes #689` on one line.
The queue checks that the issue belongs to this repository and the merged PR appears in its
verified implementation history. This check uses
the default branch workflow and never checks out the contributor's branch. Both the actor and
the user who starts a rerun must be in `AGENT_ALLOWED_ACTORS`.

The queue checks the project again after 15 seconds if an issue has not reached **In doc review**.
If a card enters review later, run `/agent docs` on the issue. The queue has no periodic scan.
Merging an agent documentation PR completes its existing review without starting a new one.

## Process the documentation queue manually

Run **QIP documentation queue** from the default branch to preview the configured project.
Leave **Apply** clear. The job lists eligible issues and records each skip reason in
`docs-discovery-*`. A preview stops before model work. Select **Apply** to process the first
`batch_size` eligible issues (1 to 10, default 2). The batch size applies only to manual runs.

Manual runs, commands, and the queue check implementation links before starting model work. An issue mention in a PR
that changes only agent instructions, skills, or their configuration does not establish a product implementation.
A closing link or a verified issue-specific commit establishes the implementation. If GitHub records
a commit as the closer, the queue checks its associated PRs. Exactly one merged PR in this repository
must have that commit as its merge SHA on `main`.

The queue checks both the PR links and the final merge message for other issues the PR closes.
For a shared PR, it uses the original commits that explicitly name the issue under review when
it can verify them. A reference in the merge message alone cannot identify an individual change.

If another merged PR changes product files and mentions the issue, the author can inspect it in the same session. This requires a confirmed implementation,
an explicit issue reference in each additional PR's title or description, and a complete list of changed files.
The author receives the text around the mention in the description or, if it appears only in the title, the title excerpt.
The controller pins the merge commits, skips Jev, and supplies a separate diff for each additional PR.
Each diff lists all changed paths and omits the contents of `package-lock.json`. If only lockfiles changed,
the author still receives the file list and the reason for the omission.
The author checks whether the extra changes affect the original issue. If the evidence is inconclusive, the author asks for help.
Parent reviews and duplicate resolution still require verified relationships.

If the run stops before authoring, check the run summary for the closing relationship and the excerpt from the PR title or description.
A link from the GitHub timeline alone does not establish what a PR implemented.

The queue also skips active documentation runs and items outside **In doc review**. A past
mention in a merged help PR leaves the issue eligible. The queue processes selected issues one at a time. A
queue run claims the issue and its implementing changes after preparation. Manual and automatic runs
share a queue for each issue. Actions runs one applied publication job at a time across the repository.

The queue and manual `run` operations with **Apply** enabled read the latest `main` revision from
GitHub after installing the tools, just before model work. If the revision differs from the prepared
one, the workflow skips the model call and prepares the issue again. It retries once in the same run.
The same retry applies if the queue detects a stale revision while claiming the issue or if the publisher
rejects a stale assessment before saving publication state. Dry runs, `prepare`, and `reconcile` skip this retry.

The second assessment uses fresh source and help. It stops if someone reopens a closed issue,
moves it out of **In doc review**, or changes its requirements, project item, linked implementation,
or related reviews (including child issues and the original issue of a duplicate).
If the issue no longer qualifies, the manual retry fails and the run summary explains why.
The queue reports the stop in its progress comment when it has one.
Look for artifacts ending in `-refresh`. If both assessments called a model, the final signature
includes both attempts and omits totals for incomplete measurements.

If the revision changes again, inspect the run before starting a new assessment.
For a queue run, **Re-run failed jobs** keeps the original claim and links the result to the latest attempt.
The queue updates the original progress comment if it created one. If the first claim failed before
the queue posted a comment, check the run summary.

The progress comment links to the run. The publisher edits that comment when it has a decision. If work or
publication stops, a final job updates the same comment with the reason and recovery instructions. If GitHub
cancels that job too, the original run link remains available.

Before calling a model, the queue checks for an open agent documentation PR on another issue
with the same implementing PR, merge commit, and commit scope. It checks again during preparation
so a PR opened earlier in the batch can hold the next issue. Once the publisher records the PR
number, the hold applies even if the review request fails. The queue skips unverified records.
If GitHub fails to return the PR or its comments, the check stops. Retry after access recovers.
Separate sets of commits in a shared PR remain eligible. For each `shared-implementation-pr` skip,
the queue summary links the issue and the blocking PRs. After those PRs merge or close, run the queue again
or post `/agent docs` on the issue. The hold does not schedule another run.

When an open documentation PR shares an implementing PR and changes a page in the candidate, publication waits.
The run summary links to the blocking PRs, including in preview mode. After those PRs merge or close, the queue can
assess the issue again against the current default branch. For a manual run, start a fresh assessment with
`operation=run`. If publication already has a saved record, use **Re-run failed jobs** after the blocking PRs close.
If the publisher reports a stale assessment, reconcile any saved publication before starting a fresh assessment.

The queue checks every attempt from the original claim onward. If none started documentation work or publication, a later queue run can try again. Once either
step starts, the queue skips the same issue and implementing changes on later runs unless publication waits for an
overlapping documentation PR. This also applies to duplicate and not-planned issues that go straight to publication.
Use the manual `run` operation to retry after inspecting the queue run. If a publication is still open, use
`reconcile` to finish or recover it before starting a new assessment.

### Review parents, children, and duplicates

A child can enter documentation review while its parent is still open. When a commit explicitly names
the issue and belongs to a merged PR, the agent can assess that commit in the context of current help.
This lets separate issues share an implementation PR.

A parent waits for each child's documentation result. The run lists the children awaiting review and
any known open documentation PRs. After the child reviews finish, the author checks whether the parent
still needs guidance, such as a workflow spanning multiple children. The agent verifies the child's completed publication or a merged documentation PR that explicitly
closes the child. It also checks that the issue is closed and its project card is **Done**.
A manual review includes verified implementation PRs from descendants. For a descendant that needed no help change, the manual PR must include the revision where the agent checked that decision. The parent stays in review if the manual review has no linked documentation change or the child’s title or description changed after the documentation PR merged.

For a parent, the author receives the full child results. The publication comment stores a digest so the agent can verify those results again without copying every child’s explanation into the parent issue.

For a closed duplicate, the agent checks GitHub's canonical issue and its completed documentation
result. The same title and description checks apply to a manual PR for the canonical issue. If confirmed, it records the link on the duplicate and completes that card. A closed issue
marked **Not planned** can also complete when there is no conflicting implementation evidence.
These two decisions use GitHub records and require no model call. Missing or conflicting evidence
appears in the run summary and in the reply to an authorized command.

### Request documentation from an issue

Post exactly `/agent docs` as a new comment on the issue. The command requires `AGENT_DOCS_ENABLED` and an allowlisted actor. Use it on an issue in **In doc review**, including an issue that is already closed. The command processes only that issue.

The command checks the named issue directly, including parents and duplicates. It shares the queue's concurrency and duplicate checks. Automatic review also requires the triggering PR in the verified implementation history. An ineligible or duplicate request gets an English reply that links to its workflow run and identifies any blocking issue or PR, including one linked after the initial check. The queue ignores edited comments, pull request comments, and requests from actors outside the allowlist.

## Model execution and evidence

Keep Codex subscription authentication on your local machine. Hosted work uses the separately billed OpenRouter key. The work job uses a read-only workflow token for checkout and artifact download. The work job receives no publication credentials. The queue, publisher, reconciler, and stop notification use the configured GitHub credentials for their own operations.

The hosted runner installs `marked` and `@ant-design/icons-svg` from the repository lockfile and pins
`markdownlint-cli` outside the candidate checkout. To verify an Ant Design icon, follow its mapping in
`ui/src/icons/IconDefinitions.tsx` and compare the SVG with the copy in
`../node_modules/@ant-design/icons-svg/inline-svg/` relative to the candidate root. The author runs
`markdownlint --config .github/linters/.markdownlint.json` with the paths of the edited Markdown files.

When a PR exceeds the diff budget, the author sees matching commit subjects such as
`fix(ui): #123 handle a stale approval` in the task. The queue reads the original commits even after a squash merge.
These clues help locate the issue in a shared PR. They do not change the scope or the input to Jev.
The author checks the main scenario against the current code and identifies the passage that covers it.
If the same status can lead to different actions, the author checks which condition takes precedence
before describing the result.

Before returning `already_covered`, the author checks choices, defaults, and exceptions that
affect the reader's next step. For each scenario, the author quotes the existing help passage
and cites its path and line in the claim. An example with an explicit choice does not explain
what happens if the reader omits it. The author can still use `no_explanation_needed` for a
self-explanatory control.

The author edits existing help pages. If a hosted run adds a Markdown page, it stops with
`needs-human` before handing off a patch. Decide where the guidance belongs before retrying.
The author checks the shipped workflow, finishes the wording, and runs all required checks on the final text.
After a correction, it repeats the affected checks. Direct API instructions belong in the change only
when callers need different inputs, interpretation, or recovery steps.

When a change affects stored data, the author checks new and existing records separately, including migration and recovery steps.
For each new claim and UI label, the author must cite the source or test that supports it. Review these details in the PR.
A successful index build only confirms that the help can be indexed.

The author uses `DOCS_SCRATCH` for generated indices and temporary files. To run the local documentation
fetch against the edited checkout, the author runs `(cd "$DOCS_SCRATCH" && node "$DOCS_FETCH")` and inspects
`$DOCS_SCRATCH/public/doc`. Only the verification records belong in `DOCS_EVIDENCE`.

If a cited path has the wrong absolute prefix, the controller first looks for the exact path within the current
stage. It resolves a relative path from the stage's evidence directory and accepts a bare filename only when it has
one match. These local corrections require no model call. The controller checks each cited file and rejects paths
that resolve outside the evidence directory. If a repair needs another model turn, the controller also verifies
that the entire evidence directory and the candidate stay unchanged.

A queue run builds `docs-agent` once from the trusted workflow commit. Later jobs in that run download the binary by artifact ID. A standalone run builds its own binary during preparation.

- `docs-prepared-*` contains the frozen plan and, for model work, the context packet. `docs-prepare-log-*` contains the preparation log.
- `docs-result-*` contains the completed result, the candidate files, the evidence bound to the completion receipt, and the feedback record. Runtime homes, authentication files, and transcripts stay on the work runner.
- `docs-work-diagnostics-*` records the status, route, observed stages, and reported usage when available. The controller records the route and its reason before creating the worktree. The work job summary explains whether Jev recommended the route or the controller selected it, lists the models used, and shows the outcome and reported costs. For a failed or unresolved work job, inspect the stop reason and next step. A request for human input also includes the question and what the author needs to proceed.
- `docs-publish-*` and `docs-reconcile-*` contain publication and reconciliation logs. Applied publication also records its GitHub operations in a journal.

If publication stops, the issue comment identifies the failed operation and links to the attempt that failed. For an issue close, check the issue state and repository permissions. For a move to **Done**, check the project item and project permissions. Reconciliation reads both states before repeating a write.

Keep the workflow artifacts until publication finishes. For a transient publication error, use **Re-run failed jobs** in the same run to reuse the verified result. If the publisher reports a stale assessment or changed issue relationships, follow the recovery instructions in the issue comment. When GitHub confirms that the old plan has no outstanding writes, the publisher can mark it **superseded**. A fresh assessment then uses the current default branch.

## Local operation and feedback

`docs-agent prepare` reads the issue, its project status, and merged implementing PRs. A PR that closes
the issue can qualify even when it changes only tests. Preparation uses strong closing relationships to
select implementations and identifies additional PRs for the author to inspect. The command accepts
an already-closed issue in documentation review. Preparation requires the original PR head SHA and a positive commit count
for both primary and additional PRs. An ordinary merge identifies the head by its second parent. For squash, rebase, and nested
merges, preparation checks the commit count against Git history and verifies the landed changes. If preparation cannot identify the implementing range, it stops before calling Jev.
If the range is known but the enclosing merge rewrote or reverted a nested change, preparation saves the packet for assessment. If a supplementary file exceeds the entire source budget, the agent skips its contents and records its path as missing evidence. Smaller files can use the space. The agent builds the implementation diff independently from the merged PRs. The finalized plan binds the source revision, initial issue state, and exact evidence
packet. A reopened issue invalidates a plan prepared while it was closed.

`docs-agent work` uses the prepared packet. If issue or patch evidence is missing, the workflow skips Jev and
starts assessment. When only supplementary retrieval is incomplete, Jev can classify a verified diff of up to
128 KiB (131072 bytes) with a usable current help page or excerpt. The request includes the retrieval
limitations. A confident positive result can start a documentation draft. A confident negative result can close the issue when the only limitation is a missing source-to-help mapping.
With the full implementation diff and selected help pages available, a confident `internal_only` or `outside_help_scope` decision can also close the issue if the search reaches the 20-page limit for local links.
For changes confined to `tools/autonomous-fixer/` and its `agent-*` workflows, the same rule covers file count and remaining byte limits on automatically selected sources. Both cases allow missing source-to-help mappings. See [Jev routing](JEV.md) for the exact scope.
For other supplementary gaps, automatic closure requires every changed path to be one of the following: files under `.github/workflows/`,
`.github/release-drafter-config.yml`, or `scripts/build-bom.sh`. Completed output includes an immutable feedback
record. A result that still needs an owner decision is preserved as an unresolved run and cannot publish
completion.

### When main advances during a run

The publisher compares the original revision with the new head. It stops if the history diverged
or the comparison has 300 or more files. It also checks the issue, project status, and implementation
links again. If someone has already moved the card to **Done**, both preview and publication
stop for a new assessment. You can still reconcile an earlier publication.

Before creating the branch or opening the PR, the publisher checks that main still points to the
head it just reviewed. If main advances again, the publisher stops at that check. It may already
have updated the progress comment and created Git objects for the proposed commit.

A verified patch can go to human review on its original commit parent after independent changes to
the fixer, its workflows, an existing UI component in a subdirectory of `ui/src/components/`,
or another Markdown page under `help/docs`. An edit directly under `ui/src/components/` always
requires a fresh assessment.
The publisher also accepts new or modified Java tests under `src/test/java` that end in `Test.java`
and UI component tests that end in `.test.tsx`. A reference to the file, the tested class or the UI
component in the review inputs blocks publication. Class and component names must match a whole
identifier. For example, `DeploymentStatusTag` alone does not count as a reference to `StatusTag`.
Changes within a cited UI component directory also require a fresh assessment.

For help pages, the publisher checks relative links on added and removed lines in both diffs,
including links on a page the candidate deletes. A link between the two pages on one of those
lines requires a fresh assessment. Links on unchanged lines do not count. A missing page diff,
a new or removed page on main, or an asset change on main also requires a fresh assessment.
The publisher cannot track every file the author read in the shell. Review the patch against
the current product before merging.

A no-change decision normally requires the original revision. The publisher can move an already
closed issue to **Done** after independent UI component or test changes if the decision was
`outside_help_scope` and the implementation and selected sources cover only the fixer and its workflows.
Changes to help or the fixer still stop that completion. Parent assessments and reviews with
supplemental PRs always require the original revision.

For a local publication with the organization account, load both credentials into your shell
from your secret store. The CLI reads the repository token from `GITHUB_TOKEN` and the project
PAT from `AGENT_PROJECT_TOKEN`. The following command previews a restored candidate. Set
`PUBLISHER_LOGIN` to the repository's `AGENT_ORG_BOT_LOGIN` and use absolute artifact paths.

```bash
AGENT_USE_ORG_BOT=true GITHUB_TOKEN="$GH_ACCESS_TOKEN" AGENT_PROJECT_TOKEN="$AGENT_DOCS_GITHUB_TOKEN" \
  docs-agent publish --prepared "$PREPARED" --run "$RUN" --source "$CANDIDATE" --actor "$PUBLISHER_LOGIN"
```

To publish a downloaded result locally, check out the plan's base commit and run
`docs-agent restore --prepared ... --run ... --source ... --workspace ...` to restore the candidate into a
new worktree. Pass that worktree as `--source` to
`docs-agent publish --prepared ... --run ... --source ... --actor ... --apply`. For a hosted artifact,
`--run` points to its `work/` directory. Omit `--apply` to validate the local publication without writes.
For local `--apply`, the repository token's login must match both `--actor` and the configured
publisher, and that login must be in `AGENT_ALLOWED_ACTORS`. In QIP, an allowed maintainer
can run the documentation workflow in Actions with **Apply** selected. The workflow checks the
maintainer's permission and publishes with the configured account.

Human reviewers can append documentation-only corrections to the published branch. The gate and merge reconciliation check ancestry and the complete PR file list, including rename origins. The original candidate identity remains recorded, with the later merge head marked separately; added commits are an observation, not automatically a classifier error. A rewritten unrelated head or a product-code change needs separate validation.

When a publisher-owned documentation PR merges into the default branch, **QIP documentation queue** checks the merge and the publisher's canonical issue comment before completing the issue. A reviewer with merge permission can finish an authorized publication. The actor allowlist still governs manual operations. The merge jobs use default-branch code and no model credentials. If the merge workflow stops before its jobs start, dispatch **QIP documentation agent** for the original issue with `operation=reconcile` and `apply=true`. Reconciliation verifies the merged PR before moving the card.

If another open documentation PR links to the issue through a closing reference, the agent waits before closing the issue or moving its card to **Done**. After that PR closes, run `reconcile` for the original issue to resume. The workflow updates the issue and its project item once. If a merge check fails, inspect the `route` and `reconcile` job logs. After resolving the failure, use the manual `reconcile` operation in **QIP documentation agent**.

`docs-feedback import --run <completed-directory> --output <new-record.json>` validates a completed archive. `docs-feedback adjudicate` adds an explicit later judgment with actor, basis and evidence. `summary` separates independent observations of one dataset case from corrections to the same observation. Human and model judgments remain separate. Records use the current `docs-feedback-v2` schema and never overwrite earlier exports. Standalone downloaded archives can be validated after controlled path relocation; relocated resume chains need their original evidence layout.

The workflow keeps proposed results and GitHub observations in Actions artifacts. Use audit judgments from `docs-feedback` to assess individual classifier decisions.
