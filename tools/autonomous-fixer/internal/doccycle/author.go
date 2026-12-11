package doccycle

import (
	"context"
	"errors"
	"fmt"
	"path"
	"reflect"
	"strings"

	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/agentsignature"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/workcycle"
)

const AuthorStage workcycle.Stage = "docs-author"

func PublicationChecks() []workcycle.Check {
	return []workcycle.Check{
		{ID: "diff_scope", Scope: "help-only patch"},
		{ID: "source_facts", Scope: "changed claims match source"},
		{ID: "structure_links", Scope: "changed page structure and links"},
		{ID: "documentation_index", Scope: "help index build"},
	}
}

func RunAuthor(ctx context.Context, req workcycle.Request, d workcycle.Driver) (report workcycle.Report, err error) {
	report = workcycle.Report{Workflow: string(AuthorStage), Request: clone(req), Status: "rejected"}
	defer func() { finishReport(ctx, d, &report, &err) }()
	if strings.TrimSpace(req.TaskID) == "" || strings.TrimSpace(req.Task) == "" || strings.TrimSpace(req.Context) == "" {
		return report, errors.New("incomplete documentation request")
	}
	route, err := entryRoute(req.DocumentationEntry)
	if err != nil {
		return report, err
	}
	before, err := d.Snapshot(ctx)
	if err != nil {
		return report, err
	}
	if before.ID == "" || len(before.ChangedPaths) != 0 {
		return report, Reject(RejectedInitialSnapshot, errors.New("documentation author requires a clean source snapshot"))
	}
	report.Candidate = clone(before)
	if route == "docs-no-change" {
		report.Documentation = clone(req.DocumentationEntry.Decision)
		report.Status = "docs-no-change"
		return report, nil
	}

	inv := workcycle.Invocation{Request: clone(req), Stage: AuthorStage, Candidate: clone(before)}
	response, runErr := d.Run(ctx, inv)
	after, snapshotErr := d.Snapshot(ctx)
	report.Candidate = clone(after)
	if runErr == nil && response.CandidateID != before.ID {
		runErr = Reject(RejectedInvocation, errors.New("documentation author response does not match its invocation"))
	}
	// The driver binds the response to its invocation. The final report binds it to the resulting snapshot.
	if runErr == nil && snapshotErr == nil {
		response.CandidateID = after.ID
	}
	report.Observations = []workcycle.Observation{{Stage: AuthorStage, Before: clone(before), After: clone(after), Declaration: clone(response)}}
	if err = errors.Join(runErr, snapshotErr); err != nil {
		return report, err
	}
	for _, name := range after.ChangedPaths {
		if !strings.HasPrefix(name, "help/docs/") || path.Clean(name) != name || strings.ContainsAny(name, "\\\x00") {
			return report, Reject(RejectedScope, fmt.Errorf("documentation author changed out-of-scope path %s", name))
		}
	}
	if q := response.Question; q != nil {
		if (q.Kind != "needs-human" && q.Kind != "verification-blocked") || q.Text == "" || q.Needed == "" || !evidence(q.Evidence) {
			return report, Reject(RejectedQuestionInvalid, errors.New("incomplete documentation question"))
		}
		report.Question, report.Status = clone(q), q.Kind
		return report, nil
	}
	if err := validateDecision(response.Documentation); err != nil {
		return report, Reject(RejectedDecisionInvalid, err)
	}
	report.Documentation = clone(response.Documentation)
	switch report.Documentation.Decision {
	case "investigate":
		report.Status = "needs-human"
		report.Question = &workcycle.Question{Kind: "needs-human", Text: report.Documentation.Summary, Needed: "Resolve the documentation scope or provide the missing source evidence.", Evidence: response.Evidence}
		return report, nil
	case "no_change":
		report.Status = "docs-no-change"
	case "needed":
		report.Status = "docs-ready-for-pr"
	}
	return report, ValidateAuthorCompletion(report, evidence)
}

func ValidateAuthorCompletion(report workcycle.Report, freshEvidence func([]string) bool) error {
	entry := report.Request.DocumentationEntry
	if entry != nil && (entry.Decision != nil || entry.Route != string(AssessStage) && entry.Route != string(WriteStage)) {
		return Reject(RejectedEntry, errors.New("documentation author requires an agent entry route"))
	}
	if report.Workflow != string(AuthorStage) || len(report.Observations) != 1 {
		return Reject(RejectedObservationCount, errors.New("documentation author completion requires one author observation"))
	}
	observation := report.Observations[0]
	response := observation.Declaration
	switch {
	case observation.Stage != AuthorStage:
		return Reject(RejectedObservationStage, errors.New("documentation author observation has the wrong stage"))
	case observation.Before.ID == "" || len(observation.Before.ChangedPaths) != 0:
		return Reject(RejectedInitialSnapshot, errors.New("documentation author observation requires a clean initial snapshot"))
	case report.Candidate.ID == "" || !reflect.DeepEqual(observation.After, report.Candidate):
		return Reject(RejectedSnapshotMismatch, errors.New("documentation author observation does not match the final snapshot"))
	case response.CandidateID != report.Candidate.ID:
		return Reject(RejectedCandidate, errors.New("documentation author response names a different candidate"))
	case len(report.ReviewDecisions) != 0:
		return Reject(RejectedReview, errors.New("documentation author completion contains review decisions"))
	case report.Question != nil || response.Question != nil:
		return Reject(RejectedQuestion, errors.New("documentation author completion contains a question"))
	case len(response.Findings) != 0:
		return Reject(RejectedFindings, errors.New("documentation author completion contains findings"))
	case !freshEvidence(response.Evidence):
		return Reject(RejectedEvidence, errors.New("documentation author response is missing evidence from the author session"))
	case !reflect.DeepEqual(response.Documentation, report.Documentation):
		return Reject(RejectedDecision, errors.New("documentation author response and report contain different decisions"))
	}
	doc := report.Documentation
	if err := validateDecision(doc); err != nil {
		return Reject(RejectedDecisionInvalid, err)
	}
	for _, claim := range allClaims(doc) {
		if !freshEvidence(claim.SourceEvidence) || !freshEvidence(claim.DocumentationEvidence) {
			return Reject(RejectedClaimEvidence, errors.New("documentation claim has no evidence from the author session"))
		}
	}
	if report.Status == "docs-no-change" {
		if doc.Decision != "no_change" {
			return Reject(RejectedDecisionInvalid, errors.New("no-change completion requires a no-change decision"))
		}
		if err := ValidateIssueComment(doc.IssueComment); err != nil {
			return err
		}
		if len(report.Candidate.ChangedPaths) != 0 || observation.Before.ID != report.Candidate.ID || len(response.Checks) != 0 {
			return Reject(RejectedNoChangeEdits, errors.New("no-change completion requires an unchanged candidate and no patch checks"))
		}
		return nil
	}
	if report.Status != "docs-ready-for-pr" || doc.Decision != "needed" {
		return Reject(RejectedDecisionInvalid, errors.New("a documentation PR requires a needed decision"))
	}
	if strings.TrimSpace(doc.PRTitle) == "" || strings.TrimSpace(agentsignature.Strip(doc.PRBody)) == "" {
		return Reject(RejectedPRDescription, errors.New("a documentation PR requires documentation.pr_title and documentation.pr_body"))
	}
	if len(report.Candidate.ChangedPaths) == 0 || observation.Before.ID == report.Candidate.ID {
		return Reject(RejectedHelpPatch, errors.New("a documentation PR requires a help patch"))
	}
	required := make(map[string]bool, len(report.Request.RequiredChecks))
	for _, check := range report.Request.RequiredChecks {
		if check.ID == "" || check.Scope == "" || required[check.ID] {
			return Reject(RejectedCheckConfig, errors.New("incomplete or duplicate required documentation check"))
		}
		required[check.ID] = true
	}
	if len(required) == 0 {
		return Reject(RejectedCheckConfig, errors.New("documentation author completion requires configured checks"))
	}
	seen := make(map[string]bool, len(response.Checks))
	for _, check := range response.Checks {
		label := "additional documentation check"
		if required[check.ID] {
			label = fmt.Sprintf("required documentation check %q", check.ID)
		}
		if strings.TrimSpace(check.ID) == "" {
			return Reject(RejectedCheckResult, errors.New("documentation check is missing an ID"))
		}
		if seen[check.ID] {
			return Reject(RejectedCheckResult, fmt.Errorf("%s has more than one result", label))
		}
		if check.Outcome == "fail" {
			return Reject(RejectedCheckFailed, fmt.Errorf("%s failed", label))
		}
		if check.Outcome != "pass" {
			return Reject(RejectedCheckResult, fmt.Errorf("%s requires a pass or fail outcome", label))
		}
		if !freshEvidence(check.Evidence) {
			return Reject(RejectedCheckEvidence, fmt.Errorf("%s is missing evidence from the author session", label))
		}
		seen[check.ID] = true
	}
	var missing []string
	for _, check := range report.Request.RequiredChecks {
		if !seen[check.ID] {
			missing = append(missing, check.ID)
		}
	}
	if len(missing) != 0 {
		return Reject(RejectedChecksMissing, fmt.Errorf("missing required documentation checks: %s", strings.Join(missing, ", ")))
	}
	return nil
}
