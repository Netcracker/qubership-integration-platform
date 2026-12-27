package docgithub

import (
	"context"
	"errors"
	"fmt"
	"slices"
	"strconv"
	"strings"

	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/docpacket"
)

const OverlappingDocsPR = "overlapping-docs-pr"

func (p *publisher) checkOverlappingDocumentationPRs(ctx context.Context, current Current, files []CandidateFile) error {
	if len(current.implementingPRs) == 0 || len(files) == 0 {
		return nil
	}
	numbers := make(map[int]bool, len(current.implementingPRs))
	for _, pr := range current.implementingPRs {
		numbers[pr.Number] = true
	}
	isShared := func(pr docpacket.PR) bool { return numbers[pr.Number] }
	paths := make(map[string]bool, len(files))
	for _, file := range files {
		paths[file.Path] = true
	}
	prs, err := p.client.openPRsForDocumentation(ctx, p.plan.DefaultBranch, manualReviewLinks)
	if err != nil {
		return err
	}
	var blocking []int
	var publisherLogin string
	for _, row := range prs {
		if len(row.Files.Nodes) == 0 || !strings.HasPrefix(row.Files.Nodes[0].Path, "help/docs/") {
			continue
		}
		branch := documentationBranch.FindStringSubmatch(row.HeadRefName)
		agentBranch := branch != nil && row.HeadRepository.NameWithOwner == p.plan.Repository
		if !agentBranch && len(row.ClosingIssuesReferences.Nodes) == 0 && !row.ClosingIssuesReferences.PageInfo.HasNextPage {
			continue
		}
		var pr pullRequest
		if err := p.client.Request(ctx, "GET", fmt.Sprintf("/pulls/%d", row.Number), nil, &pr); err != nil {
			return err
		}
		if pr.Number != row.Number || pr.Base.Repo.FullName != p.plan.Repository {
			return fmt.Errorf("open pull request #%d differs from its repository identity", row.Number)
		}
		if pr.State != "open" || pr.Base.Ref != p.plan.DefaultBranch {
			continue
		}
		var publisherOwned, sharedRecordedImplementation bool
		var state Publication
		var receiptErr error
		if agentBranch {
			if publisherLogin == "" {
				publisherLogin, _, err = p.client.configuredPublisherLogin(ctx)
				if err != nil {
					return err
				}
			}
			if strings.EqualFold(pr.User.Login, publisherLogin) {
				publisherOwned = true
				if branch[1] == strconv.Itoa(p.plan.IssueNumber) {
					continue
				}
				state, receiptErr = readDocumentationPRState(ctx, p.client, pr, publisherLogin)
				if receiptErr == nil {
					covered := implementationWithChildReviews(state.Plan.ImplementingPRs, state.Plan.RelatedDocumentation)
					sharedRecordedImplementation = slices.ContainsFunc(covered, isShared)
					if !sharedRecordedImplementation && !state.Plan.hasChildReviews() {
						continue
					}
				}
			}
		}
		prFiles, err := p.client.API.List(ctx, fmt.Sprintf("/pulls/%d/files", pr.Number), "")
		if err != nil {
			return err
		}
		if len(prFiles) != pr.ChangedFiles {
			return fmt.Errorf("PR #%d file listing is incomplete", pr.Number)
		}
		help, onlyHelp, err := documentationFiles(prFiles)
		if err != nil {
			return err
		}
		if !onlyHelp || !slices.ContainsFunc(help, func(path string) bool { return paths[path] }) {
			continue
		}
		if publisherOwned {
			if receiptErr != nil {
				return fmt.Errorf("read publication state for overlapping PR #%d: %w", pr.Number, receiptErr)
			}
			if !sharedRecordedImplementation && state.Plan.RelationshipBasis != "" {
				ref := relatedIssue{Number: state.Plan.IssueNumber, ID: state.Plan.IssueNodeID}
				scope, err := p.client.reviewRelatedIssueScope(ctx, ref, state.Plan.Project, current.BaseSHA)
				var hold *ReviewHold
				if err != nil && !errors.As(err, &hold) {
					return err
				}
				if err == nil && state.Plan.matchesRelationships(scope) {
					sharedRecordedImplementation = slices.ContainsFunc(implementationWithChildReviews(nil, scope.Children), isShared)
				}
			}
			if sharedRecordedImplementation {
				blocking = append(blocking, pr.Number)
			}
			continue
		}
		if row.ClosingIssuesReferences.PageInfo.HasNextPage {
			return fmt.Errorf("PR #%d closing references are incomplete", pr.Number)
		}
		for _, issue := range row.ClosingIssuesReferences.Nodes {
			if issue.Repository.NameWithOwner != p.plan.Repository || issue.Number == p.plan.IssueNumber {
				continue
			}
			covered, err := p.implementationClosedByDocumentationPR(ctx, issue, current.BaseSHA)
			if err != nil {
				return err
			}
			if slices.ContainsFunc(covered, isShared) {
				blocking = append(blocking, pr.Number)
				break
			}
		}
	}
	if len(blocking) > 0 {
		slices.Sort(blocking)
		return &ReviewHold{Reason: OverlappingDocsPR, PullRequests: slices.Compact(blocking)}
	}
	return nil
}

func (p *publisher) implementationClosedByDocumentationPR(ctx context.Context, ref documentationClosingIssue, sha string) ([]docpacket.PR, error) {
	var children []docpacket.RelatedDocumentation
	if ref.SubIssues.TotalCount > 0 {
		scope, err := p.client.reviewRelatedIssueScope(ctx, ref.relatedIssue, p.plan.Project, sha)
		if err == nil {
			return implementationWithChildReviews(scope.PRs, scope.Children), nil
		}
		var hold *ReviewHold
		if !errors.As(err, &hold) {
			return nil, err
		}
		children = scope.Children
	}
	links, err := p.client.classifyImplementationLinks(ctx, ref.Number, nil)
	if err != nil {
		return nil, err
	}
	return implementationWithChildReviews(links.PRs, children), nil
}

type documentationClosingIssue struct {
	relatedIssue
	SubIssues struct{ TotalCount int }
}

type openDocumentationPR struct {
	Number                  int
	HeadRefName             string
	HeadRepository          struct{ NameWithOwner string }
	Files                   struct{ Nodes []struct{ Path string } }
	ClosingIssuesReferences struct {
		Nodes    []documentationClosingIssue
		PageInfo struct{ HasNextPage bool }
	}
}

const manualReviewLinks = `closingIssuesReferences(first:100){
	nodes{id number repository{nameWithOwner} subIssues(first:1){totalCount}}
	pageInfo{hasNextPage}
}`

func (c *Client) openPRsForDocumentation(ctx context.Context, base, extraFields string) ([]openDocumentationPR, error) {
	query := `query($owner:String!,$repo:String!,$base:String!,$cursor:String){
		repository(owner:$owner,name:$repo){
			pullRequests(first:100,states:[OPEN],baseRefName:$base,after:$cursor){
				nodes{number headRefName headRepository{nameWithOwner} files(first:1){nodes{path}} ` + extraFields + `}
				pageInfo{hasNextPage endCursor}
			}
		}
	}`
	owner, repo, _ := strings.Cut(c.Repository, "/")
	var rows []openDocumentationPR
	var cursor any
	for {
		var data struct {
			Repository struct {
				PullRequests struct {
					Nodes    []openDocumentationPR
					PageInfo struct {
						HasNextPage bool
						EndCursor   string
					}
				}
			}
		}
		if err := c.GraphQL(ctx, query, map[string]any{"owner": owner, "repo": repo, "base": base, "cursor": cursor}, &data); err != nil {
			return nil, err
		}
		page := data.Repository.PullRequests
		rows = append(rows, page.Nodes...)
		if !page.PageInfo.HasNextPage {
			return rows, nil
		}
		if page.PageInfo.EndCursor == "" || page.PageInfo.EndCursor == cursor {
			return nil, fmt.Errorf("open pull request pagination did not advance")
		}
		cursor = page.PageInfo.EndCursor
	}
}

// A queue preview shares this snapshot. Preparation reads it again after earlier jobs may have opened PRs.
func (c *Client) pendingDocumentation(ctx context.Context) ([]Publication, error) {
	rows, err := c.openPRsForDocumentation(ctx, "main", "")
	if err != nil {
		return nil, err
	}
	var pending []Publication
	var login string
	for _, row := range rows {
		if row.HeadRepository.NameWithOwner != c.Repository || !documentationBranch.MatchString(row.HeadRefName) || len(row.Files.Nodes) == 0 || !strings.HasPrefix(row.Files.Nodes[0].Path, "help/docs/") {
			continue
		}
		if login == "" {
			login, _, err = c.configuredPublisherLogin(ctx)
			if err != nil {
				return nil, err
			}
		}
		pr, state, err := readDocumentationPR(ctx, c, row.Number, login)
		if errors.Is(err, errUnverifiedDocumentationPR) {
			continue
		}
		if err != nil {
			return nil, fmt.Errorf("read documentation PR #%d: %w", row.Number, err)
		}
		if pr.State != "open" || pr.Base.Ref != "main" || pr.Head.Ref != row.HeadRefName {
			continue
		}
		// The publisher records the PR number before it requests a review.
		if !state.Applied || state.Decision != "needed" || state.PRNumber != pr.Number || (state.Status != "awaiting-merge" && state.Status != "publishing") {
			continue
		}
		pending = append(pending, state)
	}
	return pending, nil
}

func sharedImplementationHold(plan Plan, pending []Publication) *ReviewHold {
	var blocking []int
	for _, review := range pending {
		if review.Plan.IssueNumber == plan.IssueNumber {
			continue
		}
		if slices.ContainsFunc(plan.ImplementingPRs, func(pr docpacket.PR) bool {
			return slices.ContainsFunc(review.Plan.ImplementingPRs, func(other docpacket.PR) bool {
				return pr.Number == other.Number && pr.MergeSHA == other.MergeSHA && slices.Equal(pr.Commits, other.Commits)
			})
		}) {
			blocking = append(blocking, review.PRNumber)
		}
	}
	if len(blocking) == 0 {
		return nil
	}
	slices.Sort(blocking)
	return &ReviewHold{Reason: "shared-implementation-pr", PullRequests: slices.Compact(blocking)}
}
