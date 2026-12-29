package localwork

import (
	"fmt"
	"strings"

	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/fixer"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/hostedcandidate"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/workcycle"
)

type AssignmentKind string

const (
	initialFix AssignmentKind = "fix"
	prRevision AssignmentKind = "revision"
	ciRevision AssignmentKind = "ci-revision"
)

func (kind AssignmentKind) needsDraft() bool  { return kind == initialFix }
func (kind AssignmentKind) needsRepeat() bool { return kind == ciRevision }

type hostedSubmission struct {
	PullRequest  workcycle.PullRequestDraft `json:"pull_request"`
	Outcome      string                     `json:"outcome"`
	Question     string                     `json:"question,omitempty"`
	Repeat       string                     `json:"repeat,omitempty"`
	Verification string                     `json:"verification,omitempty"`
	Reason       string                     `json:"reason,omitempty"`
}

func (s *hostedSubmission) accept(payload string, kind AssignmentKind) (string, error) {
	var next hostedSubmission
	if err := fixer.DecodeJSON([]byte(payload), &next); err != nil {
		return "", err
	}
	next.Question = strings.Join(strings.Fields(next.Question), " ")
	next.Reason = strings.TrimSpace(next.Reason)
	next.Verification = strings.TrimSpace(next.Verification)
	next.Repeat = strings.TrimSpace(next.Repeat)
	if next.Repeat != "" && (!kind.needsRepeat() || next.Outcome != "no-change") {
		return "", fmt.Errorf("use repeat only when verifying unchanged code after a CI failure")
	}
	if next.Verification != "" && next.Outcome != "no-change" {
		return "", fmt.Errorf("use top-level verification only for a no-change revision")
	}
	draft := &next.PullRequest
	if next.Outcome == "fixed" && kind.needsDraft() {
		for _, field := range []*string{&draft.Title, &draft.BreakingChanges, &draft.UserVisibleChanges, &draft.Why, &draft.What, &draft.Verification, &draft.EndToEnd, &draft.Reviewer} {
			*field = RedactDiagnostic(strings.TrimSpace(*field))
		}
		if err := hostedcandidate.ValidateDraft(*draft); err != nil {
			return "", err
		}
	} else if *draft != (workcycle.PullRequestDraft{}) {
		return "", fmt.Errorf("omit pull_request unless submitting a new fix")
	}
	switch next.Outcome {
	case "fixed":
		if next.Question != "" || next.Reason != "" {
			return "", fmt.Errorf("omit question and reason for a verified fix")
		}
	case "no-change":
		if kind.needsRepeat() && next.Repeat == "" {
			return "", fmt.Errorf("include the second successful run of the failing scenario in repeat, or submit blocked")
		}
		if kind.needsDraft() || next.Reason == "" || next.Verification == "" || next.Question != "" {
			return "", fmt.Errorf("no-change requires a PR revision, a reason and verification results")
		}
	case "needs-human":
		if next.Question == "" || next.Reason != "" {
			return "", fmt.Errorf("provide the maintainer question in question and omit reason")
		}
	case "blocked":
		if next.Reason == "" || next.Question != "" {
			return "", fmt.Errorf("describe the blocker in reason")
		}
	default:
		return "", fmt.Errorf("unknown author outcome")
	}
	if s.Outcome != "" && next != *s {
		s.Outcome = "conflict"
		return "", fmt.Errorf("this turn submitted conflicting final results")
	}
	*s = next
	return "Result accepted. Finish your report.", nil
}

func (s hostedSubmission) report(text string) (string, string) {
	switch s.Outcome {
	case "fixed":
		return "author-reported-fixed", text
	case "no-change":
		summary := sanitizeDiagnostic(s.Reason) + "\n\nVerification: " + sanitizeDiagnostic(s.Verification)
		if s.Repeat != "" {
			summary += "\n\nRepeat: " + sanitizeDiagnostic(s.Repeat)
		}
		return s.Outcome, summary
	case "needs-human":
		return s.Outcome, strings.TrimSpace("Question: " + sanitizeDiagnostic(s.Question) + "\n\n" + text)
	case "blocked":
		return s.Outcome, strings.TrimSpace(sanitizeDiagnostic(s.Reason) + "\n\n" + text)
	default:
		return "author-reported", text
	}
}

func hostedSubmissionInstructions(socket string, kind AssignmentKind) string {
	fixed := `{"outcome":"fixed"} after verifying and reviewing a patch.`
	switch {
	case kind.needsDraft():
		fixed = `{"outcome":"fixed","pull_request":{"title":"fix(<module>): <symptom>","breaking_changes":"Optional previous behavior, affected version, and migration steps","why":"Affected path, symptom, and evidence before the fix","what":"Changed behavior and rationale","user_visible_changes":"Optional observable outcomes and conditions, one per line, with exact messages and codes when applicable","verification":"Repeatable steps and observed results","end_to_end":"Regression test and before/after results, or the applicable AGENTS.md reason for omitting it","reviewer":"Optional contract change or decision to check"}} after verifying and reviewing a patch. Omit optional fields that do not apply. Include breaking_changes for incompatible changes and user_visible_changes for changes a caller can observe.`
	case kind == prRevision:
		fixed += `
{"outcome":"no-change","reason":"Why the PR head satisfies the request","verification":"Checks and observed results"} after review of an unchanged PR head.`
	case kind.needsRepeat():
		fixed += `
{"outcome":"no-change","reason":"Why the PR head needs no patch","verification":"Failing scenario, command and first passing result","repeat":"Second run and passing result"} only after review and two successful runs of the exact failing scenario on the unchanged PR head. State any limits of the diagnosis. If you cannot verify the scenario, submit blocked.`
	}
	return fmt.Sprintf(`
At the end of the assignment submit the result through this turn's local socket. Use one JSON object:
%s
{"outcome":"needs-human","question":"Your specific question"} for a maintainer decision, or
{"outcome":"blocked","reason":"The prerequisite or required check that prevented completion"}.
Replace RESULT_JSON below with that object. If the command rejects the submission, correct it before finishing.
curl --fail-with-body --silent --show-error --noproxy '*' --unix-socket '%s' --data-binary @- http://localhost/ <<'RESULT'
RESULT_JSON
RESULT
Then return your report for the maintainer. The controller adds the question or blocker to the report.
`, fixed, strings.ReplaceAll(socket, "'", "'\"'\"'"))
}
