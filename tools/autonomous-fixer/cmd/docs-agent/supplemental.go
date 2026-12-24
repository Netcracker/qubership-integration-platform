package main

import (
	"context"
	"fmt"
	"os"
	"path/filepath"

	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/docgithub"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/docpacket"
)

func supplementalFile(number int) string {
	return fmt.Sprintf("supplemental-%d.diff", number)
}

func prepareSupplementalDiffs(ctx context.Context, cfg docpacket.Config, prs []docgithub.SupplementalPR, output string) error {
	for _, pr := range prs {
		diff, err := cfg.SupplementalDiff(ctx, docpacket.PR{Number: pr.Number, MergeSHA: pr.MergeSHA, Target: "main"})
		if err != nil {
			return fmt.Errorf("prepare supplemental PR #%d: %w", pr.Number, err)
		}
		if err := os.WriteFile(filepath.Join(output, supplementalFile(pr.Number)), diff, 0600); err != nil {
			return err
		}
	}
	return nil
}
