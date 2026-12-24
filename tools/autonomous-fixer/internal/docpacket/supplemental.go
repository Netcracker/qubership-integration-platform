package docpacket

import (
	"bytes"
	"context"
	"fmt"
)

func (c Config) SupplementalDiff(ctx context.Context, pr PR) ([]byte, error) {
	git := c.git(ctx)
	change, err := c.verifyLanding(ctx, git, pr, c.DocsRef)
	if err != nil {
		return nil, err
	}
	var out bytes.Buffer
	fmt.Fprintf(&out, "PR #%d, base %s, tip %s, merge %s. %s\n", pr.Number, change.base, change.tip, change.merge, change.evidence)
	if change.tip != change.merge {
		retained, err := projectionMatches(git, change.commitRange, commitRange{base: change.merge, tip: change.merge})
		if err != nil {
			return nil, fmt.Errorf("verify nested PR #%d: %w", pr.Number, err)
		}
		if !retained {
			out.WriteString("The enclosing merge changed or reverted this patch. Check the merged behavior in current source.\n")
		}
	}
	stats, err := git("diff", "--no-ext-diff", "--no-textconv", "--no-renames", "--numstat", change.base, change.tip, "--")
	if err != nil {
		return nil, err
	}
	out.WriteString("The file list covers all changes. The patch omits package-lock.json contents.\n")
	out.Write(stats)
	patch, err := git("diff", "--no-ext-diff", "--no-textconv", "--no-renames", change.base, change.tip, "--", ".", ":(exclude,glob)**/package-lock.json")
	if err != nil {
		return nil, err
	}
	out.Write(patch)
	return out.Bytes(), nil
}
