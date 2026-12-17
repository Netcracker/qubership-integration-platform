# Engineering an issue fix

Use the task, worktree, environment and reporting channel supplied by the caller.
Read the applicable module instructions. Resolve companion paths relative to this file.
For controller runs, follow the assigned verification, review and reporting instructions.
Leave GitHub operations to the caller.

## Decisions and blockers

If a decision affects product behavior, describe the options, evidence and your recommendation.
Ask the developer in an interactive session. In an unattended run, report the question to the
controller. Continue independent checks while the decision is pending.

Pause before changing a migration on main, breaking an existing API caller, invalidating
existing schema documents or widening a failure. Explain which callers or data would be
affected. If you cannot reproduce the defect, identify a reachable product path or measure
a criterion, report what you tried and which evidence is missing. Keep unrelated findings
separate and distinguish reproduced defects from observations in the code.

## Gate 1: the contract, before any edit

Split the issue into numbered defects. For each, record where it lives, which module owns it,
and **how you will prove it fixed**. Write this down before the first edit: code written first
gets rationalized, and a falsifiable criterion cannot be.

- **Use the reporter's words, not your metric.** "Labels are too small" passed as "font-size is
  equal" while the reporter still saw it.
- **The criterion is the artifact.** For a visual defect, the before and after image; for an
  API defect, the response before and after; for compiled output (Camel XML, a Helm render, a
  bundle), its diff.
- **Measure targets; never infer them.** Write "must equal the edit state", not "must become
  14px".
- **Walk the whole interaction.** Every entry and exit, every caller of the endpoint, both
  themes.
- **Answer a thin issue with a precedent.** How the product already does the same thing,
  quoted in the contract.
- **Bring in the twins.** Grep for the same code in the other of `engine` and `micro-engine` and
  in sibling modules. A path with the same root cause that the product reaches joins the
  contract and is measured like the named one; a finding on another subject goes to the report.
- **Name the product path to the bad state** (`cip-working-agreements`); if you cannot find one,
  report the missing reproduction path.

### The shape of the fix

Name the layer and the form before writing code, and give the reasoning in the report. Every
question reviewers asked after a run was about the shape: why the backend and not the frontend,
what the new type is for, what the alternative was, whether the defect was worth fixing.

A fix proposed in the issue, earlier in the chat, or as a ready diff is one candidate shape,
judged here like your own. Fix where the fix is correct, across modules if the correct fix lives
in two places: a backend
flag with the UI that reads it beats a UI fan-out of N requests. Use the pattern the codebase
already has for the same need before inventing one. A new type, mapper, shared handler, or
shared configuration the contract does not require means more than one shape is defensible:
raise the choice with the caller.

Back the shape with the documentation of the library or platform it uses, or with common
practice, and cite it in the report. A setting meant for development, such as an alpha feature
flag or an experimental channel, does not go on a production path. A fix in shared code that has
run in production for years stays targeted, even where a deeper rewrite would be more correct:
the deeper rewrite goes to an issue of its own, with measurements against `main`.

## Gate 2: reproduce, beside a healthy peer

Reproduce the defect before editing and save the evidence. Use the smallest test that
shows it. For behavior that depends on the running product, use the assigned environment
or start the local stack as described in `stack.md`. Seed data through the product with a
unique run token. See `verification.md` for the checks in each module.

| Module | Reproduction | Healthy peer |
|---|---|---|
| ui | a case in `e2e/specs/ui/` (or Jest when jsdom shows it); scratch Playwright for screenshots in both themes | a neighboring control the issue does not name |
| runtime-catalog, sessions-management | request matrix before and after with `diff`; container log gated on level | the sibling endpoint on the same mapper |
| engine, micro-engine | compiled Camel XML from `deployments/update`, two variants in one chain; micro only on the cluster (`k8s.md`) | the element variant that works |
| integration-build-pipeline | a golden pair in `TemplateServiceTest`, then a new snapshot on the stack | an element whose template renders correctly |
| vscode-extension | real exports run through the code under test; Jest as reproduction | the protocol or shape that works |
| schemas | `ajv` against real documents from the catalog | a sibling schema |
| testing-service | the API on `:8095` before and after, then a Go test case | the sibling endpoint or entity type |
| infrastructure | throwaway container beside the stack, `helm template` before and after | the neighboring service |

**Look at the pixels.** `opacity`, `visibility`, and `color` read normal on an element
something else paints over; one screenshot of the control is the evidence. "Does not reproduce"
takes the same evidence as "reproduces": a picture or a response body, not a property.

Delete what you seeded when the run ends, and stop only what you started.

### When to use root-cause-fix

After reproduction and before editing, load [root-cause-fix](../../../.agents/skills/root-cause-fix/SKILL.md)
if any of these conditions holds. Apply the same decision to confirmed review findings
before correcting them.

- A previous fix addressed the same defect and it has returned.
- Several confirmed defects share a cause.
- Multiple modules repeat the same faulty decision.
- Both a targeted fix and a change to shared code could solve the problem.

For an isolated defect with a clear fix, proceed to gate 3.

Give the skill the numbered defects, known earlier fixes and the scope agreed with the
caller. Use [test-authoring](../../../.agents/skills/test-authoring/SKILL.md) for the test cases it requires.
Keep the record for each class with the run's evidence (locally in `$TMP`). Revisit the
proposed fix from gate 1 if the evidence points to a different owner. Raise decisions
through **Decisions and blockers** before expanding scope or changing working callers.
Continue through verification and review after the fix.

## Gate 3: fix

Change the least that satisfies the contract, in the shape gate 1 decided. Then walk the diff
and attach every line to a criterion number; remove a line that belongs to none. Parity ("the
sibling service has it"), analogy ("postgres sets the same value"), and foresight ("a future
caller might need it") never justify a line, configuration and test helpers included.

A defect pinned in the end-to-end suite is part of the fix: the `e2e-decision` instruction says
how to find the `test.fail()` case that pins it. Remove the annotation; the case passing becomes
your "after".

A generated file in the diff is a public contract change. `api-spec/openapi.yaml` in
`runtime-catalog`, `engine`, and `sessions-management` is rewritten by each module's
`OpenApiSpecGeneratorTest`, and the `ensure-openapi-spec` job fails when it is stale.
Tell the reviewer which generated contract changed and why.

## Gate 4: verify

Re-run every contract criterion, then the module's static checks from `verification.md`.
Use `maven-verifier` and `npm-verifier` where available.

- **A green suite is not evidence.** The UI suite runs in `jsdom` and passes identically before
  and after a visual fix. The suite guards against collateral damage; the criteria prove the fix.
- **A new test fails when the fix is reverted.** Run it on the unfixed code and check the
  failing assertion. Cover new lines and branches before the Sonar coverage check.
- **An existing test that turns red may have pinned the defect.** Run it on `origin/main` and with
  the defect restored. If it passes only with the bug, explain the changed expectation to
  the reviewer.

If the stack is busy, run beside it (`verification.md`) or wait. Report any criterion you
could not measure on the final code as unverified. Only claim a fix when all criteria pass.

## Gate 4.5: review

Fix confirmed findings within the agreed scope. Raise product decisions with the caller.

Spawn read-only reviewers on the green diff, one lens each: **correctness and regression risk**,
**simplification**, **conventions**. Three for a diff under about five files, more for larger
ones. Give each the issue, the contract, the diff, and the worktree path, and nothing of your
own reasoning, which they would only confirm.

Each result arrives as a notification. Wait for the whole round without touching the diff and
without polling; drafting the pull request body meanwhile is fine. Then sort the findings:

- **A reproduced regression** returns the run to gate 4.
- **A finding about the shape** (the codebase does this differently, a flag would replace N
  requests, a helper already exists) means gate 1 got the shape wrong. Go back to gate 1, or
  raise the choice with the caller. It is never a note for the reviewer.
- **A line that can go** goes, if every criterion stays green without it.
- **Anything else** is reproduced or dropped. Lenses produce confident, specific, wrong claims.

When lenses disagree, the contract and the measurement decide, not a majority.

After a correction, rerun affected checks and have the reviewer verify the changed lines.
Keep evidence for each criterion and report unresolved findings.
