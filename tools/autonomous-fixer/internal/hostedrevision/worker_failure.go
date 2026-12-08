package hostedrevision

import (
	"context"
	"fmt"

	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/fixer"
)

func (c *Controller) ReportWorkerFailure(ctx context.Context, a Assignment, result Result, metricsDir string) error {
	result.Status = "failed"
	if !result.CacheWarmFailed && !result.PreparationFailed && metricsDir != "" {
		taskID := fmt.Sprintf("qip-%d-revise-%d", a.Issue, a.CommentID)
		if usage, err := fixer.LoadHostedUsage(metricsDir, taskID); err == nil && usage != nil {
			result.Signature = &usage.Signature
		}
	}
	_, err := c.CheckHead(ctx, a, "")
	if err == nil && a.Automatic {
		_, err = c.Verify(ctx, a)
	}
	return c.ReportOutcome(ctx, a, result, err)
}
