package main

import (
	"context"
	"fmt"
	"path/filepath"

	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/docgithub"
)

func supplementalFile(number int) string {
	return fmt.Sprintf("supplemental-%d.diff", number)
}

func supplementalDiff(ctx context.Context, workspace, taskDir, base string, pr docgithub.SupplementalPR) error {
	if err := git(ctx, workspace, "merge-base", "--is-ancestor", pr.MergeSHA, base); err != nil {
		return fmt.Errorf("verify supplemental PR #%d: %w", pr.Number, err)
	}
	output := filepath.Join(taskDir, supplementalFile(pr.Number))
	err := git(ctx, workspace, "diff", "--no-ext-diff", "--no-textconv", "--numstat", "--patch",
		"--output="+output, pr.MergeSHA+"^1", pr.MergeSHA, "--", ".", ":(exclude,glob)**/package-lock.json")
	if err != nil {
		return fmt.Errorf("read supplemental PR #%d: %w", pr.Number, err)
	}
	return nil
}
