package hostedrevision

import (
	"context"
	"fmt"

	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/agentpr"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/fixer"
)

// AuthorizeCacheWarm checks the parent run against its revision receipt before building default-branch dependencies.
func AuthorizeCacheWarm(ctx context.Context, client *fixer.GitHubClient, repository, ref string, parent int64) (string, error) {
	var repo fixer.Repository
	if err := client.Request(ctx, "GET", "", nil, &repo); err != nil {
		return "", err
	}
	if parent <= 0 || repo.ID <= 0 || repo.FullName != repository || ref != "refs/heads/"+repo.DefaultBranch {
		return "", ErrUnauthorized
	}
	var run fixer.WorkflowRun
	if err := client.Request(ctx, "GET", fmt.Sprintf("/actions/runs/%d/attempts/1", parent), nil, &run); err != nil {
		return "", err
	}
	identity, err := run.RevisionIdentity()
	if err != nil {
		return "", err
	}
	if run.ID != parent || run.RunAttempt != 1 || run.Status != "in_progress" || !commitSHA.MatchString(run.HeadSHA) ||
		run.HeadBranch != repo.DefaultBranch || !agentpr.SameRepository(run.HeadRepository, repo) {
		return "", ErrUnauthorized
	}
	authors, err := client.EngineeringAuthors(ctx)
	if err != nil {
		return "", err
	}
	c := Controller{cfg: Config{Client: client}, repo: repo, authors: authors, pullNumber: identity.PullNumber}
	comments, err := c.trustedComments(ctx)
	if err != nil {
		return "", err
	}
	receipts, err := Assignments(comments, authors, repo.ID, identity.PullNumber)
	if err != nil {
		return "", err
	}
	a, ok := receipts[identity.RequestID]
	if !ok || a.Run != (fixer.RunIdentity{RunID: parent, RunAttempt: 1}) || a.WorkflowSHA != run.HeadSHA || a.Automatic != identity.Automatic || RevisionResultRecorded(comments, authors, a) {
		return "", ErrUnauthorized
	}
	if _, err := c.CheckHead(ctx, a, ""); err != nil {
		return "", err
	}
	return a.WorkflowSHA, nil
}
