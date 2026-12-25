package localwork

import (
	"context"
	"encoding/json"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/experimentruntime"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/workcontext"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/workcycle"
)

func fixture(t *testing.T) Config {
	t.Helper()
	root := t.TempDir()
	workspace := filepath.Join(root, "workspace")
	task := filepath.Join(root, "task")
	for _, dir := range []string{workspace, task, filepath.Join(workspace, ".agents/skills/fix-issue"), filepath.Join(workspace, "engine")} {
		if err := os.MkdirAll(dir, 0700); err != nil {
			t.Fatal(err)
		}
	}
	files := map[string]string{
		filepath.Join(workspace, "AGENTS.md"):                               "Project conventions.",
		filepath.Join(workspace, ".agents/skills/fix-issue/SKILL.md"):       "Interactive instructions.",
		filepath.Join(workspace, ".agents/skills/fix-issue/engineering.md"): "Complete the contract and independent review.",
		filepath.Join(workspace, "engine/code.txt"):                         "baseline",
		filepath.Join(task, "task.md"):                                      "Fix the preserved value. See the required policy annex.",
		filepath.Join(task, "policy.md"):                                    "Preserve literal values in the classic engine.",
	}
	for path, text := range files {
		if err := os.WriteFile(path, []byte(text), 0600); err != nil {
			t.Fatal(err)
		}
	}
	for _, args := range [][]string{{"init", "-q"}, {"add", "."}, {"-c", "user.name=Test", "-c", "user.email=test@localhost", "commit", "-qm", "baseline"}} {
		if _, err := git(context.Background(), workspace, args...); err != nil {
			t.Fatal(err)
		}
	}
	binary, err := os.Executable()
	if err != nil {
		t.Fatal(err)
	}
	wrapper := filepath.Join(root, "runtime")
	script := "#!/bin/sh\nif [ \"$1\" = '--version' ]; then echo 'fixture runtime'; exit 0; fi\nexec '" + strings.ReplaceAll(binary, "'", "'\\''") + "' -test.run=TestRuntimeHelper\n"
	if err := os.WriteFile(wrapper, []byte(script), 0700); err != nil {
		t.Fatal(err)
	}
	catalog := filepath.Join(root, "catalog.json")
	if err := os.WriteFile(catalog, []byte(`{"models":[{"slug":"fixture","context_window":200000,"supported_reasoning_levels":[{"effort":"medium"}]}]}`), 0600); err != nil {
		t.Fatal(err)
	}
	login := filepath.Join(root, "login.json")
	if err := os.WriteFile(login, []byte(`{"auth_mode":"chatgpt","tokens":{}}`), 0600); err != nil {
		t.Fatal(err)
	}
	return Config{Workspace: workspace, TaskDirectory: task, OutputDirectory: filepath.Join(root, "output"), RuntimeBinary: wrapper, RuntimeVersion: "fixture runtime", Profile: experimentruntime.Profile{Runtime: "codex", Model: "fixture", Effort: "medium"}, ModelCatalog: catalog, LoginFile: login, Context: workcontext.Selection{Attachments: []string{"policy.md"}}, TaskID: "task", RequiredCriteria: []string{"literal"}, RequiredConsumers: []string{"classic"}, RequiredCoverage: []workcycle.Coverage{{CriterionID: "literal", Consumer: "classic"}}, RequiredChecks: []workcycle.Check{{ID: "module", Scope: "engine"}}, EnvironmentID: "same-env", Environment: map[string]string{
		"QIP_WORK_TEST_HELPER": "1",
		// Skip the race detector's one-second exit delay in each mock runtime process.
		"GORACE": "atexit_sleep_ms=0",
	}}
}

func TestRuntimeHelper(t *testing.T) {
	if os.Getenv("QIP_WORK_TEST_HELPER") != "1" {
		return
	}
	data, err := io.ReadAll(os.Stdin)
	if err != nil {
		os.Exit(3)
	}
	prompt := string(data)
	start := strings.Index(prompt, "Controller input:\n") + len("Controller input:\n")
	end := strings.Index(prompt, "\n\nBase commit for source comparison:")
	if end < 0 {
		end = strings.Index(prompt, "\n\nSource base commit:")
	}
	var inv workcycle.Invocation
	if start < len("Controller input:\n") || end < start || json.Unmarshal([]byte(prompt[start:end]), &inv) != nil {
		os.Exit(4)
	}
	root := filepath.Dir(filepath.Dir(os.Getenv("HOME")))
	evidence := filepath.Join(root, "evidence", filepath.Base(filepath.Dir(os.Getenv("HOME"))), "result.log")
	if os.WriteFile(evidence, []byte("measured "+string(inv.Stage)), 0600) != nil {
		os.Exit(5)
	}
	refs := []string{evidence}
	r := workcycle.Response{CandidateID: inv.Candidate.ID, Evidence: refs, EnvironmentID: inv.Request.EnvironmentID}
	if strings.HasPrefix(string(inv.Stage), "docs-") {
		if os.Getenv("QIP_WORK_TEST_DOCS_NESTED_ONLY") == "1" {
			r.Evidence = nil
		}
		if os.Getenv("QIP_WORK_TEST_DOCS_BAD_ECHO") == "1" {
			r.CandidateID = "mistyped-model-echo"
		}
		r.Documentation = &workcycle.DocumentationDecision{Decision: "needed", Reason: "missing_guidance", Summary: "Document the reader behavior", Claims: []workcycle.DocClaim{{ID: "reader", Behavior: "reader behavior", Attribution: "change_related", NeedsChange: true, SourceEvidence: refs, DocumentationEvidence: refs, Action: "update help"}}, PRTitle: "docs(help): explain reader behavior", PRBody: "Explain the existing behavior. Related #1", IssueComment: "Documentation matches the implementation; no help update is needed."}
		if os.Getenv("QIP_WORK_TEST_DOCS_NO_CHANGE") == "1" {
			r.Documentation.Decision = "no_change"
			r.Documentation.Reason = "no_explanation_needed"
			r.Documentation.Claims[0].NeedsChange = false
		}
		if os.Getenv("QIP_WORK_TEST_DOCS_SEPARATE") == "1" {
			proof := filepath.Join(filepath.Dir(evidence), "separate.log")
			if os.WriteFile(proof, []byte("Independent preexisting documentation error."), 0600) != nil {
				os.Exit(8)
			}
			r.Documentation.SeparateFindings = []workcycle.DocClaim{{ID: "old-defect", Behavior: "An unrelated existing instruction is inaccurate.", Attribution: "preexisting_independent", NeedsChange: true, SourceEvidence: []string{proof}, DocumentationEvidence: []string{proof}, Action: "Record for separate triage."}}
		}
		if inv.Stage == "docs-write" && (os.Getenv("QIP_WORK_TEST_DOCS_NO_CHANGE") != "1" || os.Getenv("QIP_WORK_TEST_DOCS_NO_CHANGE_MUTATES") == "1") {
			if os.WriteFile("help/docs/readme.md", []byte("# Help\n\nUpdated behavior.\n"), 0600) != nil {
				os.Exit(7)
			}
		}
		if inv.Stage == "docs-verify" {
			for _, check := range inv.Request.RequiredChecks {
				r.Checks = append(r.Checks, workcycle.Result{ID: check.ID, Outcome: "pass", Evidence: refs})
			}
		}
		if (inv.Stage == "docs-review" || inv.Stage == "docs-verify") && os.Getenv("QIP_WORK_TEST_DOCS_MUTATE_REVIEW") == "1" {
			_ = os.WriteFile("help/docs/readme.md", []byte("# Unauthorized reviewer edit\n"), 0600)
		}
		if os.Getenv("QIP_WORK_TEST_BAD_ECHO") == "1" {
			r.CandidateID = "mistyped-opaque-id"
		}
		var declaration any = r
		if os.Getenv("QIP_WORK_TEST_DOCS_ROOT_COMMENT") == "1" {
			comment := r.Documentation.IssueComment
			r.Documentation.IssueComment = ""
			declaration = struct {
				workcycle.Response
				Comment string `json:"issue_comment"`
			}{r, comment}
		}
		text, _ := json.Marshal(declaration)
		_ = json.NewEncoder(os.Stdout).Encode(map[string]any{"type": "item.completed", "item": map[string]string{"type": "agent_message", "text": string(text)}})
		fmt.Println(`{"type":"turn.completed"}`)
		os.Exit(0)
	}
	os.Exit(9)
}

func TestContextDriftStopsBeforeRuntime(t *testing.T) {
	cfg := triageFixture(t, triageClassifier{"needed", "missing_guidance", "change_related", 1})
	d, err := PrepareDocumentation(context.Background(), cfg)
	if err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(cfg.TaskDirectory, "policy.md"), []byte("changed policy"), 0600); err != nil {
		t.Fatal(err)
	}
	_, err = d.Run(context.Background(), workcycle.Invocation{Request: d.Request, Stage: "docs-assess"})
	if err == nil || !strings.Contains(err.Error(), "context packet or its source files changed") {
		t.Fatalf("changed policy.md: got %v, want the changed attachment error", err)
	}
	steps, _ := filepath.Glob(filepath.Join(cfg.OutputDirectory, "step-*"))
	if len(steps) != 0 {
		t.Fatal("runtime prepared despite drift")
	}
}

func TestSnapshotTracksUncommittedAndUntrackedChanges(t *testing.T) {
	d, err := prepareEngineering(context.Background(), fixture(t))
	if err != nil {
		t.Fatal(err)
	}
	a, err := d.Snapshot(context.Background())
	if err != nil {
		t.Fatal(err)
	}
	_ = os.WriteFile(filepath.Join(d.Config.Workspace, "engine/new.txt"), []byte("new"), 0600)
	b, err := d.Snapshot(context.Background())
	if err != nil {
		t.Fatal(err)
	}
	if a.ID == b.ID || len(b.ChangedPaths) != 1 || b.ChangedPaths[0] != "engine/new.txt" {
		t.Fatal(b)
	}
}

func TestEvidenceCannotBeRewritten(t *testing.T) {
	d, err := PrepareDocumentation(context.Background(), triageFixture(t, triageClassifier{"needed", "missing_guidance", "change_related", 1}))
	if err != nil {
		t.Fatal(err)
	}
	p := filepath.Join(d.evidence, "result.log")
	_ = os.WriteFile(p, []byte("before"), 0600)
	r := workcycle.Response{Evidence: []string{p}}
	if err := d.verifyArtifacts(r, d.evidence); err != nil {
		t.Fatal(err)
	}
	_ = os.WriteFile(p, []byte("after"), 0600)
	if err := d.verifyArtifacts(r, d.evidence); err == nil {
		t.Fatal("overwritten evidence accepted")
	}
}

func TestPrepareRejectsIncompleteContext(t *testing.T) {
	cfg := triageFixture(t, triageClassifier{"needed", "missing_guidance", "change_related", 1})
	_ = os.Remove(filepath.Join(cfg.TaskDirectory, "policy.md"))
	if _, err := PrepareDocumentation(context.Background(), cfg); err == nil || !strings.Contains(err.Error(), "policy.md") {
		t.Fatalf("missing policy.md: got %v, want the missing attachment error", err)
	}
	if _, err := os.Stat(cfg.OutputDirectory); !os.IsNotExist(err) {
		t.Fatal("started before context validation")
	}
}
