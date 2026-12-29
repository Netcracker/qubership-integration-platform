package localwork

import (
	"context"
	"fmt"
	"os"
	"path/filepath"
	"strings"

	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/hostedcandidate"
)

func (d *engineeringRun) hostedReviewDirectory() string {
	return filepath.Join(d.Config.OutputDirectory, ".review-input")
}

func (d *engineeringRun) startHostedReviewInput(ctx context.Context) (string, func(), error) {
	dir := d.hostedReviewDirectory()
	if err := os.Mkdir(dir, 0700); err != nil {
		return "", nil, fmt.Errorf("create the hosted review directory: %w", err)
	}
	task := filepath.Join(dir, "task.md")
	if err := writeAtomic(task, []byte(d.Request.Task)); err != nil {
		return "", nil, fmt.Errorf("save the original task for hosted review: %w", err)
	}
	diff := filepath.Join(dir, "candidate.diff")
	socket, stop, err := startAuthorHelper(ctx, func(ctx context.Context, _ int, _ string) (string, error) {
		patch, err := hostedcandidate.ReviewPatch(ctx, d.Config.Workspace, d.base)
		if err != nil {
			return "", fmt.Errorf("refresh the diff against %s: %w", d.base, err)
		}
		if err := writeAtomic(diff, patch); err != nil {
			return "", err
		}
		return fmt.Sprintf("Original task: %s\nCandidate diff: %s\n", task, diff), nil
	})
	if err != nil {
		return "", nil, fmt.Errorf("start the hosted review refresh command: %w", err)
	}
	return socket, stop, nil
}

func hostedReviewInstructions(socket string) string {
	return fmt.Sprintf(`
Refresh the candidate diff immediately before each review. Finish the edits for this round and run the command below. In the message to qip-reviewer, include both absolute paths from the command output. Ask the reviewer to read both files and give it a focused review question. Refresh the diff again after a repair before requesting another review. Resolve any refresh error before delegating.

OpenCode starts reviewers in the background. Wait for every review result before changing the diff or submitting fixed or no-change. Read each finding and resolve it. If a reviewer fails or returns no result, report the blocker. The reviewer can read files and search source. Run any commands or product checks yourself and retain their results as evidence.

curl --noproxy '*' --fail-with-body --silent --show-error --unix-socket '%s' --data 'Refresh the candidate diff.' http://localhost/
`, strings.ReplaceAll(socket, "'", "'\"'\"'"))
}
