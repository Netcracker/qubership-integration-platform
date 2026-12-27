package docgithub

import (
	"context"
	"errors"
	"fmt"
	"strings"

	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/fixer"
)

// ReviewHold explains what an operator must resolve before documentation work can start.
type ReviewHold struct {
	Reason            string                 `json:"reason"`
	Issues            []int                  `json:"issues,omitempty"`
	PullRequests      []int                  `json:"pull_requests,omitempty"`
	ImplementationPRs []int                  `json:"implementation_prs,omitempty"`
	AmbiguousPRs      []int                  `json:"ambiguous_prs,omitempty"`
	References        []pullRequestReference `json:"pull_request_references,omitempty"`
}

func (h ReviewHold) Error() string {
	return h.Message("")
}

func (h ReviewHold) Message(repository string) string {
	parts := []string{documentationSkipMessage(h.Reason)}
	references := make(map[int]pullRequestReference, len(h.References))
	for _, ref := range h.References {
		references[ref.Number] = ref
	}
	link := func(kind string, n int) string {
		if repository == "" {
			return fmt.Sprintf("#%d", n)
		}
		return fmt.Sprintf("[#%d](https://github.com/%s/%s/%d)", n, repository, kind, n)
	}
	if h.Reason == "related-documentation-unverified" && len(h.AmbiguousPRs) > 0 && len(h.Issues) == 1 {
		issue := link("issues", h.Issues[0])
		parts = []string{"Documentation review is on hold for issue " + issue + "."}
		for _, n := range h.ImplementationPRs {
			parts = append(parts, "Implementation PR "+link("pull", n)+".")
		}
		for _, n := range h.PullRequests {
			parts = append(parts, "Documentation PR "+link("pull", n)+".")
		}
		for _, n := range h.AmbiguousPRs {
			ref, found := references[n]
			if ref.ClosesIssue {
				parts = append(parts, "Check the scope of PR "+link("pull", n)+" for issue "+issue+".")
			} else {
				parts = append(parts, "Check whether PR "+link("pull", n)+" implements issue "+issue+" or only mentions it.")
			}
			if found {
				parts = append(parts, ref.message(link("issues", ref.Issue)))
			}
		}
		return strings.Join(parts, " ")
	}
	for _, n := range h.Issues {
		parts = append(parts, "Issue "+link("issues", n)+".")
	}
	for _, n := range h.PullRequests {
		parts = append(parts, "PR "+link("pull", n)+".")
		if ref, found := references[n]; found {
			parts = append(parts, ref.message(link("issues", ref.Issue)))
		}
	}
	return strings.Join(parts, " ")
}

func AsReviewHold(err error) *ReviewHold {
	var h *ReviewHold
	if errors.As(err, &h) {
		return h
	}
	if reason := DiscoverySkipReason(err); reason != "" {
		return &ReviewHold{Reason: reason}
	}
	return nil
}

// PrepareReview applies the same eligibility checks to manual and queued documentation runs.
func PrepareReview(ctx context.Context, c *Client, issue, project int) (Prepared, error) {
	p, err := prepareReview(ctx, c, issue, project, nil, 0, "")
	if err != nil || len(p.Plan.ImplementingPRs) == 0 {
		return p, err
	}
	pending, err := c.pendingDocumentation(ctx)
	if err != nil {
		return p, err
	}
	if hold := sharedImplementationHold(p.Plan, pending); hold != nil {
		return p, hold
	}
	return p, nil
}

func (c *Client) documentationPublisherID(ctx context.Context) (int64, error) {
	login, _, err := c.configuredPublisherLogin(ctx)
	if err != nil {
		return 0, err
	}
	user, err := c.API.User(ctx, login)
	if err != nil {
		return 0, err
	}
	if user.ID <= 0 || !strings.EqualFold(user.Login, login) {
		return 0, fmt.Errorf("configured documentation publisher identity is unavailable")
	}
	return user.ID, nil
}

func prepareReview(ctx context.Context, c *Client, issue, project int, actions *fixer.GitHubClient, publisherID int64, sha string) (Prepared, error) {
	p, err := prepare(ctx, c, issue, project, sha)
	if errors.Is(err, errNoImplementation) {
		numbers, lookupErr := linkedDocumentationPRs(ctx, c, issue)
		if lookupErr != nil {
			return p, lookupErr
		}
		if len(numbers) > 0 {
			return p, &ReviewHold{Reason: "existing-docs-pr", PullRequests: numbers}
		}
		if len(p.Excluded) > 0 {
			hold := &ReviewHold{Reason: "missing-implementation", PullRequests: p.Excluded}
			return p, hold.withReferences(p.references)
		}
	}
	if err != nil {
		return p, err
	}
	if len(p.Ambiguous) > 0 {
		hold := &ReviewHold{Reason: "ambiguous-implementations", PullRequests: p.Ambiguous}
		return p, hold.withReferences(p.references)
	}
	hold, _, err := scheduleIssueBlock(ctx, c, actions, p.Plan, publisherID, ScheduledAttempt{})
	if hold != nil {
		return p, hold
	}
	return p, err
}
