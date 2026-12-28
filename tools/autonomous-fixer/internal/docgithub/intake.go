package docgithub

import (
	"context"
	"errors"
	"fmt"
	"net/url"
	"path"
	"sort"
	"strings"

	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/docpacket"
)

var (
	errIncompleteClosingPRs  = errors.New("incomplete pull request associations for closing commit")
	errAmbiguousClosingPRs   = errors.New("multiple pull requests merged closing commit")
	errImplementationChanged = errors.New("implementing pull requests changed or require review")
	errStaleBase             = errors.New("default branch changed; refresh documentation assessment")
	ErrRefreshBeforeWrite    = fmt.Errorf("no documentation result published: %w", errStaleBase)
	errNoImplementation      = errors.New("no unambiguous merged implementing pull request found")
	errNotInDocReview        = errors.New("issue is not in In doc review")
	errOutsideProject        = errors.New("issue is outside the configured documentation project")
	errArchivedItem          = errors.New("documentation project item is archived")
)

type Prepared struct {
	Plan        Plan            `json:"plan"`
	Issue       docpacket.Issue `json:"issue"`
	Complete    bool            `json:"complete"`
	Limitations []string        `json:"limitations"`
	Excluded    []int           `json:"excluded_documentation_or_test_prs"`
	Ambiguous   []int           `json:"ambiguous_referenced_prs"`
	references  []pullRequestReference
}
type issueInfo struct {
	Number      int    `json:"number"`
	NodeID      string `json:"node_id"`
	Title       string `json:"title"`
	Body        string `json:"body"`
	HTMLURL     string `json:"html_url"`
	State       string `json:"state"`
	PullRequest any    `json:"pull_request"`
}

func (c *Client) head(ctx context.Context, branch string) (string, error) {
	var data struct {
		Object struct {
			SHA string `json:"sha"`
		} `json:"object"`
	}
	err := c.Request(ctx, "GET", "/git/ref/heads/"+url.PathEscape(branch), nil, &data)
	if err == nil && len(data.Object.SHA) != 40 {
		err = fmt.Errorf("GitHub returned no branch head")
	}
	return data.Object.SHA, err
}

func (c *Client) defaultBranchHead(ctx context.Context) (string, error) {
	var repo struct {
		DefaultBranch string `json:"default_branch"`
	}
	if err := c.Request(ctx, "GET", "", nil, &repo); err != nil {
		return "", err
	}
	if repo.DefaultBranch != "main" {
		return "", fmt.Errorf("documentation packet builder currently supports main only")
	}
	return c.head(ctx, repo.DefaultBranch)
}

func (c *Client) project(ctx context.Context, node, projectID string, number int) (Project, string, error) {
	membership, err := c.projectMembership(ctx, node, projectID, number)
	p := Project{ID: membership.id, ItemID: membership.item, StatusFieldID: membership.field, ReviewStatus: "In doc review", DoneStatus: "Done"}
	p.ReviewOptionID, p.DoneOptionID = membership.options[p.ReviewStatus], membership.options[p.DoneStatus]
	if err != nil && !errors.Is(err, errOutsideProject) {
		return p, "", err
	}
	if p.StatusFieldID == "" || p.ReviewOptionID == "" || p.DoneOptionID == "" {
		return p, "", fmt.Errorf("required project statuses are absent")
	}
	return p, membership.status, err
}

type projectMembership struct {
	id, item, field, status string
	options                 map[string]string
}

func (c *Client) projectMembership(ctx context.Context, node, projectID string, number int) (projectMembership, error) {
	var result struct {
		Repository struct {
			Owner struct {
				Project struct {
					ID     string `json:"id"`
					Fields struct {
						Nodes []struct {
							ID, Name string
							Options  []struct{ ID, Name string }
						}
						PageInfo struct{ HasNextPage bool }
					} `json:"fields"`
				} `json:"projectV2"`
			} `json:"owner"`
		} `json:"repository"`
		Node struct {
			ProjectItems struct {
				Nodes []struct {
					ID         string
					IsArchived bool
					Project    struct{ ID string }
					Status     struct {
						OptionID string `json:"optionId"`
						Field    struct{ ID string }
					} `json:"fieldValueByName"`
				}
				PageInfo struct{ HasNextPage bool }
			} `json:"projectItems"`
		} `json:"node"`
	}
	query := `query($owner:String!,$repo:String!,$number:Int!,$node:ID!){repository(owner:$owner,name:$repo){owner{... on ProjectV2Owner{projectV2(number:$number){id fields(first:100){pageInfo{hasNextPage} nodes{... on ProjectV2SingleSelectField{id name options{id name}}}}}}}} node(id:$node){... on Issue{projectItems(first:100){pageInfo{hasNextPage} nodes{id isArchived project{id} fieldValueByName(name:"Status"){... on ProjectV2ItemFieldSingleSelectValue{optionId field{... on ProjectV2SingleSelectField{id}}}}}}}}}`
	owner, repo, _ := strings.Cut(c.Repository, "/")
	if err := c.projectGraphQL(ctx, query, map[string]any{"owner": owner, "repo": repo, "number": number, "node": node}, &result); err != nil {
		return projectMembership{}, err
	}
	membership := projectMembership{id: result.Repository.Owner.Project.ID, options: make(map[string]string)}
	if membership.id == "" || projectID != "" && membership.id != projectID || result.Repository.Owner.Project.Fields.PageInfo.HasNextPage || result.Node.ProjectItems.PageInfo.HasNextPage {
		return membership, fmt.Errorf("project identity or membership retrieval is incomplete")
	}
	for _, field := range result.Repository.Owner.Project.Fields.Nodes {
		if field.Name == "Status" {
			membership.field = field.ID
			for _, option := range field.Options {
				membership.options[option.Name] = option.ID
			}
		}
	}
	for _, item := range result.Node.ProjectItems.Nodes {
		if item.Project.ID != membership.id {
			continue
		}
		if item.IsArchived {
			return membership, errArchivedItem
		}
		if membership.item != "" {
			return membership, fmt.Errorf("duplicate project membership")
		}
		membership.item, membership.status = item.ID, item.Status.OptionID
		if item.Status.Field.ID != membership.field {
			return membership, fmt.Errorf("project status field differs")
		}
	}
	if membership.item == "" {
		return membership, errOutsideProject
	}
	return membership, nil
}

type linkedPR struct {
	closesIssue, shared     bool
	ChangedFiles            int
	Number                  int
	Title                   string
	BodyText                string
	Merged                  bool
	State                   string
	BaseRefName             string
	MergeCommit             struct{ OID, Message string }
	Repository              struct{ NameWithOwner string }
	ClosingIssuesReferences struct {
		Nodes    []struct{ ID string }
		PageInfo struct{ HasNextPage bool }
	}
}

func (pr linkedPR) mergedIntoMain(repository string) bool {
	return pr.Number > 0 && pr.Merged && pr.BaseRefName == "main" && pr.Repository.NameWithOwner == repository
}

func (pr linkedPR) forIssue(id string, number int, closer bool) linkedPR {
	pr.closesIssue = closer
	pr.shared = pr.ClosingIssuesReferences.PageInfo.HasNextPage || len(pr.ClosingIssuesReferences.Nodes) > 1
	for _, link := range pr.ClosingIssuesReferences.Nodes {
		if link.ID != "" && link.ID == id {
			pr.closesIssue = true
		} else if id != "" {
			pr.shared = true
		}
	}
	// A squash message can name another issue even when GitHub only lists this one.
	for _, n := range mergeClosingIssues(pr.MergeCommit.Message, pr.Repository.NameWithOwner) {
		if n != number {
			pr.shared = true
		}
	}
	return pr
}

func (pr linkedPR) implementationScope(commits []string, sharedWithChild bool) docpacket.PR {
	scope := docpacket.PR{Number: pr.Number, MergeSHA: pr.MergeCommit.OID, Target: pr.BaseRefName}
	if !pr.closesIssue || pr.shared || sharedWithChild {
		scope.Commits = commits
	}
	return scope
}

type issueCloser struct {
	linkedPR
	OID                    string
	AssociatedPullRequests struct {
		Nodes    []linkedPR
		PageInfo struct{ HasNextPage bool }
	}
}

func (closer issueCloser) implementingPR(repository string) (linkedPR, error) {
	if closer.OID == "" {
		return closer.linkedPR, nil
	}
	var match linkedPR
	if closer.Repository.NameWithOwner != repository || !validCommitSHA.MatchString(closer.OID) {
		return match, nil
	}
	if closer.AssociatedPullRequests.PageInfo.HasNextPage {
		return match, fmt.Errorf("%w %s", errIncompleteClosingPRs, closer.OID)
	}
	for _, pr := range closer.AssociatedPullRequests.Nodes {
		if !pr.mergedIntoMain(repository) || pr.MergeCommit.OID != closer.OID {
			continue
		}
		if match.Number != 0 && match.Number != pr.Number {
			return linkedPR{}, fmt.Errorf("%w %s", errAmbiguousClosingPRs, closer.OID)
		}
		match = pr
	}
	return match, nil
}

func (c *Client) linkedReferences(ctx context.Context, number int) (map[int]linkedPR, error) {
	cursor := any(nil)
	refs := map[int]linkedPR{}
	// GitHub charges for nested PR connections on every requested timeline item.
	const query = `query($owner:String!,$repo:String!,$number:Int!,$cursor:String){
		repository(owner:$owner,name:$repo){issue(number:$number){
			id
			closedByPullRequestsReferences(first:100,includeClosedPrs:true){pageInfo{hasNextPage} nodes{...linkedPR}}
			timelineItems(first:20,after:$cursor,itemTypes:[CROSS_REFERENCED_EVENT,CLOSED_EVENT]){
				pageInfo{hasNextPage endCursor}
				nodes{
					... on CrossReferencedEvent{source{...linkedPR}}
					... on ClosedEvent{closer{
						...linkedPR
						... on Commit{oid repository{nameWithOwner} associatedPullRequests(first:10){pageInfo{hasNextPage} nodes{...linkedPR}}}
					}}
				}
			}
		}}
	}
	fragment linkedPR on PullRequest {
		number title bodyText changedFiles merged state baseRefName repository{nameWithOwner} mergeCommit{oid message}
		closingIssuesReferences(first:100){nodes{id} pageInfo{hasNextPage}}
	}`
	for {
		var data struct {
			Repository struct {
				Issue struct {
					ID                             string
					ClosedByPullRequestsReferences struct {
						PageInfo struct{ HasNextPage bool }
						Nodes    []linkedPR
					}
					TimelineItems struct {
						PageInfo struct {
							HasNextPage bool
							EndCursor   string
						}
						Nodes []struct {
							Source linkedPR
							Closer issueCloser
						}
					}
				}
			}
		}
		parts := strings.Split(c.Repository, "/")
		if err := c.GraphQL(ctx, query, map[string]any{"owner": parts[0], "repo": parts[1], "number": number, "cursor": cursor}, &data); err != nil {
			return nil, err
		}
		issue := data.Repository.Issue
		if cursor == nil {
			if issue.ClosedByPullRequestsReferences.PageInfo.HasNextPage {
				return nil, fmt.Errorf("closing pull requests for issue #%d are incomplete", number)
			}
			// A closing commit can leave the PR out of both timeline event types.
			for _, pr := range issue.ClosedByPullRequestsReferences.Nodes {
				if !pr.mergedIntoMain(c.Repository) {
					continue
				}
				pr = pr.forIssue(issue.ID, number, false)
				if pr.closesIssue {
					refs[pr.Number] = pr
				} else if pr.ClosingIssuesReferences.PageInfo.HasNextPage {
					return nil, fmt.Errorf("PR #%d closing references are incomplete", pr.Number)
				}
			}
		}
		items := issue.TimelineItems
		for _, event := range items.Nodes {
			pr, err := event.Closer.implementingPR(c.Repository)
			if err != nil {
				return nil, err
			}
			isCloser := pr.Number > 0
			if !isCloser {
				pr = event.Source
			}
			if pr.Number <= 0 || pr.Repository.NameWithOwner != c.Repository {
				continue
			}
			pr = pr.forIssue(issue.ID, number, isCloser || refs[pr.Number].closesIssue)
			refs[pr.Number] = pr
			if !pr.closesIssue && pr.ClosingIssuesReferences.PageInfo.HasNextPage {
				return nil, fmt.Errorf("PR #%d closing references are incomplete", pr.Number)
			}
		}
		if !items.PageInfo.HasNextPage {
			break
		}
		if items.PageInfo.EndCursor == "" || items.PageInfo.EndCursor == cursor {
			return nil, fmt.Errorf("issue timeline pagination did not advance")
		}
		cursor = items.PageInfo.EndCursor
	}
	return refs, nil
}

type implementationLinks struct {
	PRs          []docpacket.PR
	Excluded     []int
	Ambiguous    []int
	References   []pullRequestReference
	Supplemental []SupplementalPR
}

func (c *Client) classifyImplementationLinks(ctx context.Context, number int, related []docpacket.RelatedDocumentation) (implementationLinks, error) {
	refs, err := c.linkedReferences(ctx, number)
	if err != nil {
		return implementationLinks{}, err
	}
	scoped, err := c.scopedReferences(ctx, number)
	if err != nil {
		return implementationLinks{}, err
	}
	shared := map[int]bool{}
	for _, review := range related {
		for _, pr := range review.ImplementingPRs {
			shared[pr.Number] = true
		}
	}
	for n, match := range scoped {
		if previous, ok := refs[n]; ok && previous.MergeCommit.OID != match.PR.MergeCommit.OID {
			return implementationLinks{}, fmt.Errorf("GitHub returned inconsistent merge commits for PR #%d", n)
		}
		if _, ok := refs[n]; !ok {
			refs[n] = match.PR
		}
	}
	numbers := []int{}
	for n := range refs {
		numbers = append(numbers, n)
	}
	sort.Ints(numbers)
	selected := []docpacket.PR{}
	excluded := []int{}
	ambiguous := []int{}
	var supplemental []SupplementalPR
	mention := issueMentionPattern(c.Repository, number)
	for _, n := range numbers {
		pr := refs[n]
		if !pr.Merged || pr.BaseRefName != "main" {
			continue
		}
		selectedPR := pr.implementationScope(scoped[n].Commits, shared[n])
		useScope := len(selectedPR.Commits) > 0
		paths := []string{fmt.Sprintf("/pulls/%d/files", n)}
		collection := ""
		if useScope {
			paths = nil
			collection = "files"
			for _, sha := range selectedPR.Commits {
				paths = append(paths, "/commits/"+sha)
			}
		}
		completeListing := pr.ChangedFiles > 0
		production := false
		includesTests := false
		implementation := pr.closesIssue || useScope
		agentOnly := true
		for _, path := range paths {
			files, err := c.API.List(ctx, path, collection)
			if err != nil {
				return implementationLinks{}, err
			}
			if !implementation && pr.ChangedFiles > 0 && len(files) != pr.ChangedFiles {
				completeListing = false
				agentOnly = false
				production = true
				break
			}
			agentOnly = agentOnly && len(files) > 0 && (implementation || len(files) == pr.ChangedFiles)
			for _, raw := range files {
				names, err := changedFileNames(raw)
				if err != nil {
					return implementationLinks{}, fmt.Errorf("read changed file for PR #%d: %w", n, err)
				}
				for _, name := range names {
					agentOnly = agentOnly && agentInstructionPath(name)
					isTest := strings.HasPrefix(name, "e2e/") || strings.Contains("/"+name, "/src/test/") || strings.Contains("/"+name, "/tests/")
					includesTests = includesTests || isTest
					nonProduct := strings.HasPrefix(name, "help/") || strings.HasSuffix(strings.ToLower(name), ".md") || isTest || strings.HasPrefix(name, ".apm/")
					fixerMention := !implementation && fixerPath(name)
					if !nonProduct && !fixerMention {
						production = true
					}
				}
			}
		}
		if agentOnly {
			production = implementation
		}
		if !production && !(includesTests && implementation) {
			excluded = append(excluded, n)
			continue
		}
		if !implementation || (shared[n] && !useScope) {
			ambiguous = append(ambiguous, n)
			if !implementation && completeListing && validCommitSHA.MatchString(pr.MergeCommit.OID) {
				if excerpt := supplementalExcerpt(pr, mention); excerpt != "" {
					supplemental = append(supplemental, SupplementalPR{
						Number: n, MergeSHA: pr.MergeCommit.OID,
						Title: limitReferenceText(referenceLine(pr.Title), prTitleLimit), Excerpt: excerpt,
					})
				}
			}
			continue
		}
		selected = append(selected, selectedPR)
	}
	result := implementationLinks{PRs: selected, Excluded: excluded, Ambiguous: ambiguous, Supplemental: supplemental}
	if len(excluded) > 0 || len(ambiguous) > 0 {
		for _, unresolved := range [][]int{excluded, ambiguous} {
			for _, n := range unresolved {
				result.References = append(result.References, describePullRequest(refs[n], number, mention))
			}
		}
	}
	return result, nil
}

func agentInstructionPath(name string) bool {
	switch path.Base(name) {
	case "AGENTS.md", "CLAUDE.md":
		return true
	}
	switch name {
	case "apm.yml", "apm.lock.yaml":
		return true
	}
	for _, prefix := range []string{".agents/", ".apm/", ".claude/", ".codex/", ".cursor/"} {
		if strings.HasPrefix(name, prefix) {
			return true
		}
	}
	return false
}

func residualImplementation(prs []docpacket.PR, ambiguous []int, related []docpacket.RelatedDocumentation) ([]docpacket.PR, []int) {
	if len(related) == 0 {
		return prs, ambiguous
	}
	covered := map[int]bool{}
	fullyCovered := map[int]bool{}
	coveredCommits := map[string]bool{}
	for _, child := range related {
		for _, pr := range child.ImplementingPRs {
			covered[pr.Number] = true
			if len(pr.Commits) == 0 {
				fullyCovered[pr.Number] = true
			}
			for _, sha := range pr.Commits {
				coveredCommits[sha] = true
			}
		}
	}
	residual := []docpacket.PR{}
	for _, pr := range prs {
		if !covered[pr.Number] {
			residual = append(residual, pr)
			continue
		}
		if len(pr.Commits) == 0 {
			if !fullyCovered[pr.Number] {
				residual = append(residual, pr)
			}
			continue
		}
		commits := []string{}
		for _, sha := range pr.Commits {
			if !coveredCommits[sha] {
				commits = append(commits, sha)
			}
		}
		if len(commits) > 0 {
			pr.Commits = commits
			residual = append(residual, pr)
		}
	}
	unresolved := []int{}
	for _, number := range ambiguous {
		if !fullyCovered[number] {
			unresolved = append(unresolved, number)
		}
	}
	return residual, unresolved
}

func Prepare(ctx context.Context, c *Client, number, projectNumber int) (Prepared, error) {
	return prepare(ctx, c, number, projectNumber, "")
}

func prepare(ctx context.Context, c *Client, number, projectNumber int, sha string) (Prepared, error) {
	out := Prepared{Complete: true, Limitations: []string{}}
	var issue issueInfo
	if err := c.Request(ctx, "GET", fmt.Sprintf("/issues/%d", number), nil, &issue); err != nil {
		return out, err
	}
	if issue.Number != number || issue.NodeID == "" || issue.PullRequest != nil {
		return out, fmt.Errorf("documentation intake requires an issue")
	}
	if sha == "" {
		head, err := c.defaultBranchHead(ctx)
		if err != nil {
			return out, err
		}
		sha = head
	}
	project, status, err := c.project(ctx, issue.NodeID, "", projectNumber)
	if err != nil {
		return out, err
	}
	if status != project.ReviewOptionID {
		return out, errNotInDocReview
	}
	project.Number = projectNumber
	relationships, err := c.reviewRelationships(ctx, issue, project, sha)
	if err != nil {
		return out, err
	}
	prs, ambiguous := relationships.PRs, relationships.Ambiguous
	out.Excluded = relationships.Excluded
	out.references = relationships.References
	if len(prs) == 0 && relationships.Resolution == nil && len(relationships.Children) == 0 {
		if len(ambiguous) > 0 {
			hold := &ReviewHold{Reason: "ambiguous-implementations", PullRequests: ambiguous}
			return out, hold.withReferences(out.references)
		}
		return out, errNoImplementation
	}
	out.Issue = docpacket.Issue{Number: number, Title: issue.Title, Body: issue.Body, URL: issue.HTMLURL, PRs: prs, RelatedDocumentation: relationships.Children}
	out.Plan = Plan{Version: "docs-plan-v2", IssueState: issue.State, Repository: c.Repository, IssueNumber: number, IssueNodeID: issue.NodeID, IssueTitle: issue.Title, IssueBodyHash: Digest(issue.Body), DefaultBranch: "main", BaseSHA: sha, Project: project, ImplementingPRs: prs, Resolution: relationships.Resolution, RelatedDocumentation: relationships.Children}
	if len(ambiguous) > 0 {
		out.Complete = false
		out.Plan.SupplementalPRs = relationships.supplementalForReview()
		if len(out.Plan.SupplementalPRs) == 0 {
			out.Ambiguous = ambiguous
			out.Limitations = append(out.Limitations, fmt.Sprintf("Referenced production PRs require relationship review: %v.", ambiguous))
		}
		for _, pr := range out.Plan.SupplementalPRs {
			out.Limitations = append(out.Limitations, fmt.Sprintf("Review supplemental PR #%d (%s). Issue mention: %s", pr.Number, pr.Title, pr.Excerpt))
		}
	}
	out.Plan.compactRelationshipEvidence()
	out.Plan.ID = Digest(out.Plan)
	if err := out.Plan.Validate(); err != nil {
		return out, err
	}
	if hold := out.Plan.CheckPublicationSize(); hold != nil {
		return out, hold
	}
	return out, nil
}
func Revalidate(ctx context.Context, c *Client, p Plan) (Current, error) {
	return revalidate(ctx, c, p, func(head string) error {
		if head != p.BaseSHA {
			return errStaleBase
		}
		return nil
	})
}
func RevalidateMerged(ctx context.Context, c *Client, p Plan, mergeSHA string) (Current, error) {
	return revalidate(ctx, c, p, func(head string) error {
		return c.verifyAncestor(ctx, mergeSHA, head)
	})
}
func revalidate(ctx context.Context, c *Client, p Plan, checkHead func(string) error) (Current, error) {
	var current Current
	if err := p.Validate(); err != nil {
		return current, err
	}
	if p.Repository != c.Repository {
		return current, fmt.Errorf("repository changed")
	}
	var issue issueInfo
	if err := c.Request(ctx, "GET", fmt.Sprintf("/issues/%d", p.IssueNumber), nil, &issue); err != nil {
		return current, err
	}
	if issue.Number != p.IssueNumber || issue.NodeID != p.IssueNodeID || issue.PullRequest != nil {
		return current, fmt.Errorf("issue identity changed")
	}
	if issue.Title != p.IssueTitle || Digest(issue.Body) != p.IssueBodyHash {
		return current, fmt.Errorf("issue requirements changed")
	}
	current.IssueState = issue.State
	if p.IssueState == "closed" && issue.State != "closed" {
		return current, fmt.Errorf("issue reopened after documentation preparation")
	}
	project, status, err := c.project(ctx, p.IssueNodeID, p.Project.ID, p.Project.Number)
	if err != nil {
		return current, err
	}
	if project.ItemID != p.Project.ItemID || project.StatusFieldID != p.Project.StatusFieldID || project.ReviewOptionID != p.Project.ReviewOptionID || project.DoneOptionID != p.Project.DoneOptionID {
		return current, fmt.Errorf("project configuration changed")
	}
	current.ProjectStatus = status
	if status != p.Project.ReviewOptionID && status != p.Project.DoneOptionID {
		return current, fmt.Errorf("issue moved out of documentation review")
	}
	sha, err := c.head(ctx, p.DefaultBranch)
	if err != nil {
		return current, err
	}
	current.BaseSHA = sha
	if err := checkHead(sha); err != nil {
		return current, err
	}
	project.Number = p.Project.Number
	relationships, err := c.reviewRelationships(ctx, issue, project, sha)
	if err != nil {
		var hold *ReviewHold
		if errors.As(err, &hold) {
			return current, fmt.Errorf("%w: %w", errStaleRelationships, hold)
		}
		return current, err
	}
	if !p.matchesRelationships(relationships) {
		return current, errStaleRelationships
	}
	if p.Resolution != nil {
		return current, nil
	}
	if !p.matchesSupplemental(relationships) || Digest(relationships.PRs) != Digest(p.ImplementingPRs) {
		return current, errImplementationChanged
	}
	current.implementingPRs = implementationWithChildReviews(relationships.PRs, relationships.Children)
	return current, nil
}
