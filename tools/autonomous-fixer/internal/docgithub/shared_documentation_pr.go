package docgithub

import (
	"context"
	"fmt"
	"slices"
	"strconv"
	"strings"

	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/docpacket"
)

const OverlappingDocsPR = "overlapping-docs-pr"

func (p *publisher) checkOverlappingDocumentationPRs(ctx context.Context, files []CandidateFile) error {
	if len(p.plan.ImplementingPRs) == 0 || len(files) == 0 {
		return nil
	}
	numbers := make(map[int]bool, len(p.plan.ImplementingPRs))
	for _, pr := range p.plan.ImplementingPRs {
		numbers[pr.Number] = true
	}
	isShared := func(pr docpacket.PR) bool { return numbers[pr.Number] }
	paths := make(map[string]bool, len(files))
	for _, file := range files {
		paths[file.Path] = true
	}
	prs, err := p.client.openPRsForDocumentation(ctx, p.plan.DefaultBranch)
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
		var ownPublication bool
		var receiptErr error
		if agentBranch {
			if publisherLogin == "" {
				publisherLogin, _, err = p.client.configuredPublisherLogin(ctx)
				if err != nil {
					return err
				}
			}
			if strings.EqualFold(pr.User.Login, publisherLogin) {
				ownPublication = true
				if branch[1] == strconv.Itoa(p.plan.IssueNumber) {
					continue
				}
				var state Publication
				state, receiptErr = readDocumentationPRState(ctx, p.client, pr, publisherLogin)
				if receiptErr == nil && !slices.ContainsFunc(state.Plan.ImplementingPRs, isShared) {
					continue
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
		if ownPublication {
			if receiptErr != nil {
				return fmt.Errorf("read publication state for overlapping PR #%d: %w", pr.Number, receiptErr)
			}
			blocking = append(blocking, pr.Number)
			continue
		}
		if row.ClosingIssuesReferences.PageInfo.HasNextPage {
			return fmt.Errorf("PR #%d closing references are incomplete", pr.Number)
		}
		for _, issue := range row.ClosingIssuesReferences.Nodes {
			if issue.Repository.NameWithOwner != p.plan.Repository || issue.Number == p.plan.IssueNumber {
				continue
			}
			implementing, _, _, err := p.client.linked(ctx, issue.Number, nil)
			if err != nil {
				return err
			}
			if slices.ContainsFunc(implementing, isShared) {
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

type openDocumentationPR struct {
	Number                  int
	HeadRefName             string
	HeadRepository          struct{ NameWithOwner string }
	Files                   struct{ Nodes []struct{ Path string } }
	ClosingIssuesReferences struct {
		Nodes []struct {
			Number     int
			Repository struct{ NameWithOwner string }
		}
		PageInfo struct{ HasNextPage bool }
	}
}

func (c *Client) openPRsForDocumentation(ctx context.Context, base string) ([]openDocumentationPR, error) {
	const query = `query($owner:String!,$repo:String!,$base:String!,$cursor:String){repository(owner:$owner,name:$repo){pullRequests(first:100,states:[OPEN],baseRefName:$base,after:$cursor){nodes{number headRefName headRepository{nameWithOwner} files(first:1){nodes{path}} closingIssuesReferences(first:100){nodes{number repository{nameWithOwner}} pageInfo{hasNextPage}}} pageInfo{hasNextPage endCursor}}}}`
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
