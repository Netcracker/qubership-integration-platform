---
name: fix-issue
description: >-
  Use only when the user explicitly invokes $fix-issue or asks to run the fix-issue skill
  by name. Work through a GitHub issue with the developer in a local checkout.
  An issue number, URL or request to fix an issue autonomously does not invoke this skill.
---

# Fix an issue locally

Start only on an explicit request to run this skill, such as `$fix-issue 1234`.
If the user merely mentions the skill, discusses its instructions or asks for ordinary
issue work, follow the original request without running this procedure.

## Read the issue

Resolve the supplied number or URL to the issue number `<N>`. Ask for the issue if it is missing.
Any issue is eligible regardless of labels. Never add or remove labels as part of this
procedure. The GitHub controller handles admission to autonomous runs.

```bash
gh issue view <N> --json number,title,body,labels,state,comments
gh pr list --state open --search "<N>" --json number,title,body,headRefName,url
```

Read the discussion and inspect each attachment before defining the acceptance criteria.
If another PR or an active agent run already addresses the issue, show the developer
the overlap and agree how to proceed before starting duplicate work.

## Prepare the worktree

Use the developer's requested branch or worktree when supplied. Otherwise create a
separate worktree and leave the developer's checkout intact.

```bash
REPO=$(dirname "$(git rev-parse --path-format=absolute --git-common-dir)")   # the main checkout, from any worktree
git -C "$REPO" fetch origin main
WT="$HOME/qip-wt-<N>"                           # under $HOME: Docker cannot mount /tmp
git -C "$REPO" worktree add -b "fix/<N>-<slug>" "$WT" origin/main
TMP=$(mktemp -d)
```

For an existing checkout, set `$WT` to its root and create `$TMP` as above.
Before editing, record staged, unstaged and untracked paths with
`git -C "$WT" status --porcelain --untracked-files=all`. If a path you need already
has local changes, agree with the developer how to isolate the fix before editing it.
Run commands in `$WT`. Use `$TMP` for evidence outside the checkout. For a cluster
change, check the permissions described in [k8s.md](k8s.md) before making it.

## Implement and review

Follow [engineering.md](engineering.md) through verification and independent review.
Share the acceptance criteria and proposed approach with the developer. Ask about
material choices as they arise and continue with the answers.

## Hand off the result

Report the branch and worktree path in chat. Summarize the change, before and after
evidence, regression tests, review findings and any remaining decisions or checks.
Leave the worktree and changes available for the developer.

By default, finish locally. Commit, push or open a PR only when the developer requests
that step. For requested delivery, follow [delivery.md](delivery.md). Keep reports in
chat and leave issue comments, project status and agent labels alone.

## Maintaining this skill

APM-managed. Edit the source under `.apm/skills/fix-issue/`, run `apm install` to refresh the
mirrors under `.claude/` and `.agents/`, then `apm compile` for the `AGENTS.md` files. Add a rule
only with the run that motivated it, and put that story in the commit message, not here.
