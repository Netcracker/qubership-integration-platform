package docgithub

import (
	"bytes"
	"context"
	"path"
	"regexp"
	"slices"
	"strings"

	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/docpacket"
)

func (c *Candidate) canReviewAdvance(plan Plan) bool {
	if plan.hasChildReviews() || len(plan.SupplementalPRs) > 0 {
		return false
	}
	if len(c.Files) > 0 {
		return true
	}
	return plan.IssueState == "closed" && c.fixerOnly && c.Report.Documentation.Reason == "outside_help_scope"
}

func (p *publisher) publicationBase(ctx context.Context) (Current, error) {
	if p.reviewCandidate == nil {
		return Revalidate(ctx, p.client, p.plan)
	}
	return revalidate(ctx, p.client, p.plan, func(head string) error {
		if p.reviewHead != "" && p.reviewHead != head {
			return errStaleBase
		}
		if p.reviewHead == "" && head != p.plan.BaseSHA {
			if err := p.reviewCandidate.checkAdvance(ctx, p.client, p.plan.BaseSHA, head); err != nil {
				return err
			}
		}
		p.reviewHead = head
		return nil
	})
}

type comparedFile struct {
	Filename         string
	PreviousFilename string `json:"previous_filename"`
	Status           string
	Patch            string
}

func (c *Candidate) checkAdvance(ctx context.Context, client *Client, base, head string) error {
	if !validCommitSHA.MatchString(base) || !validCommitSHA.MatchString(head) {
		return errStaleBase
	}
	var comparison struct {
		Status string
		Files  []comparedFile
	}
	if err := client.Request(ctx, "GET", "/compare/"+base+"..."+head+"?per_page=1", nil, &comparison); err != nil {
		return err
	}
	// GitHub returns at most 300 files, all on the first page.
	if comparison.Status != "ahead" || len(comparison.Files) == 0 || len(comparison.Files) >= 300 {
		return errStaleBase
	}
	for _, file := range comparison.Files {
		if !c.independentChange(file) {
			return errStaleBase
		}
	}
	return nil
}

func fixerPath(name string) bool {
	return strings.HasPrefix(name, "tools/autonomous-fixer/") || strings.HasPrefix(name, ".github/workflows/agent-")
}

func (c *Candidate) citesIdentifier(name string) bool {
	if !bytes.Contains(c.reviewInputs, []byte(name)) {
		return false
	}
	return regexp.MustCompile(`(^|[^\pL\pN_$])` + regexp.QuoteMeta(name) + `([^\pL\pN_$]|$)`).Match(c.reviewInputs)
}

func (c *Candidate) independentChange(file comparedFile) bool {
	name := file.Filename
	if file.PreviousFilename != "" || path.Clean(name) != name || path.Base(name) == "AGENTS.md" {
		return false
	}
	if file.Status != "added" && file.Status != "modified" && file.Status != "removed" {
		return false
	}
	if bytes.Contains(c.reviewInputs, []byte(name)) {
		return false
	}
	if fixerPath(name) {
		return !c.fixerOnly
	}
	if subject, test := testSubject(name); test {
		if file.Status == "removed" || c.citesIdentifier(subject) || c.citesIdentifier(strings.TrimSuffix(path.Base(name), path.Ext(name))) {
			return false
		}
		return c.independentComponent(name)
	}
	if file.Status != "modified" {
		return false
	}
	if docpacket.IsHelpPage(name) {
		if len(c.Files) == 0 || file.Patch == "" {
			return false
		}
		for _, target := range docpacket.ChangedHelpLinks(name, file.Patch) {
			if slices.Contains(c.Report.Candidate.ChangedPaths, target) {
				return false
			}
		}
		return true
	}
	return strings.HasPrefix(name, "ui/src/components/") && strings.HasSuffix(name, ".tsx") &&
		!c.citesIdentifier(strings.TrimSuffix(path.Base(name), ".tsx")) && c.independentComponent(name)
}

func testSubject(name string) (string, bool) {
	_, file, _ := strings.Cut(name, "/")
	switch {
	case strings.HasPrefix(file, "src/test/java/"):
		return strings.CutSuffix(path.Base(name), "Test.java")
	case strings.HasPrefix(name, "ui/tests/components/"):
		return strings.CutSuffix(path.Base(name), ".test.tsx")
	}
	return "", false
}

func (c *Candidate) independentComponent(name string) bool {
	_, rest, component := strings.Cut(name, "/components/")
	if !component {
		return true
	}
	feature, _, nested := strings.Cut(rest, "/")
	if !nested {
		return path.Dir(name) == "ui/tests/components"
	}
	return !bytes.Contains(c.reviewInputs, []byte("/components/"+feature+"/"))
}
