package docgithub

import (
	"context"
	"fmt"
	"slices"
	"strings"

	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/docpacket"
)

type scopedPR struct {
	PR      linkedPR
	Commits []string
}

func (c *Client) scopedReferences(ctx context.Context, number int) (map[int]scopedPR, error) {
	const query = `query($owner:String!,$repo:String!,$number:Int!,$cursor:String){repository(owner:$owner,name:$repo){issue(number:$number){number timelineItems(first:100,after:$cursor,itemTypes:[REFERENCED_EVENT]){pageInfo{hasNextPage endCursor} nodes{... on ReferencedEvent{isDirectReference commitRepository{nameWithOwner} commit{oid message associatedPullRequests(first:100){pageInfo{hasNextPage} nodes{number merged state baseRefName repository{nameWithOwner} mergeCommit{oid}}}}}}}}}}`
	owner, repo, _ := strings.Cut(c.Repository, "/")
	result := map[int]scopedPR{}
	var cursor any
	for {
		var data struct {
			Repository struct {
				Issue struct {
					Number        int
					TimelineItems struct {
						PageInfo struct {
							HasNextPage bool
							EndCursor   string
						}
						Nodes []struct {
							IsDirectReference bool
							CommitRepository  struct{ NameWithOwner string }
							Commit            struct {
								OID, Message           string
								AssociatedPullRequests struct {
									Nodes    []linkedPR
									PageInfo struct{ HasNextPage bool }
								}
							}
						}
					}
				}
			}
		}
		if err := c.GraphQL(ctx, query, map[string]any{"owner": owner, "repo": repo, "number": number, "cursor": cursor}, &data); err != nil {
			return nil, err
		}
		issue := data.Repository.Issue
		if issue.Number != number {
			return nil, fmt.Errorf("GitHub returned no commit reference history for issue #%d", number)
		}
		for _, event := range issue.TimelineItems.Nodes {
			commit := event.Commit
			if !event.IsDirectReference || !strings.EqualFold(event.CommitRepository.NameWithOwner, c.Repository) ||
				!validCommitSHA.MatchString(commit.OID) || !docpacket.ExplicitIssueReference(commit.Message, c.Repository, number) {
				continue
			}
			if commit.AssociatedPullRequests.PageInfo.HasNextPage {
				return nil, fmt.Errorf("pull request associations for commit %s are incomplete", commit.OID)
			}
			for _, pr := range commit.AssociatedPullRequests.Nodes {
				if pr.Number <= 0 || !pr.Merged || pr.State != "MERGED" || pr.BaseRefName != "main" || !strings.EqualFold(pr.Repository.NameWithOwner, c.Repository) {
					continue
				}
				if !validCommitSHA.MatchString(pr.MergeCommit.OID) {
					return nil, fmt.Errorf("GitHub returned no merge commit for PR #%d", pr.Number)
				}
				// The final merge can also appear on the issue timeline, outside the original branch.
				if commit.OID == pr.MergeCommit.OID {
					continue
				}
				match := result[pr.Number]
				if match.PR.Number > 0 && match.PR.MergeCommit.OID != pr.MergeCommit.OID {
					return nil, fmt.Errorf("GitHub returned inconsistent merge commits for PR #%d", pr.Number)
				}
				match.PR = pr
				match.Commits = append(match.Commits, commit.OID)
				result[pr.Number] = match
			}
		}
		page := issue.TimelineItems.PageInfo
		if !page.HasNextPage {
			break
		}
		if page.EndCursor == "" || page.EndCursor == cursor {
			return nil, fmt.Errorf("issue commit reference pagination did not advance")
		}
		cursor = page.EndCursor
	}
	for number, match := range result {
		slices.Sort(match.Commits)
		match.Commits = slices.Compact(match.Commits)
		result[number] = match
	}
	return result, nil
}
