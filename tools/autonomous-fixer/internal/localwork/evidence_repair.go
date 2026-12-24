package localwork

import (
	"os"
	"path/filepath"
	"strings"

	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/workcycle"
)

func evidenceLists(r *workcycle.Response) []*[]string {
	lists := []*[]string{&r.Evidence}
	if r.Handoff != nil {
		lists = append(lists, &r.Handoff.Evidence)
	}
	for i := range r.Scenarios {
		lists = append(lists, &r.Scenarios[i].Evidence)
	}
	for i := range r.Checks {
		lists = append(lists, &r.Checks[i].Evidence)
	}
	for i := range r.Findings {
		lists = append(lists, &r.Findings[i].Evidence)
		if r.Findings[i].Compatibility != nil {
			lists = append(lists, &r.Findings[i].Compatibility.BaselineResult.Evidence, &r.Findings[i].Compatibility.CandidateResult.Evidence)
		}
	}
	if r.Question != nil {
		lists = append(lists, &r.Question.Evidence)
	}
	if r.Documentation != nil {
		for _, claims := range [][]workcycle.DocClaim{r.Documentation.Claims, r.Documentation.SeparateFindings} {
			for i := range claims {
				lists = append(lists, &claims[i].SourceEvidence, &claims[i].DocumentationEvidence)
			}
		}
	}
	return lists
}

func stageEvidenceMarker(dir string) string {
	sep := string(filepath.Separator)
	return sep + filepath.Join(filepath.Base(filepath.Dir(dir)), filepath.Base(dir)) + sep
}

func existingEvidenceWithCorrectPrefix(ref, outputDir, marker string) string {
	if !filepath.IsAbs(ref) || filepath.Clean(ref) != ref || strings.Count(ref, marker) != 1 {
		return ""
	}
	if _, err := os.Lstat(ref); !os.IsNotExist(err) {
		return ""
	}
	suffix := strings.SplitN(ref, marker, 2)[1]
	replacement := filepath.Join(outputDir, suffix)
	if !inside(outputDir, replacement) || replacement == ref || hasSymlink(ref) || hasSymlink(replacement) {
		return ""
	}
	info, err := os.Lstat(replacement)
	if err != nil || !info.Mode().IsRegular() || info.Size() == 0 {
		return ""
	}
	return replacement
}

func hasSymlink(path string) bool {
	for path != filepath.Dir(path) {
		info, err := os.Lstat(path)
		if err != nil && !os.IsNotExist(err) {
			return true
		}
		if err == nil && info.Mode()&os.ModeSymlink != 0 {
			return true
		}
		path = filepath.Dir(path)
	}
	return false
}
