package doccycle

import (
	"errors"
	"strings"

	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/agentsignature"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/workcycle"
)

func entryRoute(entry *workcycle.DocumentationEntry) (string, error) {
	if entry == nil {
		return string(AssessStage), nil
	}
	switch entry.Route {
	case string(AssessStage), string(WriteStage):
		if entry.Decision != nil {
			return "", errors.New("agent entry cannot contain a controller documentation decision")
		}
	case "docs-no-change":
		if err := validateDecision(entry.Decision); err != nil {
			return "", err
		}
		if entry.Decision.Decision != "no_change" {
			return "", errors.New("automatic no-change entry requires a no-change decision")
		}
		if err := ValidateIssueComment(entry.Decision.IssueComment); err != nil {
			return "", err
		}
	default:
		return "", errors.New("unknown documentation entry route")
	}
	if !evidence(entry.Evidence) {
		return "", errors.New("documentation entry requires routing evidence")
	}
	return entry.Route, nil
}

// ValidateIssueComment requires content after removing the signature that the publisher replaces.
func ValidateIssueComment(comment string) error {
	if strings.TrimSpace(agentsignature.Strip(comment)) == "" {
		return Reject(RejectedIssueComment, errors.New("no-change completion requires an explanation in documentation.issue_comment"))
	}
	return nil
}
