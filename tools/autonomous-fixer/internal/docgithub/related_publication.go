package docgithub

import (
	"context"
	"errors"
	"fmt"
	"slices"
	"strings"
	"time"

	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/docpacket"
)

func (c *Client) readManualDocumentation(ctx context.Context, issue issueInfo, project Project, sha string, visiting map[string]bool) (*docpacket.RelatedDocumentation, error) {
	if issue.State != "closed" {
		return nil, nil
	}
	_, status, err := c.project(ctx, issue.NodeID, project.ID, project.Number)
	if errors.Is(err, errOutsideProject) || errors.Is(err, errArchivedItem) {
		return nil, nil
	}
	if err != nil || status != project.DoneOptionID {
		return nil, err
	}
	refs, strong, err := c.linkedReferences(ctx, issue.Number)
	if err != nil {
		return nil, err
	}
	var result *docpacket.RelatedDocumentation
	var relatedPRs []int
	for number, ref := range refs {
		if !strong[number] || !ref.Merged || ref.BaseRefName != "main" {
			continue
		}
		files, err := c.API.List(ctx, fmt.Sprintf("/pulls/%d/files", number), "")
		if err != nil {
			return nil, err
		}
		help, onlyHelp, err := documentationFiles(files)
		if err != nil {
			return nil, err
		}
		if len(help) == 0 {
			continue
		}
		relatedPRs = append(relatedPRs, number)
		if !onlyHelp || len(ref.ClosingIssuesReferences.Nodes) > 1 || ref.ClosingIssuesReferences.PageInfo.HasNextPage {
			continue
		}
		var pr pullRequest
		if err := c.Request(ctx, "GET", fmt.Sprintf("/pulls/%d", number), nil, &pr); err != nil {
			return nil, err
		}
		if pr.Number != number || !pr.Merged || pr.State != "closed" || pr.Base.Ref != "main" ||
			!strings.EqualFold(pr.Base.Repo.FullName, c.Repository) || len(files) != pr.ChangedFiles {
			continue
		}
		currentAtMerge, err := c.issueContentCurrentAtMerge(ctx, issue, pr.MergedAt)
		if err != nil {
			return nil, err
		}
		if !currentAtMerge {
			continue
		}
		merge, err := c.documentationMergeCommit(ctx, pr)
		if err != nil {
			return nil, err
		}
		if merge != ref.MergeCommit.OID {
			return nil, fmt.Errorf("related documentation PR #%d merge changed during review", number)
		}
		if err := c.verifyAncestor(ctx, merge, sha); err != nil {
			return nil, err
		}
		slices.Sort(help)
		result = &docpacket.RelatedDocumentation{
			Issue: issue.Number, Title: issue.Title, PullRequest: number, MergeSHA: merge,
			Decision: "needed", HelpPaths: slices.Compact(help),
			IssueBodyHash: Digest(issue.Body),
			Result:        "GitHub links a merged help-only pull request to this issue through its closing references. Check its changed pages against the remaining requirements.",
		}
	}
	if len(relatedPRs) == 0 {
		return nil, nil
	}
	if len(relatedPRs) != 1 || result == nil {
		slices.Sort(relatedPRs)
		return nil, &ReviewHold{Reason: "related-documentation-unverified", Issues: []int{issue.Number}, PullRequests: relatedPRs}
	}
	scope, err := c.reviewRelationshipScope(ctx, issue, project, sha, visiting)
	if err != nil {
		return nil, err
	}
	if scope.Resolution != nil || len(scope.Ambiguous) > 0 {
		hold := &ReviewHold{
			Reason: "related-documentation-unverified", Issues: []int{issue.Number}, PullRequests: relatedPRs,
			ImplementationPRs: implementationNumbers(scope.PRs, nil), AmbiguousPRs: scope.Ambiguous,
		}
		return nil, hold.withReferences(scope.References)
	}
	hold := &ReviewHold{Reason: "related-documentation-unverified", Issues: []int{issue.Number}, PullRequests: []int{result.PullRequest}}
	for _, pr := range scope.PRs {
		covered, err := c.commitIsAncestor(ctx, pr.MergeSHA, result.MergeSHA)
		if err != nil {
			return nil, err
		}
		if !covered {
			hold.PullRequests = append(hold.PullRequests, pr.Number)
		}
	}
	for _, child := range scope.Children {
		reviewCommit := child.MergeSHA
		if reviewCommit == "" {
			reviewCommit = child.AssessmentBaseSHA
		}
		covered := false
		if reviewCommit != "" {
			covered, err = c.commitIsAncestor(ctx, reviewCommit, result.MergeSHA)
			if err != nil {
				return nil, err
			}
		}
		if !covered {
			hold.Issues = append(hold.Issues, child.Issue)
			if child.PullRequest > 0 {
				hold.PullRequests = append(hold.PullRequests, child.PullRequest)
			}
		}
	}
	if len(hold.Issues) > 1 || len(hold.PullRequests) > 1 {
		slices.Sort(hold.PullRequests)
		hold.PullRequests = slices.Compact(hold.PullRequests)
		return nil, hold
	}
	result.ImplementingPRs = scope.PRs
	for _, child := range scope.Children {
		result.ImplementingPRs = append(result.ImplementingPRs, child.ImplementingPRs...)
	}
	return result, nil
}

func (c *Client) issueContentCurrentAtMerge(ctx context.Context, issue issueInfo, mergedAt time.Time) (bool, error) {
	const query = `query($owner:String!,$repo:String!,$number:Int!){repository(owner:$owner,name:$repo){issue(number:$number){id title body createdAt lastEditedAt timelineItems(last:1,itemTypes:[RENAMED_TITLE_EVENT]){nodes{... on RenamedTitleEvent{createdAt}}}}}}`
	var result struct {
		Repository struct {
			Issue struct {
				ID, Title, Body         string
				CreatedAt, LastEditedAt time.Time
				TimelineItems           struct {
					Nodes []struct{ CreatedAt time.Time }
				}
			}
		}
	}
	owner, repo, _ := strings.Cut(c.Repository, "/")
	if err := c.GraphQL(ctx, query, map[string]any{"owner": owner, "repo": repo, "number": issue.Number}, &result); err != nil {
		return false, err
	}
	observed := result.Repository.Issue
	if observed.ID != issue.NodeID || observed.Title != issue.Title || observed.Body != issue.Body ||
		observed.CreatedAt.IsZero() || mergedAt.IsZero() || observed.CreatedAt.After(mergedAt) {
		return false, nil
	}
	if !observed.LastEditedAt.IsZero() && !observed.LastEditedAt.Before(mergedAt) {
		return false, nil
	}
	for _, rename := range observed.TimelineItems.Nodes {
		if rename.CreatedAt.IsZero() || !rename.CreatedAt.Before(mergedAt) {
			return false, nil
		}
	}
	return true, nil
}
