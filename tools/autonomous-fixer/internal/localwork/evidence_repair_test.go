package localwork

import (
	"os"
	"path/filepath"
	"strings"
	"testing"

	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/workcycle"
)

func TestCompatibilityEvidenceUsesSameArtifactValidation(t *testing.T) {
	root := t.TempDir()
	file := filepath.Join(root, "valid.log")
	if err := os.WriteFile(file, []byte("evidence"), 0600); err != nil {
		t.Fatal(err)
	}
	d := DocumentationRun{workspaceRun: &workspaceRun{evidence: root}}
	r := workcycle.Response{Evidence: []string{file}, Findings: []workcycle.Finding{{Compatibility: &workcycle.CompatibilityRegression{BaselineResult: workcycle.Result{Evidence: []string{filepath.Join(root, "missing.log")}}, CandidateResult: workcycle.Result{Evidence: []string{file}}}}}}
	if err := d.verifyArtifacts(r, root); err == nil || !strings.Contains(err.Error(), "missing.log") {
		t.Fatal("unchecked compatibility evidence", err)
	}
}
