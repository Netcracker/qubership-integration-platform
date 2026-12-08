package localwork

import (
	"context"
	"fmt"
	"strings"

	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/fixer"
)

type hostedSubmission struct {
	Outcome  string `json:"outcome"`
	Question string `json:"question,omitempty"`
	Reason   string `json:"reason,omitempty"`
}

func (s *hostedSubmission) accept(_ context.Context, _ int, payload string) (string, error) {
	var next hostedSubmission
	if err := fixer.DecodeJSON([]byte(payload), &next); err != nil {
		return "", err
	}
	next.Question = strings.Join(strings.Fields(next.Question), " ")
	next.Reason = strings.TrimSpace(next.Reason)
	switch next.Outcome {
	case "fixed":
		if next.Question != "" || next.Reason != "" {
			return "", fmt.Errorf("submit only outcome for a verified fix")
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
		return "", fmt.Errorf("outcome must be fixed, needs-human, or blocked")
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
	case "needs-human":
		return s.Outcome, strings.TrimSpace("Question: " + sanitizeDiagnostic(s.Question) + "\n\n" + text)
	case "blocked":
		return s.Outcome, strings.TrimSpace(sanitizeDiagnostic(s.Reason) + "\n\n" + text)
	default:
		return "author-reported", text
	}
}

func hostedSubmissionInstructions(socket string) string {
	return fmt.Sprintf(`
At the end of the assignment submit the result through this turn's local socket. Use one JSON object:
{"outcome":"fixed"} after verification and review,
{"outcome":"needs-human","question":"Your specific question"} for a maintainer decision, or
{"outcome":"blocked","reason":"The prerequisite or required check that prevented completion"}.
Replace RESULT_JSON below with that object. If the command rejects the submission, correct it before finishing.
curl --fail-with-body --silent --show-error --noproxy '*' --unix-socket '%s' --data-binary @- http://localhost/ <<'RESULT'
RESULT_JSON
RESULT
Then return your report for the maintainer. The controller adds the question or blocker to the report.
`, strings.ReplaceAll(socket, "'", "'\"'\"'"))
}
