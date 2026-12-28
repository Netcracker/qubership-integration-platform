# Engineering task routing with Jev

## Pre-ready issue advice

Set the repository variable `AGENT_PRE_READY_ON_OPEN` to `true` to run **QIP issue triage** when an issue opens. Automatic triage waits until the issue is five minutes old, then skips issues with an open pull request that closes them. A plain mention in a PR does not count. The workflow checks again before posting the recommendation. Manual runs bypass the delay and the closing PR check. The workflow reads the issue from GitHub and uses code from the default branch.

To avoid holding a runner during the grace period, set a five-minute wait timer on the `qip-triage-delay` GitHub environment.
Leave its approval rules empty and allow the default branch. The wait job creates no deployment.
If the timer is missing or shorter than five minutes, the job waits on the runner for the remaining time.
A manual triage skips the wait job.

Set `AGENT_ALLOWED_ACTORS` to a comma-separated list of GitHub logins to enable manual triage. The workflow checks both the original operator and the user requesting a rerun against that list.

To triage an existing issue, open **Actions → QIP issue triage → Run workflow** on the default branch. Enter the issue number, leave the snapshot empty, and keep the decision set to `skip`. The `skip` setting turns off only the comparison with an engineer. Jev still classifies eligible issues and updates the same signed comment as automatic triage.

The optional repository variable `AGENT_TRIAGE_JEV_MODEL` selects the classifier for incoming issues.
It defaults to `typesafe/jev-1.16`. Use an explicit version. To change only documentation review,
set [`AGENT_DOCS_JEV_MODEL`](DOCS-GITHUB.md#repository-setup).
For a local replay, `jev-task` uses the nonempty `AGENT_TRIAGE_JEV_MODEL` environment variable first,
then `pre_ready_model` from the saved packet, then the default.

Policy `engineering-advice-v3` requires a checkable result for `ready`. A short title can suffice
when it names a specific action and outcome. Jev should recommend diagnosis when an engineer can
resolve an unknown locally, or ask for information when work depends on a decision or inaccessible evidence.
The controller requires a probability of at least 0.75 for `ready` and 0.70 for other choices.
Each choice must lead the next option by at least 0.30. When `ready` has that lead but falls below 0.75,
the comment asks an engineer to confirm. The recorded decision remains `uncertain`.
A limited packet, an empty redacted issue, or an issue or access description over the input limit
also yields `uncertain`, without that hint. A `request_info` recommendation needs a specific category
of missing information that meets both thresholds. A recommendation never assigns the issue.

## Compare Jev with an engineer

For a blind comparison, provide both the snapshot and your decision. The workflow rejects a partial assessment before contacting Jev.

1. From a checkout of the default branch, capture the issue and prepare the same excerpt that Jev receives. The command prints the snapshot hash followed by the text to assess. It uses GitHub CLI credentials and requires no OpenRouter key.

   ```bash
   repo='<owner>/<repository>'
   issue='<issue-number>'
   snapshot_dir=$(mktemp -d)
   gh api "repos/$repo/issues/$issue" > "$snapshot_dir/issue.json"
   GITHUB_REPOSITORY="$repo" ISSUE_NUMBER="$issue" \
     python3 tools/autonomous-fixer/scripts/pre_ready.py prepare "$snapshot_dir"
   go -C tools/autonomous-fixer run ./cmd/jev-task \
     --packet "$snapshot_dir/packet.json" --output "$snapshot_dir/request"
   GITHUB_REPOSITORY="$repo" ISSUE_NUMBER="$issue" \
     python3 tools/autonomous-fixer/scripts/pre_ready.py snapshot "$snapshot_dir"
   jq -r '.state | .issue_at_intake, .known_access_and_scope, (.repository_facts // empty)' "$snapshot_dir/snapshot.json"
   ```

   The snapshot lists VS Code command titles for issues about extension commands. It also lists catalog setting names and element schema keys found in the checkout. Jev receives a bounded excerpt of these repository facts separately from any known access and scope. Command titles can differ from menu labels.

2. Assess the printed excerpt before looking at a Jev recommendation for the issue. Keep the local capture private. Check that the excerpt can be stored as a repository artifact before dispatching.
3. Select **QIP issue triage** in GitHub Actions on the default branch. Enter the issue number, the printed SHA-256 hash, and your assessment. If the snapshot differs from the one the workflow prepares, capture and assess the issue again.

Automatic runs, manual runs without an assessment, and matching comparisons use the repository secret `OPENROUTER_API_KEY` to classify eligible issues. Pull requests, closed issues, and issues labeled `ready-for-agent` are ineligible. A rerun can incur another charge.

After classification, the workflow creates or updates one signed recommendation on the issue and links to the run. Both automatic and manual runs use the same comment. If the snapshot hash differs, the title or description changes, or the issue becomes ineligible during triage, the workflow records the reason in the Actions summary and leaves the issue comment untouched. Engineers decide whether to assign work or ask for more information.

Read the run summary or download the `pre-ready-triage` artifact. It includes the recommendation, the snapshot time and hash, unread comment count, policy version, provider request ID and cost when available, and classification time. A comparison skips the provider call when the supplied snapshot hash differs. A matching comparison archives the bounded, redacted excerpt in `reviewed-snapshot.json`. Runs without an assessment upload only the summary.

To evaluate pre-ready triage, sample consecutive eligible issues. Use `agreement.json` from each comparison to track outcomes. Include only `agree` and `disagree` in the agreement rate. Keep abstentions, changed snapshots, and failed calls in the sample with their recorded statuses. Count each assessed snapshot once across reruns. After the engineer assigns a task, check whether the author actually needed the predicted information. Track useful early questions and ready issues that the recommendation would have delayed. Inspect comments and attachments before acting on a recommendation.

To classify an issue outside Actions, save its title, body, and any access facts available at intake. Run the check before adding `ready-for-agent`. Leave later comments, fixes, labels, and expected classification out of the packet.

```bash
gh issue view <issue> --json number,title,body > issue-at-intake.json
jq '{task_id: (.number | tostring), phase: "pre-ready", task: (.title + "\n\n" + (.body // ""))}' \
  issue-at-intake.json > pre-ready.json
go -C tools/autonomous-fixer run ./cmd/jev-task \
  --packet /absolute/path/pre-ready.json \
  --output /absolute/path/new-output \
  --live --key-file /absolute/path/private-key-file
```

Use the packet's `context` field for known access and scope. Include issue text you have permission to send to OpenRouter. The request bounds the issue excerpt to 12000 bytes and the access excerpt to 2000 bytes. It redacts common credential patterns and local paths. The report recommends `ready`, `diagnose`, `request_info`, or `uncertain`. For `request_info` it also identifies a category of missing information. Review the issue before asking for the concrete fact or changing a label. The tool does not write to GitHub.

## Archived engineering experiments

Engineering runs ignore `engineering_triage`. Use the source revision recorded with an experiment to reproduce its routing decisions. The standalone command can still classify archived packets.

## Inspect a standalone recommendation

Create a packet with `task_id`, `phase`, and `task`. Supported phases are `intake`, `contract`, `review`, and `failure`. Contract routing needs a draft contract and known consumer hints. Review also requires `candidate_id` and `diff`; failure requires `failure.message`. Optional fields include context, contract, changed paths, consumer hints, mandatory reviews, diff coverage, limitations, and duplicate candidates. A failure can carry stage, process exit, process classification, sanitized log excerpts, and a structured question.

```bash
go -C tools/autonomous-fixer run ./cmd/jev-task \
  --packet /absolute/path/packet.json \
  --output /absolute/path/new-output
```

This writes the request without inference. Add `--live --key-file /absolute/path/private-key-file` for an explicit provider call. Use `--source /absolute/path/repository` to include a lookup of the committed source. Set `base_sha` to replay an archived issue against its recorded pre-fix revision; otherwise the command uses HEAD. Output directories must be new, so later trials preserve earlier evidence. Reference judgments belong in a separate evaluation manifest, never in the classifier packet.

Each report preserves the exact request, packet and request hashes, policy version, raw answers, selected recommendations, timing, and reported token usage and cost.
