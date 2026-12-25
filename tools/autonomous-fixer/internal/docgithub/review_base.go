package docgithub

import (
	"bytes"
	"context"
	"path"
	"regexp"
	"slices"
	"strings"

	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/docpacket"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/doctriage"
)

func (c *Candidate) canReviewAdvance(plan Plan) bool {
	if plan.hasChildReviews() || len(plan.SupplementalPRs) > 0 {
		return false
	}
	if len(c.Files) > 0 {
		return true
	}
	return plan.IssueState == "closed" && c.dependencies.fixerOnly && c.Report.Documentation.Reason == "outside_help_scope"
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

type reviewDependencies struct {
	paths     map[string]bool
	evidence  []byte
	fixerOnly bool
}

func (d *reviewDependencies) addEvidence(text []byte) {
	d.evidence = append(d.evidence, text...)
	d.evidence = append(d.evidence, '\n')
}

func (d *reviewDependencies) addPacket(packet doctriage.Packet) {
	d.addEvidence(packet.Issue)
	d.addEvidence([]byte(packet.Diff))
	d.fixerOnly = len(packet.ChangedPaths) > 0
	for _, name := range packet.ChangedPaths {
		d.paths[name] = true
		d.fixerOnly = d.fixerOnly && fixerPath(name)
	}
	for _, source := range packet.Sources {
		d.paths[source.Path] = true
		d.fixerOnly = d.fixerOnly && fixerPath(source.Path)
		d.addEvidence([]byte(source.Content))
	}
	for _, pages := range [][]doctriage.Document{packet.Documentation, packet.HelpExcerpts} {
		for _, page := range pages {
			d.paths[page.Path] = true
		}
	}
}

func wholeName(name string) *regexp.Regexp {
	return regexp.MustCompile(`(^|[^\pL\pN_$])` + regexp.QuoteMeta(name) + `([^\pL\pN_$]|$)`)
}

func (d *reviewDependencies) citesPath(name string) bool {
	return d.paths[name] || bytes.Contains(d.evidence, []byte(name)) && wholeName(name).Match(d.evidence)
}

func (d *reviewDependencies) citesIdentifier(name string) bool {
	symbol := wholeName(name)
	for p := range d.paths {
		if strings.Contains(p, name) && symbol.MatchString(p) {
			return true
		}
	}
	return bytes.Contains(d.evidence, []byte(name)) && symbol.Match(d.evidence)
}

func (c *Candidate) independentChange(file comparedFile) bool {
	name := file.Filename
	if file.PreviousFilename != "" || path.Clean(name) != name || path.Base(name) == "AGENTS.md" {
		return false
	}
	if file.Status != "added" && file.Status != "modified" && file.Status != "removed" {
		return false
	}
	deps := &c.dependencies
	if deps.citesPath(name) {
		return false
	}
	if fixerPath(name) {
		return !deps.fixerOnly
	}
	if subject, test := testSubject(name); test {
		if file.Status == "removed" || deps.citesIdentifier(subject) || deps.citesIdentifier(strings.TrimSuffix(path.Base(name), path.Ext(name))) {
			return false
		}
		return deps.independentComponent(name)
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
		!deps.citesIdentifier(strings.TrimSuffix(path.Base(name), ".tsx")) && deps.independentComponent(name)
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

func (d *reviewDependencies) independentComponent(name string) bool {
	_, rest, component := strings.Cut(name, "/components/")
	if !component {
		return true
	}
	feature, _, nested := strings.Cut(rest, "/")
	if !nested {
		return path.Dir(name) == "ui/tests/components"
	}
	directory := "/components/" + feature + "/"
	for p := range d.paths {
		if strings.Contains(p, directory) {
			return false
		}
	}
	return !bytes.Contains(d.evidence, []byte(directory))
}
