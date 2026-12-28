package main

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"unicode"

	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/agentsignature"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/doccycle"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/docgithub"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/localwork"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/workcycle"
)

type workNotice struct {
	Reason    string                            `json:"reason"`
	Signature agentsignature.DocumentationUsage `json:"signature"`
}

type workStop struct {
	Stage    string `json:"stage"`
	Reason   string `json:"reason"`
	Detail   string `json:"detail"`
	NextStep string `json:"next_step"`
}

type workQuestion struct {
	Kind   string `json:"kind"`
	Text   string `json:"text"`
	Needed string `json:"needed"`
}

func describeWorkStop(report workcycle.Report, outcome string, authorRan bool) (*workStop, *workQuestion) {
	stage := "work"
	if authorRan {
		stage = string(doccycle.AuthorStage)
	}
	reason := workStopReason(report)
	stop := &workStop{Stage: stage, Reason: reason}
	switch reason {
	case "needs-human", "verification-blocked":
		stop.Detail = "Documentation work needs input."
		stop.NextStep = "Inspect the issue evidence and the workflow logs."
		if q := report.Question; q != nil && q.Kind == reason {
			question := &workQuestion{Kind: reason, Text: safeWorkText(q.Text), Needed: safeWorkText(q.Needed)}
			if question.Needed != "" {
				stop.NextStep = "Provide the information or access requested below."
			}
			return stop, question
		}
	case "rejected-result-format":
		stop.Detail = "The author returned an invalid result."
		stop.NextStep = "Check that the result is a single JSON object with publication drafts inside documentation."
	case "rejected":
		stop.Detail = "The controller rejected the documentation result."
		stop.NextStep = "Inspect the workflow logs for the rejection."
		code := doccycle.RejectionCode(report.RejectionCode)
		if code == "" && strings.HasPrefix(report.Error, "exit status ") {
			stop.Reason = "runtime-exit"
			stop.Detail = "The author process exited before the controller could validate its response."
			stop.NextStep = "Check the last OpenRouter request and the process exit status in the work log."
		} else if explanation, found := rejectionDetails[code]; found {
			stop.Reason, stop.Detail, stop.NextStep = string(code), explanation.detail, explanation.nextStep
		} else if code == "" && strings.HasPrefix(report.Error, "documentation author observation does not match the final candidate and evidence") {
			stop.Reason = "author-observation-mismatch"
			stop.Detail = "The author observation does not match the final candidate or evidence."
			stop.NextStep = "Check the final snapshot, response, and session evidence in the workflow logs."
		}
	default:
		if outcome != "failure" {
			return nil, nil
		}
		stop.Reason = "work-step-failed"
		stop.Detail = "The work step failed without a recorded stop status."
		stop.NextStep = "Inspect the workflow logs for the work step."
	}
	return stop, nil
}

var rejectionDetails = map[doccycle.RejectionCode]struct{ detail, nextStep string }{
	doccycle.RejectedObservationCount: {"The completed report needs one author observation.", "Check which stages were recorded in the work run."},
	doccycle.RejectedObservationStage: {"The observation belongs to a different stage.", "Check which stage produced the observation."},
	doccycle.RejectedInitialSnapshot:  {"The initial snapshot was missing or contained edits.", "Start the documentation stage from a clean source checkout."},
	doccycle.RejectedSnapshotMismatch: {"The observation and report describe different final snapshots.", "Check for changes to the candidate after the author returned."},
	doccycle.RejectedCandidate:        {"The author response refers to a different candidate.", "Check the response binding against the final snapshot."},
	doccycle.RejectedInvocation:       {"The response is bound to another invocation.", "Check the response binding against the initial snapshot."},
	doccycle.RejectedEntry:            {"The author report has an invalid starting route.", "Check the route and decision recorded at the start of the work run."},
	doccycle.RejectedScope:            {"The author changed files outside `help/docs/`.", "Keep the documentation patch within `help/docs/` and run the checks again."},
	doccycle.RejectedReview:           {"The completed author report contains review decisions.", "Check where the report acquired review decisions."},
	doccycle.RejectedQuestion:         {"The result marks the task complete and includes a question.", "Resolve the question or return it as a blocker."},
	doccycle.RejectedQuestionInvalid:  {"The result contains an incomplete question.", "Return a `needs-human` or `verification-blocked` question with its text, what is needed, and evidence."},
	doccycle.RejectedFindings:         {"The completed author result includes findings.", "Resolve the findings and return the final documentation decision."},
	doccycle.RejectedEvidence:         {"The response lacks valid evidence from its session.", "Attach evidence files produced by the current author session."},
	doccycle.RejectedClaimEvidence:    {"A claim lacks source or help evidence from the author session.", "Attach the source and help evidence files to each claim."},
	doccycle.RejectedDecision:         {"The response decision differs from the final report.", "Compare the recorded decision with the author's response."},
	doccycle.RejectedDecisionInvalid:  {"The documentation decision or its claims did not pass validation.", "Check the decision and reason, then supply the summary, claims, and evidence required for that decision."},
	doccycle.RejectedIssueComment:     {"The no-change result omits the explanation for the issue.", "Explain why the current help is sufficient in `documentation.issue_comment`."},
	doccycle.RejectedNoChangeEdits:    {"The no-change result contains edits or patch checks.", "Return an unchanged checkout with no patch checks, or return a `needed` result with the help patch and check evidence."},
	doccycle.RejectedPRDescription:    {"The documentation PR draft is missing its title or body.", "Provide `documentation.pr_title` and `documentation.pr_body`."},
	doccycle.RejectedHelpPatch:        {"The author reported that help needs changes but produced no patch.", "Edit the affected help pages or return a `no_change` decision with evidence."},
	doccycle.RejectedEvidenceMissing:  {"A referenced evidence file is missing.", "Save the evidence under the current invocation's evidence directory and return its path."},
	doccycle.RejectedEvidenceEmpty:    {"A referenced evidence file is empty.", "Record the command and exit code even if the check produced no output."},
	doccycle.RejectedEvidenceRelative: {"An evidence path is relative.", "Return the absolute path to the evidence file."},
	doccycle.RejectedEvidenceFileType: {"The check requires a regular evidence file.", "Return the path to a regular evidence file created by this invocation."},
	doccycle.RejectedEvidenceScope:    {"The response refers to evidence outside the current invocation.", "Create the evidence in the current invocation's evidence directory."},
	doccycle.RejectedChecksMissing:    {"The result omits one or more required checks.", "Run the missing checks and return a result for each required ID."},
	doccycle.RejectedCheckConfig:      {"The required documentation checks are missing or invalid.", "Inspect the check configuration and ensure each check has a unique ID and a scope."},
	doccycle.RejectedCheckResult:      {"The result contains a missing or duplicate check ID or an invalid outcome.", "Return one result per check ID with a `pass` or `fail` outcome."},
	doccycle.RejectedCheckFailed:      {"The author reported a failed documentation check.", "Fix the failure and rerun the check. If blocked, return a `verification-blocked` question with evidence."},
	doccycle.RejectedCheckEvidence:    {"A check lacks evidence from the author session.", "Attach evidence files that record the command, exit code, and relevant output."},
}

func safeWorkText(text string) string {
	for _, secret := range controllerCredentials() {
		text = strings.ReplaceAll(text, string(secret), "<REDACTED>")
	}
	text = localwork.RedactDiagnostic(text)
	text = strings.ReplaceAll(strings.ReplaceAll(text, "\r\n", "\n"), "\r", "\n")
	text = strings.Map(func(r rune) rune {
		if unicode.IsControl(r) && r != '\n' && r != '\t' {
			return -1
		}
		return r
	}, text)
	if chars := []rune(text); len(chars) > 4000 {
		text = string(chars[:4000]) + "..."
	}
	return strings.TrimSpace(text)
}

func documentationStopNotice(prepared, runDir string, report workcycle.Report) *workNotice {
	reason := workStopReason(report)
	if reason == "" && report.Status != "docs-no-change" && report.Status != "docs-ready-for-pr" {
		return nil
	}
	var plan docgithub.Plan
	if err := read(filepath.Join(prepared, "plan.json"), &plan); err != nil || plan.Validate() != nil ||
		report.Workflow != string(doccycle.AuthorStage) ||
		report.Request.TaskID != fmt.Sprintf("%s#%d:documentation", plan.Repository, plan.IssueNumber) {
		return nil
	}
	notice := &workNotice{Reason: reason}
	usage, err := agentsignature.ReadDocumentationUsage(runDir)
	if err != nil || usage.Validate() != nil {
		return notice
	}
	line := usage.Line()
	for _, secret := range controllerCredentials() {
		if strings.Contains(line, string(secret)) {
			return notice
		}
	}
	notice.Signature = usage
	return notice
}

func workStopReason(report workcycle.Report) string {
	switch report.Status {
	case "needs-human", "verification-blocked":
		return report.Status
	case "rejected":
		if report.RejectionCode == string(doccycle.RejectedResultFormat) ||
			(report.RejectionCode == "" && strings.HasPrefix(report.Error, "decode stage result: ")) {
			return "rejected-result-format"
		}
		return "rejected"
	default:
		return ""
	}
}

func reportPublicationFailure(err error) error {
	path := os.Getenv("GITHUB_OUTPUT")
	failure := docgithub.PublicationFailureOf(err)
	if path == "" || failure == "" {
		return err
	}
	output, openErr := os.OpenFile(path, os.O_WRONLY|os.O_APPEND, 0)
	if openErr != nil {
		return errors.Join(err, openErr)
	}
	_, writeErr := fmt.Fprintf(output, "publication_failure=%s\n", failure)
	return errors.Join(err, writeErr, output.Close())
}

func recordScheduleStop(ctx context.Context, prepared string, issue int, stop docgithub.ScheduleStop, signature string, previous *agentsignature.DocumentationUsage) error {
	if !filepath.IsAbs(prepared) || issue <= 0 {
		return fmt.Errorf("record-stop requires an absolute prepared directory and a positive issue number")
	}
	var plan docgithub.Plan
	if err := read(filepath.Join(prepared, "plan.json"), &plan); err != nil {
		return err
	}
	if issue != plan.IssueNumber {
		return fmt.Errorf("documentation stop issue differs from the prepared plan")
	}
	attempt, err := schedulerAttempt(plan)
	if err != nil {
		return err
	}
	stop.Current = attempt
	if err = json.Unmarshal([]byte(signature), &stop.Signature); err != nil || stop.Signature.Validate() != nil {
		return fmt.Errorf("invalid documentation usage signature")
	}
	stop.Signature = stop.Signature.WithPrevious(previous)
	client, err := github(plan.Repository)
	if err != nil {
		return err
	}
	if err = validateActor(ctx, client, stop.Actor); err != nil {
		return err
	}
	updated, err := docgithub.RecordScheduleStop(ctx, client, plan, stop)
	if err != nil {
		return err
	}
	return json.NewEncoder(os.Stdout).Encode(map[string]bool{"updated": updated})
}
