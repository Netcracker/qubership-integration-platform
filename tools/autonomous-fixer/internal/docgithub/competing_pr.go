package docgithub

import (
	"context"
	"slices"
)

func (p *publisher) checkCompetingDocumentationPR(ctx context.Context, ownPR int) error {
	prs, err := linkedDocumentationPRs(ctx, p.client, p.plan.IssueNumber)
	if err != nil {
		return err
	}
	prs = slices.DeleteFunc(prs, func(number int) bool { return number == ownPR })
	if len(prs) > 0 {
		return &ReviewHold{Reason: "existing-docs-pr", PullRequests: prs}
	}
	return nil
}
