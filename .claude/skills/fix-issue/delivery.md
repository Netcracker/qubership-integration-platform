# Optional delivery for a local fix

Perform only the steps the developer requested. Use the actual worktree branch in the
commands below. Use `english-developer-style` and Conventional Commits for commit messages.

Wrap every network call in `timeout`. A `gh issue comment` hung for seven minutes and an image
upload for 133 seconds; the run cannot tell a slow call from a dead one.

## Commit on request

Compare the current status with the one recorded before editing. Review the staged and
unstaged changes and inspect new files. If a file mixes the fix with someone else's work,
pause the commit and ask how to separate them. Git commits the full working copy of
each named file with `--only`.

Set the Bash array `paths` to the exact repository-relative files of the fix, including
deletions and both sides of renames. Use a nonempty list of files, never directories.
Set `new_paths` to the subset of new files. Leave unrelated staged changes in the index.

```bash
git -C "$WT" status --porcelain --untracked-files=all
if (( ${#new_paths[@]} )); then
  git --literal-pathspecs -C "$WT" add -N -- "${new_paths[@]}"
fi
git --literal-pathspecs -C "$WT" commit --only -m "fix(<module>): <symptom> (#<N>)" -- "${paths[@]}"
git -C "$WT" show --stat HEAD
git -C "$WT" status --porcelain --untracked-files=all
```

## Push on request

```bash
git -C "$WT" push -u origin fix/<N>-<slug>
git -C "$WT" ls-remote origin fix/<N>-<slug>   # compare with git -C "$WT" rev-parse HEAD
```

A push during a network fault returned success and moved nothing; the `ls-remote` is the check.

Before every push after the first, confirm the pull request is still open and read its
`mergeable_state`; `scripts/wait-checks.sh` reads it and fails on `dirty`. A maintainer
can merge the pull request mid-run, and a push then recreates the deleted branch, after which an
edit changes the merged pull request. On `dirty`, merge `origin/main`, re-run the criteria the
merge can reach, and push:

```bash
gh pr view <PR> -R Netcracker/qubership-integration-platform --json state --jq .state   # OPEN
gh api repos/{owner}/{repo}/pulls/<PR> --jq .mergeable_state   # dirty: merge main
git -C "$WT" fetch origin main && git -C "$WT" merge origin/main
```

`unknown` means GitHub has not computed it yet; ask again a few seconds later. `behind` does not
block the merge, because the `main` ruleset requires no up-to-date branch.

## Attach images

GitHub's attachment endpoint is undocumented, so treat a failure as expected: fall back to the
numbers and the reproduction script, and say in chat that images could not be attached.

```bash
RID=$(gh api repos/{owner}/{repo} --jq .id)
timeout 60 curl -sS -X POST -H "Authorization: Bearer $(gh auth token)" -H "Accept: application/json" \
  --data-binary "@before.png" \
  "https://uploads.github.com/user-attachments/assets?name=before.png&content_type=image/png&repository_id=$RID"
```

It returns `{"url": "https://github.com/user-attachments/assets/<uuid>"}` for a Markdown image
tag.

## Open the pull request

Follow `change-description-authoring` and `english-developer-style` for the title and
description. Name the affected screen or endpoint when relevant. Include before and
after evidence, verification steps and the end-to-end decision from `e2e-decision`.
Give the test target and command or explain why the change needs no end-to-end case.
Flag decisions for the reviewer, including changes to generated contracts, test
expectations or callers outside the issue.

```bash
gh pr create --base main --head fix/<N>-<slug> --title "<title>" --body-file "$TMP/body.md"   # --draft for a draft
```

To turn an open pull request into a draft, or back, go through GraphQL:

```bash
PR_ID=$(gh pr view <PR> --json id --jq .id)
gh api graphql -f id="$PR_ID" -f query='mutation($id:ID!){convertPullRequestToDraft(input:{pullRequestId:$id}){pullRequest{isDraft}}}'
gh api graphql -f id="$PR_ID" -f query='mutation($id:ID!){markPullRequestReadyForReview(input:{pullRequestId:$id}){pullRequest{isDraft}}}'
```

`Closes #<N>` goes in the body. `pr-linked-issue` reads GitHub's `closingIssuesReferences`,
which a keyword in a commit message never fills. Confirm:

```bash
gh api graphql -f query='query{repository(owner:"Netcracker",name:"qubership-integration-platform"){pullRequest(number:<PR>){closingIssuesReferences(first:1){totalCount}}}}'
```

## Edit the pull request: REST, not `gh pr edit`

`gh pr edit` is unreliable in this repository in every form. `--body-file` reports success and
changes nothing; `--add-label` and `--body` fail with a GraphQL error about Projects classic.
Go through REST from the start, and read back:

```bash
gh api -X PATCH repos/{owner}/{repo}/pulls/<PR> -F body=@"$TMP/body.md"
gh pr view <PR> --json body --jq '.body' | tail -3
```

## Read the checks correctly

`gh pr checks` lists the sub-checks a workflow reports and can miss a job that failed on its own:
it showed 23 green rows while `run-lint` was red. Green is the conclusion of every run on the
head commit, plus every external check such as SonarCloud. `scripts/wait-checks.sh` waits for
both and prints them; run it in the background and act on its exit code:

```bash
bash <this skill's directory>/scripts/wait-checks.sh <PR>   # 0: all green, 1: prints what failed
```

Write no waiter of your own. Hand-written ones exited early in about fifteen runs: a run in progress
has `"conclusion": ""`, and jq's `//` falls back only on null. For a failed job, apply the `ci-fix`
skill: it reads the job's log, routes the failure to its linter or build, and reproduces it.

### Sonar

Apply the `sonar-triage` skill for the project keys, the failed conditions, and the open issues;
read the issues even when the gate passed, because a reviewer reads them too. The conditions that
failed runs of this pipeline:

- `new_coverage` below 80, counted over lines and branches together: a run at 75% had no
  uncovered line, only an untested branch condition.
- `new_maintainability_rating`: cognitive complexity (S3776) of a method the fix grew.
- `new_reliability_rating`: a possible null dereference (S2259) on a real code path. Fix it; mark
  an issue a false positive only with the evidence that the path cannot occur.
- `new_security_rating`: old findings on lines the fix only moved, such as code wrapped in a `try`.
