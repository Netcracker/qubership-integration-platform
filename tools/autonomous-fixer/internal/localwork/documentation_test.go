package localwork

import (
	"context"
	"encoding/json"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/doccycle"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/workcycle"
)

func TestDocumentationAuthorNoChangeExample(t *testing.T) {
	inv := workcycle.Invocation{Stage: doccycle.AuthorStage}
	prompt := documentationPrompt(inv, t.TempDir(), "base")
	_, example, ok := strings.Cut(prompt, "Example of a complete no-change response:\n")
	if !ok {
		t.Fatal("author prompt has no complete no-change example")
	}
	line, _, _ := strings.Cut(example, "\n")
	var response workcycle.Response
	if err := Decode(strings.NewReader(line), &response); err != nil {
		t.Fatalf("no-change example does not decode: %v", err)
	}
	normalized := normalizeDocumentationResponse(response, "candidate")
	if response.Documentation == nil || response.Documentation.Decision != "no_change" || response.Documentation.IssueComment == "" || len(response.Checks) != 0 || len(normalized.Evidence) == 0 {
		t.Fatalf("no-change example did not supply a nested issue comment and evidence: %s", line)
	}
	for _, text := range []string{`{"issue_comment":"..."}`, line + ` {}`} {
		if err := Decode(strings.NewReader(text), &response); err == nil {
			t.Errorf("Decode(%q) accepted a malformed documentation response", text)
		}
	}
}

func TestDocumentationCommentPlacement(t *testing.T) {
	for _, tt := range []struct {
		name, raw, want string
	}{
		{"nested", `{"documentation":{"decision":"no_change","issue_comment":"Covered."}}`, "Covered."},
		{"both agree", `{"issue_comment":"Covered.","documentation":{"decision":"no_change","issue_comment":"Covered."}}`, "Covered."},
		{"conflict", `{"issue_comment":"A","documentation":{"decision":"no_change","issue_comment":"B"}}`, ""},
		{"missing decision", `{"issue_comment":"Covered."}`, ""},
		{"patch decision", `{"issue_comment":"Covered.","documentation":{"decision":"needed"}}`, ""},
		{"unknown field", `{"issue_comment":"Covered.","documentation":{"decision":"no_change","typo":1}}`, ""},
		{"extra object", `{"issue_comment":"Covered.","documentation":{"decision":"no_change"}} {}`, ""},
		{"null", `{"issue_comment":null,"documentation":{"decision":"no_change"}}`, ""},
	} {
		t.Run(tt.name, func(t *testing.T) {
			got, err := decodeDocumentationResponse(tt.raw)
			if tt.want == "" {
				if err == nil {
					t.Fatal("accepted invalid documentation response")
				}
				return
			}
			if err != nil || got.Documentation == nil || got.Documentation.IssueComment != tt.want {
				t.Fatalf("decoded documentation = %+v, error = %v, want comment %q", got.Documentation, err, tt.want)
			}
		})
	}
}

func TestDocumentationVerificationEvidence(t *testing.T) {
	root := t.TempDir()
	path := filepath.Join(root, "check.log")
	d := Driver{evidence: root}
	response := workcycle.Response{Checks: []workcycle.Result{{ID: "diff_scope", Outcome: "pass", Evidence: []string{path}}}}
	if err := d.verifyArtifacts(response, root); doccycle.RejectionCodeOf(err) != "evidence-file-missing" {
		t.Errorf("missing evidence: verifyArtifacts() = %v, want evidence-file-missing rejection", err)
	}
	if err := os.WriteFile(path, nil, 0600); err != nil {
		t.Fatal(err)
	}
	if err := d.verifyArtifacts(response, root); doccycle.RejectionCodeOf(err) != "evidence-file-empty" {
		t.Errorf("empty evidence: verifyArtifacts() = %v, want evidence-file-empty rejection", err)
	}
	if err := os.WriteFile(path, []byte("git diff --check\nExit status: 0\nNo output.\n"), 0600); err != nil {
		t.Fatal(err)
	}
	if err := d.verifyArtifacts(response, root); err != nil {
		t.Fatalf("quiet check with execution evidence: verifyArtifacts() = %v", err)
	}
}

func TestDocumentationNativeFlow(t *testing.T) {
	for _, noChange := range []bool{false, true} {
		t.Run(map[bool]string{false: "write-review-verify", true: "no-change"}[noChange], func(t *testing.T) {
			cfg := fixture(t)
			cfg.TaskKind = "documentation"
			cfg.Environment["QIP_WORK_TEST_DOCS_BAD_ECHO"] = "1"
			cfg.Environment["QIP_WORK_TEST_DOCS_NESTED_ONLY"] = "1"
			cfg.Environment["QIP_WORK_TEST_DOCS_SEPARATE"] = "1"
			for name, value := range map[string]string{".agents/skills/docs-authoring/SKILL.md": "Use the documentation workflow.", "help/docs/readme.md": "# Help\n\nOriginal behavior.\n"} {
				p := filepath.Join(cfg.Workspace, name)
				if err := os.MkdirAll(filepath.Dir(p), 0700); err != nil {
					t.Fatal(err)
				}
				if err := os.WriteFile(p, []byte(value), 0600); err != nil {
					t.Fatal(err)
				}
			}
			for _, args := range [][]string{{"add", "."}, {"-c", "user.name=Test", "-c", "user.email=test@localhost", "commit", "-qm", "docs baseline"}} {
				if _, err := git(context.Background(), cfg.Workspace, args...); err != nil {
					t.Fatal(err)
				}
			}
			if noChange {
				cfg.Environment["QIP_WORK_TEST_DOCS_ROOT_COMMENT"] = "1"
				cfg.Environment["QIP_WORK_TEST_DOCS_NO_CHANGE"] = "1"
				cfg.RequiredChecks = nil
			}
			r, err := Execute(context.Background(), cfg)
			if err != nil {
				t.Fatal(err)
			}
			want := "docs-ready-for-pr"
			stages := 4
			if noChange {
				want = "docs-no-change"
				stages = 1
			}
			if r.Status != want || len(r.Observations) != stages {
				t.Fatalf("%s %d", r.Status, len(r.Observations))
			}
			var draft map[string]any
			b, err := os.ReadFile(filepath.Join(cfg.OutputDirectory, "delivery-draft.json"))
			if err != nil {
				t.Fatal(err)
			}
			if err = json.Unmarshal(b, &draft); err != nil {
				t.Fatal(err)
			}
			if draft["github_effects_executed"] != false || draft["reason"] == nil || len(draft["separate_findings"].([]any)) != 1 {
				t.Fatal(draft)
			}
			proof := r.Documentation.SeparateFindings[0].SourceEvidence[0]
			var manifest map[string]string
			stepsWithEvidence, err := filepath.Glob(filepath.Join(cfg.OutputDirectory, "step-*", "evidence-sha256.json"))
			if err != nil || len(stepsWithEvidence) == 0 {
				t.Fatal("missing evidence manifests", err)
			}
			content, err := os.ReadFile(stepsWithEvidence[len(stepsWithEvidence)-1])
			if err != nil || json.Unmarshal(content, &manifest) != nil || manifest[proof] == "" {
				t.Fatal("separate finding evidence was not checked", err)
			}
			if noChange && len(r.Candidate.ChangedPaths) != 0 {
				t.Fatal("no-change modified source")
			}
			if noChange {
				oldOutput := cfg.OutputDirectory
				cfg.ResumeFrom = filepath.Join(oldOutput, "report.json")
				cfg.ResumeMode = "assessment"
				cfg.OutputDirectory = filepath.Join(filepath.Dir(oldOutput), "revalidated-assessment")
				replayed, err := Execute(context.Background(), cfg)
				if err != nil {
					t.Fatal(err)
				}
				steps, _ := filepath.Glob(filepath.Join(cfg.OutputDirectory, "step-*"))
				if replayed.Status != "docs-no-change" || len(steps) != 0 {
					t.Fatal("assessment replay launched a model", replayed.Status, steps)
				}
				proof := r.Documentation.SeparateFindings[0].SourceEvidence[0]
				if err := os.WriteFile(proof, []byte("changed proof"), 0600); err != nil {
					t.Fatal(err)
				}
				cfg.OutputDirectory = filepath.Join(filepath.Dir(oldOutput), "tampered-assessment")
				if _, err := Execute(context.Background(), cfg); err == nil {
					t.Fatal("altered proof accepted for replay")
				}
			}
			if !noChange {
				if _, err := os.Stat(filepath.Join(cfg.OutputDirectory, "candidate.patch")); err != nil {
					t.Fatal(err)
				}
				oldOutput := cfg.OutputDirectory
				cfg.ResumeFrom = filepath.Join(oldOutput, "report.json")
				r.Candidate.FileHashes = nil
				for i := range r.Observations {
					r.Observations[i].Before.FileHashes = nil
					r.Observations[i].After.FileHashes = nil
				}
				originalPaths := append([]string(nil), r.Candidate.ChangedPaths...)
				r.Candidate.ChangedPaths = append(r.Candidate.ChangedPaths, "help/docs/unrelated.md")
				if e := writeJSON(cfg.ResumeFrom, r); e != nil {
					t.Fatal(e)
				}
				cfg.OutputDirectory = filepath.Join(filepath.Dir(oldOutput), "changed-paths-resume")
				if _, e := Prepare(context.Background(), cfg); e == nil {
					t.Fatal("resume accepted changed paths")
				}
				r.Candidate.ChangedPaths = originalPaths
				if e := writeJSON(cfg.ResumeFrom, r); e != nil {
					t.Fatal(e)
				}
				cfg.OutputDirectory = filepath.Join(filepath.Dir(oldOutput), "resumed")
				resumed, err := Execute(context.Background(), cfg)
				if err != nil {
					t.Fatal(err)
				}
				steps, _ := filepath.Glob(filepath.Join(cfg.OutputDirectory, "step-*"))
				if resumed.Status != "docs-ready-for-pr" || len(steps) != 1 || len(resumed.Observations) != 5 {
					t.Fatalf("resume repeated work: %+v %v", resumed, steps)
				}
				cfg.OutputDirectory = filepath.Join(filepath.Dir(oldOutput), "mutating-verification")
				cfg.Environment["QIP_WORK_TEST_DOCS_MUTATE_REVIEW"] = "1"
				mutated, err := Execute(context.Background(), cfg)
				if err == nil || mutated.Status == "docs-ready-for-pr" {
					t.Fatal("controller binding hid a source mutation", mutated.Status, err)
				}
				delete(cfg.Environment, "QIP_WORK_TEST_DOCS_MUTATE_REVIEW")
				cfg.OutputDirectory = filepath.Join(filepath.Dir(oldOutput), "tampered-resume")
				_ = os.WriteFile(filepath.Join(cfg.Workspace, "help/docs/readme.md"), []byte("# Changed after checkpoint\n"), 0600)
				if _, err := Execute(context.Background(), cfg); err == nil {
					t.Fatal("changed checkpoint candidate accepted")
				}
			}
		})
	}
}

func TestDocumentationAuthorRepairsTrailingOutput(t *testing.T) {
	const declaration = `{"documentation":{"decision":"no_change","issue_comment":"Covered."}}`
	for _, tc := range []struct {
		name, second, wantError                     string
		mutate, lost, changeEvidence, switchSession bool
	}{
		{name: "same session", second: declaration},
		{name: "still malformed", second: declaration + " {}", wantError: "expected one JSON value"},
		{name: "workspace changed", second: declaration, mutate: true, wantError: "candidate changed"},
		{name: "evidence changed", second: declaration, changeEvidence: true, wantError: "evidence changed"},
		{name: "different session", second: declaration, switchSession: true, wantError: "original documentation author session"},
		{name: "session lost", second: declaration, lost: true, wantError: "session"},
	} {
		t.Run(tc.name, func(t *testing.T) {
			first := hostedAuthorTurn{Session: hostedFixtureSession, Text: declaration + " {}", SessionLost: tc.lost, EvidenceText: "original check"}
			second := hostedAuthorTurn{Session: hostedFixtureSession, Text: tc.second, ChangeCandidate: tc.mutate}
			if tc.switchSession {
				second.Session = "ses_0123456789abOTHERX12345678"
			}
			if tc.changeEvidence {
				second.EvidenceText = "replaced check"
			}
			runtime := hostedContinuationFixture(t, first, second)
			cfg := triageFixture(t, triageClassifier{"needed", "missing_guidance", "change_related", 1})
			cfg.Hosted, cfg.Workflow = true, ""
			cfg.RuntimeBinary, cfg.Profile, cfg.Environment = runtime.RuntimeBinary, runtime.Profile, runtime.Environment
			d, err := Prepare(t.Context(), cfg)
			if err != nil {
				t.Fatal(err)
			}
			got, err := d.Run(t.Context(), workcycle.Invocation{Stage: doccycle.AuthorStage, Request: d.Request})
			_, archiveErr := os.Stat(filepath.Join(cfg.OutputDirectory, "step-0001-docs-author", "format-repair", "stdout.jsonl"))
			if tc.lost && !os.IsNotExist(archiveErr) || !tc.lost && archiveErr != nil {
				t.Fatalf("format repair archive error = %v, session lost = %t", archiveErr, tc.lost)
			}
			if tc.wantError != "" {
				if err == nil || !strings.Contains(err.Error(), tc.wantError) {
					t.Fatalf("repair error = %v, want %q", err, tc.wantError)
				}
				return
			}
			if err != nil || got.Documentation == nil || got.Documentation.IssueComment != "Covered." {
				t.Fatalf("repaired documentation = %+v, error = %v", got.Documentation, err)
			}
		})
	}
}

func TestDocumentationEvidenceLinkMustStayInsideInventory(t *testing.T) {
	root := t.TempDir()
	if err := os.Symlink(t.TempDir(), filepath.Join(root, "external")); err != nil {
		t.Fatal(err)
	}
	if _, err := declarationInventory(root, true); err == nil {
		t.Fatal("accepted a link to untracked evidence outside the inventory")
	}
}
