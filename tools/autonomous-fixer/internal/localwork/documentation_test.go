package localwork

import (
	"context"
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"reflect"
	"regexp"
	"slices"
	"strings"
	"testing"

	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/doccycle"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/workcycle"
)

func TestDocumentationAuthorNoChangeExample(t *testing.T) {
	inv := workcycle.Invocation{Stage: doccycle.AuthorStage}
	prompt := documentationPrompt(inv, t.TempDir(), "base")
	if strings.Contains(prompt, "Findings: [") || strings.Contains(prompt, ", findings,") {
		t.Fatal("author prompt offers reviewer findings")
	}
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
	if response.Documentation.Reason != "already_covered" || len(response.Documentation.Claims) == 0 {
		t.Fatal("expected an example of a covered scenario")
	}
	citation := regexp.MustCompile(`help/docs/[^:]+:[1-9][0-9]*(-[1-9][0-9]*)? "[^"]+"`)
	for _, claim := range response.Documentation.Claims {
		if !citation.MatchString(claim.Action) {
			t.Errorf("example lacks the supporting help passage and its location: %q", claim.Action)
		}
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
	d := DocumentationRun{workspaceRun: &workspaceRun{evidence: root}}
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

func TestSilentCheckOutputNeedsItsOwnExitReport(t *testing.T) {
	const success = "command=git diff --check\nexit_code=0\n"
	root := t.TempDir()
	output := filepath.Join(root, "diff-check.out")
	report := filepath.Join(root, "diff-check-result.txt")
	for _, tt := range []struct {
		name, outcome, log, receipt string
		omit                        bool
	}{
		{"silent success", "pass", "", success, true},
		{"output contains a warning", "pass", "warning", success, false},
		{"failed check", "fail", "", success, false},
		{"command failed", "pass", "", "command=git diff --check\nexit_code=1\n", false},
		{"unrelated evidence", "pass", "", "Read the help page.", false},
		{"missing command", "pass", "", "command=\nexit_code=0\n", false},
	} {
		t.Run(tt.name, func(t *testing.T) {
			if err := os.WriteFile(output, []byte(tt.log), 0600); err != nil {
				t.Fatal(err)
			}
			if err := os.WriteFile(report, []byte(tt.receipt), 0600); err != nil {
				t.Fatal(err)
			}
			checks := []workcycle.Result{{ID: "diff_check", Outcome: tt.outcome, Evidence: []string{output, report}}}
			omitSilentCheckOutput(checks, root)
			want := []string{output, report}
			if tt.omit {
				want = []string{report}
			}
			if !slices.Equal(checks[0].Evidence, want) {
				t.Errorf("evidence = %v, want %v", checks[0].Evidence, want)
			}
		})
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
				if _, e := PrepareDocumentation(context.Background(), cfg); e == nil {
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
			d, err := PrepareDocumentation(t.Context(), cfg)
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

func TestDocumentationAuthorRepairsWrongCheckType(t *testing.T) {
	cfg := triageFixture(t, triageClassifier{"needed", "missing_guidance", "change_related", 1})
	step := "step-0001-docs-author"
	proof := filepath.Join(cfg.OutputDirectory, "evidence", step, "checks.txt")
	check := fmt.Sprintf(`{"id":"diff_scope","outcome":"pass","evidence":[%q]}`, proof)
	malformed := `{"checks":` + check + `}`
	_, decodeErr := decodeDocumentationResponse(malformed)
	if decodeErr == nil {
		t.Fatal("Expected the decoder to reject an object in the checks field.")
	}
	runtime := hostedContinuationFixture(t,
		hostedAuthorTurn{Session: hostedFixtureSession, Text: malformed, EvidenceText: "original check"},
		hostedAuthorTurn{Session: hostedFixtureSession, Text: `{"checks":[` + check + `]}`},
	)
	cfg.Hosted, cfg.Workflow = true, ""
	cfg.RuntimeBinary, cfg.Profile, cfg.Environment = runtime.RuntimeBinary, runtime.Profile, runtime.Environment
	d, err := PrepareDocumentation(t.Context(), cfg)
	if err != nil {
		t.Fatal(err)
	}

	got, err := d.Run(t.Context(), workcycle.Invocation{Stage: doccycle.AuthorStage, Request: d.Request})

	want := []workcycle.Result{{ID: "diff_scope", Outcome: "pass", Evidence: []string{proof}}}
	if err != nil || !reflect.DeepEqual(got.Checks, want) {
		t.Fatalf("Run() checks = %+v, %v, want %+v", got.Checks, err, want)
	}
	prompt, err := os.ReadFile(filepath.Join(cfg.OutputDirectory, step, "format-repair", "prompt.txt"))
	if err != nil || !strings.Contains(string(prompt), decodeErr.Error()) {
		t.Fatalf("format repair prompt = %q, %v, want the check type error", prompt, err)
	}
}

func TestDocumentationAuthorRejectsInvalidContentWithoutFormatRepair(t *testing.T) {
	for _, tc := range []struct{ name, response, wantError string }{
		{"conflicting comments", `{"issue_comment":"A","documentation":{"decision":"no_change","issue_comment":"B"}}`, "conflicting issue_comment"},
		{"unknown field", `{"documentation":{"decision":"no_change","issue_comment":"B","typo":1}}`, `unknown field "typo"`},
	} {
		t.Run(tc.name, func(t *testing.T) {
			cfg := triageFixture(t, triageClassifier{"needed", "missing_guidance", "change_related", 1})
			runtime := hostedContinuationFixture(t,
				hostedAuthorTurn{Session: hostedFixtureSession, Text: tc.response},
				hostedAuthorTurn{Session: hostedFixtureSession, Text: `{"documentation":{"decision":"no_change","issue_comment":"B"}}`},
			)
			cfg.Hosted, cfg.Workflow = true, ""
			cfg.RuntimeBinary, cfg.Profile, cfg.Environment = runtime.RuntimeBinary, runtime.Profile, runtime.Environment
			d, err := PrepareDocumentation(t.Context(), cfg)
			if err != nil {
				t.Fatal(err)
			}

			_, err = d.Run(t.Context(), workcycle.Invocation{Stage: doccycle.AuthorStage, Request: d.Request})

			if doccycle.RejectionCodeOf(err) != string(doccycle.RejectedResultFormat) || !strings.Contains(err.Error(), tc.wantError) {
				t.Fatalf("Run() error = %v, want result format rejection with %q", err, tc.wantError)
			}
			_, err = os.Stat(filepath.Join(cfg.OutputDirectory, "step-0001-docs-author", "format-repair"))
			if !os.IsNotExist(err) {
				t.Fatalf("format repair directory stat error = %v, want no repair directory", err)
			}
		})
	}
}

func TestDocumentationEvidenceLinkMustStayInsideInventory(t *testing.T) {
	root := t.TempDir()
	if err := os.Symlink(t.TempDir(), filepath.Join(root, "external")); err != nil {
		t.Fatal(err)
	}
	if _, err := declarationInventory(root); err == nil {
		t.Fatal("accepted a link to untracked evidence outside the inventory")
	}
}

func TestDocumentationAuthorBindsTwoMissingPrefixesWithoutAnotherTurn(t *testing.T) {
	cfg := triageFixture(t, triageClassifier{"needed", "missing_guidance", "change_related", 1})
	step := "step-0001-docs-author"
	proof := filepath.Join(cfg.OutputDirectory, "evidence", step, "checks.txt")
	root := filepath.Dir(cfg.OutputDirectory)
	badRoot := filepath.Join(root, filepath.Base(root))
	missing := filepath.Join(badRoot, filepath.Base(cfg.OutputDirectory), "evidence", step, "checks.txt")
	link := proof + ".link"
	want := workcycle.DocumentationDecision{
		Decision: "no_change", Reason: "outside_help_scope", Summary: "The change affects maintainers.",
		IssueComment: "The change affects repository maintenance and requires no product help update.",
		Claims: []workcycle.DocClaim{{
			ID: "maintainer-workflow", Behavior: "The automation records the result.", Attribution: "change_related",
			SourceEvidence: []string{link, proof, filepath.Join(filepath.Dir(proof), "source.txt")}, DocumentationEvidence: []string{proof}, Action: "Keep the current help.",
		}},
		SeparateFindings: []workcycle.DocClaim{{
			ID: "old-link", Behavior: "An unrelated link is stale.", Attribution: "preexisting_independent", NeedsChange: true,
			SourceEvidence: []string{proof}, DocumentationEvidence: []string{link}, Action: "Triage separately.",
		}},
	}
	original, err := json.Marshal(workcycle.Response{Documentation: &want, Evidence: []string{proof, link}})
	if err != nil {
		t.Fatal(err)
	}
	first := strings.ReplaceAll(string(original), `"`+proof+`"`, `"`+missing+`"`)
	first = strings.ReplaceAll(first, filepath.Join(filepath.Dir(proof), "source.txt"), filepath.Join(filepath.Dir(missing), "source.txt"))
	runtime := hostedContinuationFixture(t,
		hostedAuthorTurn{Session: hostedFixtureSession, Text: first, EvidenceText: "original check", ReadOnly: true, EvidenceFiles: map[string]string{
			"source.txt":                "source details",
			"node_modules/checks.txt":   "dependency file",
			"node_modules/package.json": `{"name":"dependency"}`,
		}},
		hostedAuthorTurn{},
	)
	cfg.Hosted, cfg.Workflow = true, ""
	cfg.RuntimeBinary, cfg.Profile, cfg.Environment = runtime.RuntimeBinary, runtime.Profile, runtime.Environment

	report, err := Execute(t.Context(), cfg)

	if err != nil || report.Status != "docs-no-change" {
		t.Fatalf("Execute() = %q, %v, want docs-no-change", report.Status, err)
	}
	if !reflect.DeepEqual(report.Documentation, &want) {
		t.Errorf("documentation = %+v, want %+v", report.Documentation, &want)
	}
	observation := report.Observations[0]
	if observation.Before.ID != observation.After.ID {
		t.Errorf("candidate after repair = %q, want %q", observation.After.ID, observation.Before.ID)
	}
	if expected := []string{proof, link, filepath.Join(filepath.Dir(proof), "source.txt")}; !slices.Equal(observation.Declaration.Evidence, expected) {
		t.Errorf("report evidence = %v, want %v", observation.Declaration.Evidence, expected)
	}
	var manifest map[string]string
	readAgentJSON(t, filepath.Join(cfg.OutputDirectory, step, "evidence-sha256.json"), &manifest)
	if manifest[proof] != bytesDigest([]byte("original check")) {
		t.Errorf("evidence digest for %q = %q, want the original check's digest", proof, manifest[proof])
	}
	if _, err := os.Stat(filepath.Join(cfg.OutputDirectory, step, "evidence-repair")); !os.IsNotExist(err) {
		t.Fatal("expected local evidence binding without a repair turn")
	}
}

func TestDocumentationAuthorRepairsUnambiguousRelativeEvidence(t *testing.T) {
	for _, tc := range []struct {
		name, ref, file string
		evidenceFiles   map[string]string
		wantRejection   bool
	}{
		{name: "unique file", ref: "checks.txt", file: "checks.txt"},
		{name: "unique nested file", ref: "checks.txt", file: "logs/checks.txt"},
		{name: "nested path", ref: "logs/checks.txt", file: "logs/checks.txt", evidenceFiles: map[string]string{"other/checks.txt": "other check"}},
		{name: "ambiguous basename", ref: "checks.txt", file: "logs/checks.txt", evidenceFiles: map[string]string{"other/checks.txt": "other check"}, wantRejection: true},
		{name: "parent traversal", ref: "../checks.txt", file: "checks.txt", wantRejection: true},
		{name: "traversal within stage", ref: "logs/../checks.txt", file: "checks.txt", wantRejection: true},
		{name: "different directory", ref: "other/checks.txt", file: "logs/checks.txt", wantRejection: true},
	} {
		t.Run(tc.name, func(t *testing.T) {
			cfg := triageFixture(t, triageClassifier{"needed", "missing_guidance", "change_related", 1})
			step := "step-0001-docs-author"
			proof := filepath.Join(cfg.OutputDirectory, "evidence", step, tc.file)
			files := map[string]string{tc.file: "original check"}
			for path, content := range tc.evidenceFiles {
				files[path] = content
			}
			first := fmt.Sprintf(`{"checks":[{"id":"diff_scope","outcome":"pass","evidence":[%q]}]}`, tc.ref)
			replacement := fmt.Sprintf(`{%q:%q}`, tc.ref, proof)
			runtime := hostedContinuationFixture(t,
				hostedAuthorTurn{Session: hostedFixtureSession, Text: first, EvidenceFiles: files},
				hostedAuthorTurn{Session: hostedFixtureSession, Text: replacement},
			)
			cfg.Hosted, cfg.Workflow = true, ""
			cfg.RuntimeBinary, cfg.Profile, cfg.Environment = runtime.RuntimeBinary, runtime.Profile, runtime.Environment
			d, err := PrepareDocumentation(t.Context(), cfg)
			if err != nil {
				t.Fatal(err)
			}

			got, err := d.Run(t.Context(), workcycle.Invocation{Stage: doccycle.AuthorStage, Request: d.Request})

			_, archiveErr := os.Stat(filepath.Join(cfg.OutputDirectory, step, "evidence-repair", "stdout.jsonl"))
			if tc.wantRejection {
				if doccycle.RejectionCodeOf(err) != string(doccycle.RejectedEvidenceRelative) || !os.IsNotExist(archiveErr) {
					t.Fatalf("Run() error = %v, archive error = %v, want relative path rejection without a repair", err, archiveErr)
				}
				return
			}
			want := []workcycle.Result{{ID: "diff_scope", Outcome: "pass", Evidence: []string{proof}}}
			if err != nil || !reflect.DeepEqual(got.Checks, want) || !os.IsNotExist(archiveErr) {
				t.Fatalf("Run() checks = %+v, %v, archive error = %v, want %+v without another turn", got.Checks, err, archiveErr, want)
			}
		})
	}
}

func TestDocumentationAuthorSelectsAmongMatchingEvidencePaths(t *testing.T) {
	cfg := triageFixture(t, triageClassifier{"needed", "missing_guidance", "change_related", 1})
	stage := filepath.Join(cfg.OutputDirectory, "evidence", "step-0001-docs-author")
	missing := filepath.Join(cfg.OutputDirectory, "wrong", "assessment.md")
	second := filepath.Join(stage, "second", "assessment.md")
	firstResponse := fmt.Sprintf(`{"evidence":[%q]}`, missing)
	patch := fmt.Sprintf(`{%q:%q}`, missing, second)
	runtime := hostedContinuationFixture(t,
		hostedAuthorTurn{Session: hostedFixtureSession, Text: firstResponse, EvidenceFiles: map[string]string{
			"first/assessment.md":  "investigated the first claim",
			"second/assessment.md": "investigated the second claim",
			"unrelated.md":         "separate finding",
		}},
		hostedAuthorTurn{Session: hostedFixtureSession, Text: patch},
	)
	cfg.Hosted, cfg.Workflow = true, ""
	cfg.RuntimeBinary, cfg.Profile, cfg.Environment = runtime.RuntimeBinary, runtime.Profile, runtime.Environment
	d, err := PrepareDocumentation(t.Context(), cfg)
	if err != nil {
		t.Fatal(err)
	}

	response, err := d.Run(t.Context(), workcycle.Invocation{Stage: doccycle.AuthorStage, Request: d.Request})

	if err != nil || !slices.Equal(response.Evidence, []string{second}) {
		t.Fatalf("Run() evidence = %v, %v, want [%q]", response.Evidence, err, second)
	}
	prompt, err := os.ReadFile(filepath.Join(cfg.OutputDirectory, "step-0001-docs-author", "evidence-repair", "prompt.txt"))
	if err != nil {
		t.Fatal(err)
	}
	if !strings.Contains(string(prompt), fmt.Sprintf("%q", filepath.Join(stage, "first", "assessment.md"))) ||
		!strings.Contains(string(prompt), fmt.Sprintf("%q", second)) || strings.Contains(string(prompt), "unrelated.md") {
		t.Errorf("repair prompt = %q, want only the two matching paths", prompt)
	}
}

func TestDocumentationAuthorRejectsInvalidEvidenceCorrections(t *testing.T) {
	for _, tc := range []struct {
		name, patch, evidenceText, session, wantError string
		changeCandidate                               bool
	}{
		{name: "missing replacement", patch: `{}`, wantError: "must cover every missing reference"},
		{name: "nonexistent replacement", patch: `{"$missing":"$stage/absent.txt"}`, wantError: "invalid evidence replacement"},
		{name: "outside stage replacement", patch: `{"$missing":"$outside"}`, wantError: "invalid evidence replacement"},
		{name: "existing reference rewritten", patch: `{"$proof":"$proof"}`, wantError: "invalid evidence replacement"},
		{name: "decision rewritten", patch: `{"$missing":"$proof","documentation":{"decision":"needed"}}`, wantError: "decode evidence replacements"},
		{name: "evidence rewritten", patch: `{"$missing":"$proof"}`, evidenceText: "new evidence", wantError: "evidence changed"},
		{name: "candidate rewritten", patch: `{"$missing":"$proof"}`, changeCandidate: true, wantError: "candidate changed"},
		{name: "different session", patch: `{"$missing":"$proof"}`, session: "ses_0123456789abOTHERX12345678", wantError: "original documentation author session"},
	} {
		t.Run(tc.name, func(t *testing.T) {
			cfg := triageFixture(t, triageClassifier{"needed", "missing_guidance", "change_related", 1})
			stage := filepath.Join(cfg.OutputDirectory, "evidence", "step-0001-docs-author")
			proof := filepath.Join(stage, "checks.txt")
			missing := filepath.Join(cfg.OutputDirectory, "wrong", "checks.txt")
			outside := filepath.Join(cfg.Workspace, "engine", "code.txt")
			first := fmt.Sprintf(`{"evidence":[%q,%q]}`, missing, proof)
			session := tc.session
			if session == "" {
				session = hostedFixtureSession
			}
			patch := strings.NewReplacer("$missing", missing, "$proof", proof, "$outside", outside, "$stage", stage).Replace(tc.patch)
			runtime := hostedContinuationFixture(t,
				hostedAuthorTurn{Session: hostedFixtureSession, Text: first, EvidenceText: "original check"},
				hostedAuthorTurn{Session: session, Text: patch, EvidenceText: tc.evidenceText, ChangeCandidate: tc.changeCandidate},
			)
			cfg.Hosted, cfg.Workflow = true, ""
			cfg.RuntimeBinary, cfg.Profile, cfg.Environment = runtime.RuntimeBinary, runtime.Profile, runtime.Environment
			d, err := PrepareDocumentation(t.Context(), cfg)
			if err != nil {
				t.Fatal(err)
			}

			_, err = d.Run(t.Context(), workcycle.Invocation{Stage: doccycle.AuthorStage, Request: d.Request})

			if doccycle.RejectionCodeOf(err) != string(doccycle.RejectedEvidenceMissing) || !strings.Contains(err.Error(), tc.wantError) {
				t.Fatalf("Run() error = %v, want evidence-file-missing with %q", err, tc.wantError)
			}
		})
	}
}

func TestDocumentationAuthorDoesNotRepairEvidenceAfterFormatCorrection(t *testing.T) {
	cfg := triageFixture(t, triageClassifier{"needed", "missing_guidance", "change_related", 1})
	stage := filepath.Join(cfg.OutputDirectory, "step-0001-docs-author")
	missing := filepath.Join(cfg.OutputDirectory, "wrong", "checks.txt")
	correctedFormat := fmt.Sprintf(`{"evidence":[%q]}`, missing)
	runtime := hostedContinuationFixture(t,
		hostedAuthorTurn{Session: hostedFixtureSession, Text: correctedFormat + " {}", EvidenceText: "original check"},
		hostedAuthorTurn{Session: hostedFixtureSession, Text: correctedFormat},
	)
	cfg.Hosted, cfg.Workflow = true, ""
	cfg.RuntimeBinary, cfg.Profile, cfg.Environment = runtime.RuntimeBinary, runtime.Profile, runtime.Environment
	d, err := PrepareDocumentation(t.Context(), cfg)
	if err != nil {
		t.Fatal(err)
	}

	_, err = d.Run(t.Context(), workcycle.Invocation{Stage: doccycle.AuthorStage, Request: d.Request})

	if doccycle.RejectionCodeOf(err) != string(doccycle.RejectedEvidenceMissing) {
		t.Errorf("Run() error = %v, want evidence-file-missing", err)
	}
	repairs, err := filepath.Glob(filepath.Join(stage, "*-repair", "stdout.jsonl"))
	want := filepath.Join(stage, "format-repair", "stdout.jsonl")
	if err != nil || !slices.Equal(repairs, []string{want}) {
		t.Errorf("repair invocations = %v, %v, want only %q", repairs, err, want)
	}
}

func TestDocumentationSingleDecision(t *testing.T) {
	const result = `{"documentation":{"decision":"no_change","issue_comment":"Covered."}}`
	for _, input := range []string{result, result + "}", "```json\n" + result + "\n```", result + "\n" + result} {
		got, err := decodeDocumentationResponse(input)
		if err != nil || got.Documentation == nil || got.Documentation.IssueComment != "Covered." {
			t.Errorf("input %q: %v", input, err)
		}
	}
	for _, input := range []string{result + " {}", result + "}}", result + "} {}", result + " trailing", result + strings.Replace(result, "Covered.", "Changed.", 1), result + result + " {}", "null"} {
		if _, err := decodeDocumentationResponse(input); err == nil {
			t.Errorf("accepted %q", input)
		}
	}
}

func TestDocumentationLocalRepairIgnoresUnreferencedBuildLinks(t *testing.T) {
	cfg := triageFixture(t, triageClassifier{"needed", "missing_guidance", "change_related", 1})
	d, err := PrepareDocumentation(t.Context(), cfg)
	if err != nil {
		t.Fatal(err)
	}
	root := cfg.OutputDirectory
	stage := filepath.Join(root, "step-0001-docs-author")
	evidence := filepath.Join(root, "evidence", filepath.Base(stage))
	for _, dir := range []string{stage, filepath.Join(evidence, "fetch-work"), filepath.Join(evidence, "logs")} {
		if err := os.MkdirAll(dir, 0700); err != nil {
			t.Fatal(err)
		}
	}
	log := filepath.Join(evidence, "logs", "index.log")
	if err := os.WriteFile(log, []byte("index built"), 0600); err != nil {
		t.Fatal(err)
	}
	outside := t.TempDir()
	if err := os.WriteFile(filepath.Join(outside, "index.log"), []byte("outside"), 0600); err != nil {
		t.Fatal(err)
	}
	link := filepath.Join(evidence, "fetch-work", "help")
	if err := os.Symlink(outside, link); err != nil {
		t.Fatal(err)
	}
	bad := filepath.Join(root, "missing", "evidence", filepath.Base(stage), "logs", "index.log")
	for _, ref := range []string{bad, "logs/index.log", "index.log"} {
		r := workcycle.Response{Evidence: []string{ref}}
		got, err := d.repairDocumentationEvidence(t.Context(), cfg, stage, evidence, nil, "", r, d.verifyArtifacts(r, evidence))
		if err != nil || !slices.Equal(got.Evidence, []string{log}) {
			t.Errorf("local correction of %q = %v, %v", ref, got.Evidence, err)
		}
	}
	for _, ref := range []string{filepath.Join(link, "index.log"), "fetch-work/help/index.log"} {
		r := workcycle.Response{Evidence: []string{bad, ref}}
		if _, err := d.repairDocumentationEvidence(t.Context(), cfg, stage, evidence, nil, "", r, d.verifyArtifacts(r, evidence)); doccycle.RejectionCodeOf(err) != string(doccycle.RejectedEvidenceScope) {
			t.Fatalf("expected rejection of %q outside the stage, got %v", ref, err)
		}
	}
}

func TestAuthorReadsSelectedTriageAttachmentsWithoutAPlan(t *testing.T) {
	runtime := hostedContinuationFixture(t, hostedAuthorTurn{Session: hostedFixtureSession, Text: `{"documentation":{"decision":"no_change","issue_comment":"Covered."}}`}, hostedAuthorTurn{})
	cfg := triageFixture(t, triageClassifier{"needed", "missing_guidance", "change_related", 1})
	cfg.Hosted, cfg.Workflow = true, ""
	cfg.RuntimeBinary, cfg.Profile, cfg.Environment = runtime.RuntimeBinary, runtime.Profile, runtime.Environment
	cfg.Context.AttachmentsAsFiles = true
	cfg.Context.Attachments = []string{"changes.json", "decisions.json"}
	for i, old := range []string{"packet.json", "jev-report.json"} {
		if err := os.Rename(filepath.Join(cfg.TaskDirectory, old), filepath.Join(cfg.TaskDirectory, cfg.Context.Attachments[i])); err != nil {
			t.Fatal(err)
		}
	}
	cfg.DocumentationTriage.PacketPath = "changes.json"
	cfg.DocumentationTriage.ReportPath = filepath.Join(cfg.TaskDirectory, "decisions.json")
	d, err := PrepareDocumentation(t.Context(), cfg)
	if err != nil {
		t.Fatal(err)
	}
	if _, err = d.Run(t.Context(), workcycle.Invocation{Stage: doccycle.AuthorStage, Request: d.Request}); err != nil {
		t.Fatal(err)
	}
	data, err := os.ReadFile(filepath.Join(cfg.OutputDirectory, "step-0001-docs-author", "prompt.txt"))
	if err != nil {
		t.Fatal(err)
	}
	prompt := string(data)
	for _, file := range []string{"packet.json", "jev-report.json", "plan.json"} {
		if strings.Contains(prompt, file) {
			t.Errorf("prompt refers to unavailable %s", file)
		}
	}
	for _, file := range cfg.Context.Attachments {
		if !strings.Contains(prompt, filepath.Join(cfg.TaskDirectory, file)) {
			t.Errorf("prompt omits the absolute path for %s", file)
		}
	}
}
