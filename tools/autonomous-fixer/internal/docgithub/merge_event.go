package docgithub

import (
	"context"
	"encoding/json"
	"fmt"
	"regexp"
	"slices"
	"strings"

	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/docpacket"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/fixer"
)

type DocumentationMergeEvent struct {
	Action      string           `json:"action"`
	Repository  fixer.Repository `json:"repository"`
	PullRequest pullRequest      `json:"pull_request"`
}

type DocumentationMergeRoute struct {
	Issue  int    `json:"issue"`
	PlanID string `json:"plan_id"`
}

type documentationMerge struct {
	pr          pullRequest
	publication Publication
}

func readDocumentationMerge(ctx context.Context, c *Client, event DocumentationMergeEvent, publisherLogin string) (documentationMerge, error) {
	hook := event.PullRequest
	branch := event.Repository.DefaultBranch
	if event.Action != "closed" || !hook.Merged || hook.State != "closed" || hook.Number <= 0 ||
		event.Repository.FullName != c.Repository || branch == "" || hook.Base.Ref != branch ||
		hook.Head.Repo.FullName != c.Repository || hook.Base.Repo.FullName != c.Repository ||
		!documentationBranch.MatchString(hook.Head.Ref) || !validCommitSHA.MatchString(hook.Head.SHA) ||
		publisherLogin == "" || !strings.EqualFold(hook.User.Login, publisherLogin) {
		return documentationMerge{}, fmt.Errorf("event is not a merged default-branch documentation pull request")
	}
	var repo fixer.Repository
	if err := c.Request(ctx, "GET", "", nil, &repo); err != nil {
		return documentationMerge{}, err
	}
	if repo.FullName != c.Repository || repo.DefaultBranch != branch {
		return documentationMerge{}, fmt.Errorf("documentation merge does not target the current default branch")
	}
	pr, publication, err := readDocumentationPR(ctx, c, hook.Number, publisherLogin)
	if err != nil {
		return documentationMerge{}, err
	}
	if !pr.Merged || pr.State != "closed" || pr.Head.SHA != hook.Head.SHA ||
		pr.Head.Ref != hook.Head.Ref || pr.Base.Ref != branch {
		return documentationMerge{}, fmt.Errorf("GitHub pull request differs from the documentation merge event")
	}
	if !publication.Applied || publication.Decision != "needed" || publication.PRNumber != pr.Number {
		return documentationMerge{}, fmt.Errorf("merged documentation pull request has no confirmed publication")
	}
	return documentationMerge{pr: pr, publication: publication}, nil
}

func RouteDocumentationMerge(ctx context.Context, c *Client, event DocumentationMergeEvent, publisherLogin string) (DocumentationMergeRoute, error) {
	merge, err := readDocumentationMerge(ctx, c, event, publisherLogin)
	if err != nil {
		return DocumentationMergeRoute{}, err
	}
	if err = verifyDocumentationHead(ctx, c, merge.pr, merge.publication); err != nil {
		return DocumentationMergeRoute{}, err
	}
	if _, err = c.documentationMergeCommit(ctx, merge.pr); err != nil {
		return DocumentationMergeRoute{}, err
	}
	return DocumentationMergeRoute{Issue: merge.publication.Plan.IssueNumber, PlanID: merge.publication.PlanID}, nil
}

func ReconcileDocumentationMerge(ctx context.Context, c *Client, event DocumentationMergeEvent, route DocumentationMergeRoute) (Publication, error) {
	if err := authorizeDocsEnabled(ctx, c); err != nil {
		return Publication{}, err
	}
	identity, err := authorizePublisher(ctx, c)
	if err != nil {
		return Publication{}, err
	}
	merge, err := readDocumentationMerge(ctx, c, event, identity.Login)
	if err != nil {
		return Publication{}, err
	}
	plan := *merge.publication.Plan
	if plan.IssueNumber != route.Issue || plan.ID != route.PlanID {
		return Publication{}, fmt.Errorf("documentation merge differs from the admitted issue and plan")
	}
	return reconcile(ctx, c, plan, true, &merge)
}

func DiscoverMerged(ctx context.Context, c *Client, actions *fixer.GitHubClient, project int, event DocumentationMergeEvent) (ScheduleReport, error) {
	report := ScheduleReport{Eligible: []ScheduleCandidate{}, Skipped: []ScheduleSkip{}}
	hook := event.PullRequest
	if event.Action != "closed" || !hook.Merged || hook.Number <= 0 ||
		event.Repository.FullName != c.Repository || hook.Base.Repo.FullName != c.Repository ||
		hook.Base.Ref == "" || hook.Base.Ref != event.Repository.DefaultBranch ||
		strings.HasPrefix(hook.Head.Ref, "agent/docs/") {
		return report, fmt.Errorf("expected a merged implementation PR on the default branch")
	}
	issues, err := c.mergeIssues(ctx, hook)
	if err != nil || len(issues) == 0 {
		return report, err
	}
	return discoverIssues(ctx, c, actions, project, issues, report, hook.Number)
}

var repeatedClosingKeyword = regexp.MustCompile(`,[ \t]*(` + closingPrefix + `)`)

func (c *Client) mergeIssues(ctx context.Context, hook pullRequest) ([]int, error) {
	const query = `query($owner:String!,$repo:String!,$number:Int!){
		repository(owner:$owner,name:$repo){
			pullRequest(number:$number){
				number merged baseRefName baseRefOid headRefOid mergeCommit{message}
				closingIssuesReferences(first:100){nodes{number repository{nameWithOwner}} pageInfo{hasNextPage}}
				commits(first:100){totalCount nodes{commit{message}}}
			}
		}
	}`
	type commitRecord struct{ Commit struct{ Message string } }
	var data struct {
		Repository struct {
			PullRequest struct {
				Number                              int
				Merged                              bool
				BaseRefName, BaseRefOID, HeadRefOID string
				MergeCommit                         struct{ Message string }
				ClosingIssuesReferences             struct {
					Nodes []struct {
						Number     int
						Repository struct{ NameWithOwner string }
					}
					PageInfo struct{ HasNextPage bool }
				}
				Commits struct {
					Nodes      []commitRecord
					TotalCount int
				}
			}
		}
	}
	owner, repo, _ := strings.Cut(c.Repository, "/")
	if err := c.GraphQL(ctx, query, map[string]any{"owner": owner, "repo": repo, "number": hook.Number}, &data); err != nil {
		return nil, err
	}
	pr := data.Repository.PullRequest
	if pr.Number != hook.Number || !pr.Merged || pr.BaseRefName != hook.Base.Ref || pr.HeadRefOID != hook.Head.SHA {
		return nil, fmt.Errorf("GitHub did not confirm the implementation merge")
	}
	if pr.ClosingIssuesReferences.PageInfo.HasNextPage {
		return nil, fmt.Errorf("more than 100 linked issues, run the documentation queue manually")
	}
	var issues []int
	for _, issue := range pr.ClosingIssuesReferences.Nodes {
		if issue.Repository.NameWithOwner == c.Repository {
			issues = append(issues, issue.Number)
		}
	}
	commits := pr.Commits.Nodes
	// GitHub stops listing PR commits after 250 even when totalCount is higher.
	if len(commits) < pr.Commits.TotalCount {
		if !validCommitSHA.MatchString(pr.BaseRefOID) || !validCommitSHA.MatchString(pr.HeadRefOID) {
			return nil, fmt.Errorf("missing commit range for PR #%d", pr.Number)
		}
		rows, err := c.API.List(ctx, "/compare/"+pr.BaseRefOID+"..."+pr.HeadRefOID, "commits")
		if err != nil {
			return nil, err
		}
		if len(rows) != pr.Commits.TotalCount {
			return nil, fmt.Errorf("GitHub returned %d of %d commits for PR #%d", len(rows), pr.Commits.TotalCount, pr.Number)
		}
		commits = make([]commitRecord, len(rows))
		for i, row := range rows {
			if err := json.Unmarshal(row, &commits[i]); err != nil {
				return nil, err
			}
		}
	}
	for _, node := range commits {
		issues = append(issues, docpacket.ExplicitIssueNumbers(node.Commit.Message, c.Repository)...)
	}
	issues = append(issues, mergeClosingIssues(pr.MergeCommit.Message, c.Repository)...)
	slices.Sort(issues)
	return slices.Compact(issues), nil
}

func mergeClosingIssues(message, repository string) []int {
	var issues []int
	// A maintainer can add a closing reference when editing the squash message.
	message = repeatedClosingKeyword.ReplaceAllString(message, "\n$1")
	for line := range strings.SplitSeq(message, "\n") {
		if closingKeyword.MatchString(line) {
			issues = append(issues, docpacket.ExplicitIssueNumbers(line, repository)...)
		}
	}
	return issues
}
