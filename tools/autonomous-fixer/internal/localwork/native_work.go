package localwork

import (
	"context"
	"errors"
	"fmt"
	"path/filepath"
	"strconv"
	"strings"

	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/experimentruntime"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/workcontext"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/workcycle"
)

func (d *engineeringRun) nativeAuthorPrompt(evidence string) string {
	reviewer := d.Config.ReviewProfile
	reviewAssignment := fmt.Sprintf("Use Codex's native subagents for the review with model %s and %s reasoning effort.", reviewer.Model, reviewer.Effort)
	hostedVerification := ""
	completion := "End with one line: Outcome: fixed, Outcome: needs-human, or Outcome: blocked."
	if d.Config.Hosted {
		completion = "Submit the final result using the local socket instructions below."
		if d.Config.AssignmentKind.needsDraft() {
			completion += " Read change-description-authoring and english-developer-style before drafting the pull_request fields. Use plain text. In verification, include repeatable steps, results and any visual evidence. Prefix each command reproducible from the repository root with Command: on its own line. Keep runner paths, issue links and signatures out of the draft. The controller adds links and a signature."
		}
		reviewAssignment = "Use the native OpenCode " + experimentruntime.HostedOpenCodeReviewer + " subagent with its configured model and variant."
		hostedVerification = `The hosted stack is preprovisioned. Set E2E_PROVISION=auto for the first product check after changing a deployed backend or chart. Use the default E2E_PROVISION=never for subsequent checks.

Search the web only when the checkout lacks a public technical fact you need. Include the relevant version and official documentation domain when known. Check that the source covers the version in use. Never send issue text, source code, logs, or credentials in a search query. If search fails, use the checkout and direct documentation links.

This runner has no interactive operator. Monitor running checks until they finish. If you need a decision, submit the question and explain what you checked in your report. The controller supplies the reply command. Do not open an interactive input form.

For visible UI or VS Code webview changes, capture the affected control before and after the change in light and dark themes. Frame the control and the nearby label or state a reviewer needs to recognize it. Capture the element or its container with the same framing before and after. Use the whole viewport when the change affects the page layout. Check that the difference is legible with both images side by side at PR width. Save the PNGs directly in the suggested evidence directory as before-light.png, after-light.png, before-dark.png, and after-dark.png. Use synthetic data suitable for a public PR. Describe what each comparison shows.

When the reviewer chooses inputs for a base and candidate comparison, run the comparison yourself and give the reviewer the observed results and evidence.

These hosted rules take precedence over the engineering guide for the cases below.
- If the base reproduction and a healthy control fail at the same environment prerequisite, record both results as an environment failure. Retry the live check only when there is evidence that the prerequisite has recovered. Use a focused regression test or another check that exercises the affected behavior if available. State what this evidence establishes and report what the live run could not verify. Submit blocked if the environment still prevents verification of a required criterion.
- After review, run only checks tied to a finding, a change that invalidates earlier evidence, or an unverified acceptance criterion. Complete the required final verification and reuse earlier results that still apply. Finish when the evidence covers the current candidate and all review findings are resolved.
`
	}
	var requirements strings.Builder
	for _, criterion := range d.Request.RequiredCriteria {
		fmt.Fprintf(&requirements, "Required criterion: %s\n", criterion)
	}
	for _, consumer := range d.Request.RequiredConsumers {
		fmt.Fprintf(&requirements, "Required consumer: %s\n", consumer)
	}
	for _, pair := range d.Request.RequiredCoverage {
		fmt.Fprintf(&requirements, "Verify %s for %s.\n", pair.CriterionID, pair.Consumer)
	}
	for _, check := range d.Request.RequiredChecks {
		fmt.Fprintf(&requirements, "Required check: %s (scope: %s).\n", check.ID, check.Scope)
		for _, recipe := range d.Config.StaticChecks {
			if recipe.ID == check.ID && recipe.Scope == check.Scope && len(recipe.Command) != 0 {
				fmt.Fprintf(&requirements, "  Configured command (argv): %q, working directory: %q.\n", recipe.Command, recipe.CWD)
			}
		}
	}
	for _, scenario := range d.Request.VerificationScenarios {
		fmt.Fprintf(&requirements, "Scenario %s (%s, %s): %s\n", scenario.ID, scenario.CriterionID, scenario.Consumer, scenario.Description)
	}
	return fmt.Sprintf(`Follow the engineering guide at %s to complete the local assignment in %q. Read the applicable AGENTS.md files and the guide's companion files in this worktree.

Use the supplied task, worktree, and allocated product environment. Report any decision you need from the operator. Stop and report the evidence if a criterion still fails after two attempts or a blocking finding remains after a second review. %s Assign focused, read-only review questions. You own the patch, checks, and decisions on findings.

When a patch changes parsing, precedence, import behavior, or reference resolution, give the correctness reviewer this assignment:
Identify the existing behavior that callers rely on outside the reported case. Read the original implementation, including any library syntax it delegates to. As the reviewer, independently choose at least one supported input variant that the author's tests do not cover and a related input to compare it with. For example, try a default expression with the named value present and absent, or swap the order of two keys whose order should have no effect. Use cases relevant to the actual implementation.
For this comparison, run the same inputs on the base revision and the candidate through the affected entry point. Reuse recorded results when they cover both versions and inputs. Report the inputs and observed outputs or errors side by side. Trace any difference to a requested change or return it to the author as a regression. If the comparison cannot run, say what evidence is missing. This check applies only when the patch changes one of those behaviors.

%s
%s
Keep the patch in this worktree and save useful evidence under %q. This local run ends with a report. Do not commit, push, publish, write to GitHub, or remove the worktree.

Report what you changed, what you observed, and any unresolved blockers in ordinary prose. %s Use fixed only for a verified and reviewed patch.`, workcontext.EngineeringGuide, filepath.Join(d.Config.TaskDirectory, "task.md"), reviewAssignment, requirements.String(), hostedVerification, evidence, completion)
}

var errUnansweredForm = errors.New("OpenCode requested interactive input on an unattended runner")

const nativeFormRecoveryPrompt = "An interactive form interrupted the previous turn. The controller discarded any earlier submission. Check the status of any pending verification and finish any missing checks and review in this checkout. Use the original evidence directory. Submit a fresh result through the new socket below. If a maintainer decision is still pending, resubmit the question with needs-human. If you cannot complete verification, submit blocked with the reason. Do not open another form."

const nativeReviewRecoveryPrompt = "Refresh the diff and launch a fresh qip-reviewer for the failed assignment on the current candidate. Include the original task and any updates since the previous review. Wait for delivery, address findings, and verify any repairs before submitting a fresh result. Use the original evidence directory. If any blocker remains, including a failed replacement review, submit blocked."

const nativeAuthorContinuationPrompt = "Your previous turn ended without a submitted result. Use the existing observations to submit the result now. Do not edit files, rerun checks, or request another review. If the evidence is incomplete, submit the blocker or the question."

func configureNativeReviewers(command *experimentruntime.Command, reviewer experimentruntime.Profile) {
	for i := 0; i+1 < len(command.Args); i++ {
		if command.Args[i] == "--disable" && command.Args[i+1] == "multi_agent" {
			command.Args[i] = "--enable"
		}
	}
	last := len(command.Args) - 1
	command.Args = append(command.Args[:last],
		"--disable", "apps",
		"-c", "agents.default_subagent_model="+strconv.Quote(reviewer.Model),
		"-c", "agents.default_subagent_reasoning_effort="+strconv.Quote(reviewer.Effort), "-")
}

func normalizeAuthorOutcome(text string) string {
	trimmed := strings.TrimRight(text, " \t\r\n")
	start := strings.LastIndexByte(trimmed, '\n') + 1
	inner, bold := strings.CutPrefix(strings.TrimSpace(trimmed[start:]), "**")
	inner, closed := strings.CutSuffix(inner, "**")
	if bold && closed && authorReportedStatus(inner) != "author-reported" {
		return trimmed[:start] + inner
	}
	return text
}

func authorReportedStatus(text string) string {
	text = strings.TrimSpace(text)
	outcome := strings.TrimSpace(text[strings.LastIndexByte(text, '\n')+1:])
	switch strings.ToLower(outcome) {
	case "outcome: fixed":
		return "author-reported-fixed"
	case "outcome: needs-human":
		return "needs-human"
	case "outcome: blocked":
		return "blocked"
	default:
		return "author-reported"
	}
}

func (d *engineeringRun) runNative(ctx context.Context) (report workcycle.Report, err error) {
	report = workcycle.Report{Workflow: "fix-issue", Request: d.Request}
	defer func() {
		if err != nil {
			report.Status = "execution-failed"
			if ctx.Err() != nil {
				report.Status = "interrupted"
			}
			report.Error = err.Error()
		}
		if d.Config.Hosted {
			report.Error = sanitizeDiagnostic(report.Error)
			report.Request.Task = sanitizeDiagnostic(report.Request.Task)
		}
		if saveErr := d.saveReport(report); saveErr != nil {
			err = errors.Join(err, saveErr)
			report.Status = "execution-failed"
			report.Error = err.Error()
		}
	}()
	if d.Config.Hosted {
		socket, stop, err := d.startHostedReviewInput(ctx)
		if err != nil {
			return report, err
		}
		defer stop()
		d.reviewRefreshSocket = socket
	}
	recordSource := func() workcycle.Snapshot {
		snapshot, snapshotErr := d.Snapshot(ctx)
		if snapshotErr != nil {
			report.Warnings = append(report.Warnings, "Could not record the source snapshot. "+snapshotErr.Error())
		} else {
			report.Candidate = snapshot
		}
		return snapshot
	}
	authorTurn := func(before workcycle.Snapshot, continuation string) (workcycle.Snapshot, error) {
		input := workcycle.AgentAuthorRequest{Request: d.Request, Candidate: before}
		var submission *hostedSubmission
		if d.Config.Hosted {
			submission = &hostedSubmission{}
		}
		result, err := d.author(ctx, input, submission, continuation)
		after := recordSource()
		if d.Config.Hosted {
			report.Status, report.Summary = submission.report(result.Text)
			if report.Status == "no-change" && (after.ID == "" || len(after.ChangedPaths) != 0) {
				report.Status, report.Summary = "blocked", "The worker could not confirm a clean PR checkout for the no-change report. Inspect the recovery patch."
			}
			if err == nil && submission.Outcome == "fixed" && after.ID != "" && len(after.ChangedPaths) == 0 {
				report.Status, report.Summary = "blocked", "The author reported a fix without a patch. Review the verification evidence before retrying.\n\n"+report.Summary
			}
			if report.Status == "author-reported-fixed" && d.Config.AssignmentKind.needsDraft() {
				report.PullRequest = &submission.PullRequest
			}
		} else {
			report.Summary = normalizeAuthorOutcome(result.Text)
			report.Status = authorReportedStatus(report.Summary)
		}
		report.Observations = append(report.Observations, workcycle.Observation{
			Stage: workcycle.AuthorStage, Before: before, After: after,
			Declaration: workcycle.Response{CandidateID: before.ID, Narrative: result.Text, Evidence: result.Evidence},
		})
		return after, err
	}
	after, err := authorTurn(recordSource(), "")
	recoverForm := err == errUnansweredForm
	recoverReview := d.callsBeforeRecovery > 0 && err == nil
	if recoverReview {
		report.Warnings = append(report.Warnings, d.reviewFailure.Error()+". The author gets one turn to obtain a replacement review.")
	}
	block := func(reason string) (workcycle.Report, error) {
		report.Status = "blocked"
		if recoverForm {
			reason = errUnansweredForm.Error() + ". " + reason
		}
		report.Summary = reason
		return report, nil
	}
	if !recoverReview && !recoverForm && (err != nil || !d.Config.Hosted || report.Status != "author-reported") {
		return report, err
	}
	if err := ctx.Err(); err != nil {
		return report, err
	}
	if d.authorSessionID == "" {
		return block("OpenCode returned no session ID. Inspect the author evidence and any recovery patch before retrying.")
	}
	available, checkErr := d.hostedAuthorSessionAvailable(ctx)
	if err := ctx.Err(); err != nil {
		return report, err
	}
	if checkErr != nil || !available {
		return block("The worker could not confirm the original OpenCode session in the session list. Inspect the author evidence and any recovery patch before retrying.")
	}
	prompt := nativeAuthorContinuationPrompt
	if recoverForm {
		prompt = nativeFormRecoveryPrompt
	} else if recoverReview {
		prompt = d.reviewFailure.Error() + ". " + nativeReviewRecoveryPrompt + hostedReviewInstructions(d.reviewRefreshSocket)
	}
	final, err := authorTurn(after, prompt)
	if err == errUnansweredForm {
		report.Status = "blocked"
		report.Summary = "OpenCode requested interactive input during the final turn. Inspect the recovery patch before retrying."
		return report, nil
	}
	if err != nil {
		var failure resumedOpenCodeFailure
		if (recoverForm || recoverReview) && ctx.Err() == nil && errors.As(err, &failure) {
			return block(failure.Error() + " See runtime-failure.json in the author evidence.")
		}
		return report, err
	}
	if !recoverReview && !recoverForm && (report.Status == "author-reported-fixed" || report.Status == "no-change") && (after.ID == "" || after.ID != final.ID) {
		return block("The reporting turn could not confirm the verified candidate was unchanged. Inspect the author evidence and recovery patch before retrying.")
	}
	if report.Status == "author-reported" {
		return block("The resumed author response also lacked a valid final outcome. Inspect both author responses and any recovery patch before retrying.")
	}
	return report, nil
}
