package docgithub

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"net/url"
	"slices"
	"sort"
	"strings"

	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/docpacket"
)

const (
	resolveDuplicate  = "duplicate"
	resolveNotPlanned = "not-planned"
)

type IntakeResolution struct {
	Kind      string                          `json:"kind"`
	Canonical *docpacket.RelatedDocumentation `json:"canonical,omitempty"`
}

func (r IntakeResolution) comment(repository string) string {
	if r.Kind == resolveNotPlanned {
		return "Documentation review is complete. GitHub records this issue as closed without plans to implement it, and no merged implementation was found."
	}
	canonical := r.Canonical
	result := fmt.Sprintf("[documentation review](https://github.com/%s/issues/%d#issuecomment-%d)", repository, canonical.Issue, canonical.CommentID)
	if canonical.PullRequest > 0 {
		result = fmt.Sprintf("merged documentation PR #%d", canonical.PullRequest)
	}
	return fmt.Sprintf("Documentation review is complete for this duplicate of #%d. See the canonical issue's %s.", canonical.Issue, result)
}

type relatedIssue struct {
	ID         string
	Number     int
	Repository struct {
		NameWithOwner string
	}
}

type issueRelationships struct {
	ID          string
	Number      int
	State       string
	StateReason string
	DuplicateOf *relatedIssue
	SubIssues   struct {
		TotalCount int
		PageInfo   struct {
			HasNextPage bool
			EndCursor   string
		}
		Nodes []relatedIssue
	}
}

func (c *Client) issueRelationships(ctx context.Context, issue issueInfo) (issueRelationships, error) {
	const identity = `id number repository{nameWithOwner}`
	const query = `query($owner:String!,$repo:String!,$number:Int!,$cursor:String){repository(owner:$owner,name:$repo){issue(number:$number){id number state stateReason duplicateOf{` + identity + `} subIssues(first:100,after:$cursor){totalCount pageInfo{hasNextPage endCursor} nodes{` + identity + `}}}}}`
	owner, repo, _ := strings.Cut(c.Repository, "/")
	var all issueRelationships
	var cursor any
	for {
		var data struct {
			Repository struct{ Issue issueRelationships }
		}
		if err := c.GraphQL(ctx, query, map[string]any{"owner": owner, "repo": repo, "number": issue.Number, "cursor": cursor}, &data); err != nil {
			return all, err
		}
		page := data.Repository.Issue
		if page.ID != issue.NodeID || page.Number != issue.Number || !strings.EqualFold(page.State, issue.State) {
			return all, fmt.Errorf("issue #%d changed while reading its documentation relationships", issue.Number)
		}
		if cursor == nil {
			all = page
		} else {
			if page.StateReason != all.StateReason || Digest(page.DuplicateOf) != Digest(all.DuplicateOf) ||
				page.SubIssues.TotalCount != all.SubIssues.TotalCount {
				return all, fmt.Errorf("issue #%d relationships changed during pagination", issue.Number)
			}
			all.SubIssues.Nodes = append(all.SubIssues.Nodes, page.SubIssues.Nodes...)
		}
		if !page.SubIssues.PageInfo.HasNextPage {
			break
		}
		next := page.SubIssues.PageInfo.EndCursor
		if next == "" || cursor == next {
			return all, fmt.Errorf("issue #%d sub-issue pagination did not advance", issue.Number)
		}
		cursor = next
	}
	if len(all.SubIssues.Nodes) != all.SubIssues.TotalCount {
		return all, fmt.Errorf("issue #%d sub-issue list is incomplete", issue.Number)
	}
	sort.Slice(all.SubIssues.Nodes, func(i, j int) bool {
		return all.SubIssues.Nodes[i].Number < all.SubIssues.Nodes[j].Number
	})
	return all, nil
}

func (c *Client) relatedIssue(ctx context.Context, ref relatedIssue) (issueInfo, error) {
	var issue issueInfo
	if err := c.Request(ctx, "GET", fmt.Sprintf("/issues/%d", ref.Number), nil, &issue); err != nil {
		return issue, err
	}
	if issue.NodeID != ref.ID || issue.Number != ref.Number || issue.PullRequest != nil {
		return issue, fmt.Errorf("related issue #%d identity changed", ref.Number)
	}
	return issue, nil
}

type relationshipEvidence struct {
	Resolution *IntakeResolution
	Children   []docpacket.RelatedDocumentation
	implementationLinks
}

func implementationWithChildReviews(prs []docpacket.PR, children []docpacket.RelatedDocumentation) []docpacket.PR {
	covered := slices.Clone(prs)
	for _, child := range children {
		covered = append(covered, child.ImplementingPRs...)
	}
	return covered
}

func (e relationshipEvidence) unverifiedDocumentation(issue int, docsPRs []int) *ReviewHold {
	hold := &ReviewHold{
		Reason: "related-documentation-unverified", Issues: []int{issue}, PullRequests: docsPRs,
		ImplementationPRs: implementationNumbers(e.PRs, nil), AmbiguousPRs: e.Ambiguous,
	}
	return hold.withReferences(e.References)
}

func (c *Client) reviewRelationships(ctx context.Context, issue issueInfo, project Project, sha string) (relationshipEvidence, error) {
	return c.reviewRelationshipScope(ctx, issue, project, sha, map[string]bool{})
}

func (c *Client) reviewRelatedIssueScope(ctx context.Context, ref relatedIssue, project Project, sha string) (relationshipEvidence, error) {
	issue, err := c.relatedIssue(ctx, ref)
	if err != nil {
		return relationshipEvidence{}, err
	}
	return c.reviewRelationships(ctx, issue, project, sha)
}

func (c *Client) reviewRelationshipScope(ctx context.Context, issue issueInfo, project Project, sha string, visiting map[string]bool) (relationshipEvidence, error) {
	var evidence relationshipEvidence
	if visiting[issue.NodeID] {
		return evidence, &ReviewHold{Reason: "cyclic-review-relationships", Issues: []int{issue.Number}}
	}
	visiting[issue.NodeID] = true
	defer delete(visiting, issue.NodeID)
	relations, err := c.issueRelationships(ctx, issue)
	if err != nil {
		return evidence, err
	}
	switch {
	case relations.StateReason == "NOT_PLANNED":
		links, err := c.classifyImplementationLinks(ctx, issue.Number, nil)
		if err != nil {
			return evidence, err
		}
		implementation := implementationNumbers(links.PRs, links.Ambiguous)
		if len(implementation) > 0 || relations.DuplicateOf != nil || len(relations.SubIssues.Nodes) > 0 || issue.State != "closed" {
			hold := &ReviewHold{Reason: "not-planned-conflicting-evidence", PullRequests: implementation}
			return evidence, hold.withReferences(links.References)
		}
		evidence.Resolution = &IntakeResolution{Kind: resolveNotPlanned}
		return evidence, nil
	case relations.StateReason == "DUPLICATE" || relations.DuplicateOf != nil:
		ref := relations.DuplicateOf
		if ref == nil || !ref.inRepository(c.Repository) || ref.ID == issue.NodeID {
			return evidence, &ReviewHold{Reason: "duplicate-unverified"}
		}
		if issue.State != "closed" || len(relations.SubIssues.Nodes) > 0 {
			return evidence, &ReviewHold{Reason: "duplicate-unverified", Issues: []int{ref.Number}}
		}
		canonical, openPRs, err := c.verifiedDocumentation(ctx, *ref, project, sha, visiting)
		if err != nil {
			return evidence, err
		}
		if canonical == nil {
			return evidence, &ReviewHold{Reason: "duplicate-awaiting-canonical", Issues: []int{ref.Number}, PullRequests: openPRs}
		}
		links, err := c.classifyImplementationLinks(ctx, issue.Number, []docpacket.RelatedDocumentation{*canonical})
		if err != nil {
			return evidence, err
		}
		prs, ambiguous := residualImplementation(links.PRs, links.Ambiguous, []docpacket.RelatedDocumentation{*canonical})
		if implementation := implementationNumbers(prs, ambiguous); len(implementation) > 0 {
			hold := &ReviewHold{Reason: "duplicate-conflicting-evidence", Issues: []int{ref.Number}, PullRequests: implementation}
			return evidence, hold.withReferences(links.References)
		}
		evidence.Resolution = &IntakeResolution{Kind: resolveDuplicate, Canonical: canonical}
		return evidence, nil
	case len(relations.SubIssues.Nodes) > 0:
		hold := &ReviewHold{Reason: "parent-awaiting-children"}
		seen := map[string]bool{issue.NodeID: true}
		for _, ref := range relations.SubIssues.Nodes {
			if !ref.inRepository(c.Repository) || seen[ref.ID] {
				return evidence, &ReviewHold{Reason: "parent-unverified-children"}
			}
			seen[ref.ID] = true
			completed, openPRs, err := c.verifiedDocumentation(ctx, ref, project, sha, visiting)
			if err != nil {
				return evidence, err
			}
			if completed == nil {
				hold.Issues = append(hold.Issues, ref.Number)
				hold.PullRequests = append(hold.PullRequests, openPRs...)
				continue
			}
			evidence.Children = append(evidence.Children, *completed)
		}
		if len(hold.Issues) > 0 {
			slices.Sort(hold.PullRequests)
			hold.PullRequests = slices.Compact(hold.PullRequests)
			return evidence, hold
		}
	}
	evidence.implementationLinks, err = c.classifyImplementationLinks(ctx, issue.Number, evidence.Children)
	if err != nil {
		return evidence, err
	}
	evidence.PRs, evidence.Ambiguous = residualImplementation(evidence.PRs, evidence.Ambiguous, evidence.Children)
	return evidence, nil
}

func implementationNumbers(prs []docpacket.PR, ambiguous []int) []int {
	numbers := append([]int{}, ambiguous...)
	for _, pr := range prs {
		numbers = append(numbers, pr.Number)
	}
	slices.Sort(numbers)
	return slices.Compact(numbers)
}

func (ref relatedIssue) inRepository(repository string) bool {
	return ref.ID != "" && ref.Number > 0 && strings.EqualFold(ref.Repository.NameWithOwner, repository)
}

func (c *Client) verifiedDocumentation(ctx context.Context, ref relatedIssue, project Project, sha string, visiting map[string]bool) (*docpacket.RelatedDocumentation, []int, error) {
	if visiting[ref.ID] {
		return nil, nil, &ReviewHold{Reason: "cyclic-review-relationships", Issues: []int{ref.Number}}
	}
	result, recordedPR, err := c.readRelatedDocumentation(ctx, ref, project, sha, visiting)
	if err != nil {
		return nil, nil, err
	}
	prs, err := linkedDocumentationPRs(ctx, c, ref.Number)
	if err != nil {
		return nil, nil, err
	}
	if recordedPR > 0 && !slices.Contains(prs, recordedPR) {
		prs = append(prs, recordedPR)
		slices.Sort(prs)
	}
	if len(prs) > 0 {
		return nil, prs, nil
	}
	return result, nil, nil
}

func (c *Client) readRelatedDocumentation(ctx context.Context, ref relatedIssue, project Project, sha string, visiting map[string]bool) (*docpacket.RelatedDocumentation, int, error) {
	issue, err := c.relatedIssue(ctx, ref)
	if err != nil {
		return nil, 0, err
	}
	login, _, err := c.configuredPublisherLogin(ctx)
	if err != nil {
		return nil, 0, err
	}
	publisher, err := c.API.User(ctx, login)
	if err != nil {
		return nil, 0, err
	}
	if publisher.ID <= 0 || !strings.EqualFold(publisher.Login, login) {
		return nil, 0, fmt.Errorf("configured documentation publisher identity is unavailable")
	}
	comments, err := c.API.List(ctx, fmt.Sprintf("/issues/%d/comments", ref.Number), "")
	if err != nil {
		return nil, 0, err
	}
	var latest Publication
	var commentID int64
	for _, raw := range comments {
		var comment issueComment
		if err := json.Unmarshal(raw, &comment); err != nil {
			return nil, 0, err
		}
		if !strings.EqualFold(comment.User.Login, login) || comment.User.ID != publisher.ID ||
			!strings.HasPrefix(comment.Body, "<!-- qip-docs:") {
			continue
		}
		state, err := readPublicationRecord(comment.Body, c.Repository, ref.Number)
		if err != nil {
			return nil, 0, err
		}
		if state.Status != "superseded" && comment.ID > commentID {
			latest, commentID = state, comment.ID
		}
	}
	if latest.Plan == nil {
		manual, err := c.readManualDocumentation(ctx, issue, project, sha, visiting)
		return manual, 0, err
	}
	p := *latest.Plan
	if p.IssueNodeID != issue.NodeID || p.IssueTitle != issue.Title || p.IssueBodyHash != Digest(issue.Body) ||
		p.Project.ID != project.ID || p.Project.Number != project.Number || p.DefaultBranch != "main" ||
		!latest.Applied || latest.CandidateDigest == "" {
		return nil, 0, nil
	}
	ancestor := p.BaseSHA
	documentationMerge := ""
	if latest.PRNumber > 0 {
		pr, state, err := readDocumentationPR(ctx, c, latest.PRNumber, login)
		if err != nil {
			return nil, 0, err
		}
		if state.PlanID != latest.PlanID {
			return nil, 0, fmt.Errorf("documentation PR #%d belongs to another review", latest.PRNumber)
		}
		if pr.State == "open" {
			return nil, pr.Number, nil
		}
		if !pr.Merged || latest.Status != "completed" || latest.Decision != "needed" || latest.MergedHeadSHA != pr.Head.SHA {
			return nil, 0, nil
		}
		if err := verifyDocumentationHead(ctx, c, pr, latest.CommitSHA); err != nil {
			return nil, 0, err
		}
		ancestor, err = c.documentationMergeCommit(ctx, pr)
		if err != nil {
			return nil, 0, err
		}
		documentationMerge = ancestor
	} else if latest.Decision != "no_change" || latest.CommitSHA != "" || latest.PRAttempted {
		return nil, 0, nil
	}
	if latest.Status != "completed" || issue.State != "closed" {
		return nil, 0, nil
	}
	membership, status, err := c.project(ctx, issue.NodeID, project.ID, project.Number)
	if errors.Is(err, errOutsideProject) || errors.Is(err, errArchivedItem) {
		return nil, 0, nil
	}
	if err != nil {
		return nil, 0, err
	}
	if membership.ItemID != p.Project.ItemID || membership.StatusFieldID != p.Project.StatusFieldID || status != project.DoneOptionID {
		return nil, 0, nil
	}
	if err := c.verifyAncestor(ctx, ancestor, sha); err != nil {
		return nil, 0, err
	}
	relationships, err := c.reviewRelationshipScope(ctx, issue, project, sha, visiting)
	var hold *ReviewHold
	if errors.As(err, &hold) && hold.Reason != "cyclic-review-relationships" && len(hold.AmbiguousPRs) == 0 {
		return nil, 0, nil
	}
	if err != nil {
		return nil, 0, err
	}
	if p.Resolution == nil && len(relationships.Ambiguous) > 0 {
		var docsPRs []int
		if latest.PRNumber > 0 {
			docsPRs = []int{latest.PRNumber}
		}
		return nil, 0, relationships.unverifiedDocumentation(ref.Number, docsPRs)
	}
	if !p.matchesRelationships(relationships) {
		return nil, 0, nil
	}
	if p.Resolution == nil && Digest(relationships.PRs) != Digest(p.ImplementingPRs) {
		return nil, 0, nil
	}
	covered := implementationWithChildReviews(p.ImplementingPRs, relationships.Children)
	if relationships.Resolution != nil && relationships.Resolution.Canonical != nil {
		covered = append(covered, relationships.Resolution.Canonical.ImplementingPRs...)
	}
	return &docpacket.RelatedDocumentation{
		Issue: ref.Number, PlanID: p.ID, CommentID: commentID, PullRequest: latest.PRNumber, MergeSHA: documentationMerge,
		ImplementingPRs: covered, Decision: latest.Decision, Title: p.IssueTitle, Result: latest.completedComment(),
		AssessmentBaseSHA: p.BaseSHA,
	}, 0, nil
}

func (c *Client) verifyAncestor(ctx context.Context, ancestor, tip string) error {
	found, err := c.commitIsAncestor(ctx, ancestor, tip)
	if err != nil {
		return err
	}
	if !found {
		return fmt.Errorf("commit %s is not on the default branch", ancestor)
	}
	return nil
}

func (c *Client) commitIsAncestor(ctx context.Context, ancestor, tip string) (bool, error) {
	if ancestor == tip {
		return true, nil
	}
	var compare struct{ Status string }
	if err := c.Request(ctx, "GET", "/compare/"+url.PathEscape(ancestor)+"..."+url.PathEscape(tip), nil, &compare); err != nil {
		return false, err
	}
	return compare.Status == "ahead" || compare.Status == "identical", nil
}

func relationSkipMessage(reason string) string {
	switch reason {
	case "not-planned-conflicting-evidence":
		return "The issue was closed as not planned, but the issue relationships or linked merged pull requests need a maintainer's review."
	case "duplicate-unverified":
		return "GitHub does not provide an eligible canonical issue for this duplicate. Check its current duplicate relationship."
	case "duplicate-awaiting-canonical":
		return "Wait for the canonical issue's documentation review to complete before reviewing this duplicate."
	case "duplicate-conflicting-evidence":
		return "The duplicate has linked implementation outside the verified canonical review. Check the listed pull requests before completing documentation review."
	case "parent-awaiting-children":
		return "Wait for the listed child issues to finish documentation review before assessing the remaining parent scope."
	case "parent-unverified-children":
		return "Check the parent issue's child relationships before assessing the remaining documentation scope."
	case "cyclic-review-relationships":
		return "Check the issue relationships. Completing this documentation review would depend on its own result."
	case "related-documentation-unverified":
		return "Check whether the related documentation pull request covers the current issue and its implementation."
	default:
		return ""
	}
}
