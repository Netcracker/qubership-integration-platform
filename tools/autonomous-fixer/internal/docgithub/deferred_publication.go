package docgithub

import (
	"context"
	"encoding/json"
	"fmt"
	"strings"

	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/agentsignature"
)

const deferredDocumentationPrefix = "<!-- qip-docs-deferred:v1 "

func (p *publisher) deferScheduledPublication(ctx context.Context, hold *ReviewHold) error {
	if p.claim.ID == 0 || p.attempt.RunID == 0 {
		return nil
	}
	first, ok := p.plan.workflowAttempt()
	if !ok || p.attempt.RunID != first.RunID || p.attempt.Attempt < first.Attempt {
		return fmt.Errorf("documentation hold does not match the scheduled claim")
	}
	signature, err := agentsignature.ReadDocumentationUsage(p.runDir)
	if err != nil {
		return fmt.Errorf("read documentation run usage: %w", err)
	}
	blocking, err := json.Marshal(hold.PullRequests)
	if err != nil {
		return err
	}
	body := signature.Append(fmt.Sprintf("%s\n%s%s -->\n\n%s The queue can assess current help after the pull requests close.\n\n[View the workflow run](%s)",
		scheduleReceipt(scheduleBasis(p.plan), first), deferredDocumentationPrefix, blocking, hold.Message(p.plan.Repository), p.attempt.url(p.plan.Repository)))
	if p.claim.Body == body {
		return nil
	}
	path := fmt.Sprintf("/issues/comments/%d", p.claim.ID)
	requestErr := p.client.Request(ctx, "PATCH", path, map[string]string{"body": body}, nil)
	if _, err := p.readState(ctx); err != nil {
		return err
	}
	if p.claim.Body == body {
		return nil
	}
	if requestErr != nil {
		return fmt.Errorf("documentation hold was not confirmed: %w", requestErr)
	}
	return fmt.Errorf("documentation hold readback differs")
}

func scheduledPublicationHold(ctx context.Context, c *Client, body string) (bool, *ReviewHold, error) {
	_, tail, _ := strings.Cut(body, "\n")
	line, _, _ := strings.Cut(tail, "\n")
	encoded, deferred := strings.CutPrefix(line, deferredDocumentationPrefix)
	if !deferred {
		return false, nil, nil
	}
	var blocking []int
	encoded, ok := strings.CutSuffix(encoded, " -->")
	if !ok || json.Unmarshal([]byte(encoded), &blocking) != nil || len(blocking) == 0 {
		return true, nil, fmt.Errorf("invalid scheduled documentation hold")
	}
	var open []int
	for _, number := range blocking {
		if number <= 0 {
			return true, nil, fmt.Errorf("invalid blocking documentation pull request")
		}
		var pr struct {
			Number int
			State  string
		}
		if err := c.Request(ctx, "GET", fmt.Sprintf("/pulls/%d", number), nil, &pr); err != nil {
			return true, nil, err
		}
		if pr.Number != number || (pr.State != "open" && pr.State != "closed") {
			return true, nil, fmt.Errorf("blocking PR #%d has an invalid identity or state", number)
		}
		if pr.State == "open" {
			open = append(open, number)
		}
	}
	if len(open) > 0 {
		return true, &ReviewHold{Reason: OverlappingDocsPR, PullRequests: open}, nil
	}
	return true, nil, nil
}
