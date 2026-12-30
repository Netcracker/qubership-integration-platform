package main

import (
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"testing"

	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/agentsignature"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/docgithub"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/docpacket"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/doctriage"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/jev"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/localwork"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/workcycle"
)

type fixtureTransport func(*http.Request) (*http.Response, error)

func (f fixtureTransport) RoundTrip(request *http.Request) (*http.Response, error) { return f(request) }

type handoffScenario struct {
	classifier                               string
	newPage                                  bool
	question                                 string
	route                                    string
	patch, omitCheck, supplemental, lockOnly bool
}

func TestHostedDocumentationHandoffRestoresFreshCandidate(t *testing.T) {
	for _, tc := range []handoffScenario{
		{route: "docs-write", patch: true},
		{route: "docs-assess", patch: true},
		{route: "docs-assess", patch: false},
		{route: "docs-no-change", patch: false},
	} {
		t.Run(fmt.Sprintf("%s-patch-%t", tc.route, tc.patch), func(t *testing.T) {
			checkHostedHandoff(t, tc)
		})
	}
}

func TestHostedDocumentationUsesConfiguredClassifier(t *testing.T) {
	checkHostedHandoff(t, handoffScenario{route: "docs-no-change", classifier: "typesafe/jev-1.14"})
}

func TestHostedDocumentationStopsWithoutHandoff(t *testing.T) {
	for _, kind := range []string{"needs-human", "verification-blocked"} {
		t.Run(kind, func(t *testing.T) {
			checkHostedHandoff(t, handoffScenario{route: "docs-assess", question: kind})
		})
	}
}

func TestHostedDocumentationAsksBeforeAddingAPage(t *testing.T) {
	output := checkHostedHandoff(t, handoffScenario{route: "docs-assess", newPage: true, question: "needs-human"})
	var report workcycle.Report
	if err := read(filepath.Join(output, "work", "report.json"), &report); err != nil || report.Question == nil || !strings.Contains(report.Question.Text, "help/docs/new.md") {
		t.Fatalf("new page question = %+v, error %v, want the proposed page path", report.Question, err)
	}
}

func TestHostedDocumentationPreservesRejectedDiff(t *testing.T) {
	checkHostedHandoff(t, handoffScenario{route: "docs-assess", patch: true, omitCheck: true})
}

func TestSupplementalPRRequiresAuthorAndSurvivesHandoff(t *testing.T) {
	checkHostedHandoff(t, handoffScenario{route: "docs-assess", supplemental: true})
}

func TestLockfileOnlySupplementalPRSurvivesHandoff(t *testing.T) {
	checkHostedHandoff(t, handoffScenario{route: "docs-assess", supplemental: true, lockOnly: true})
}

func checkHostedHandoff(t *testing.T, tc handoffScenario) string {
	t.Helper()
	ctx := context.Background()
	root := t.TempDir()
	t.Setenv("AGENT_DOCS_JEV_MODEL", tc.classifier)
	t.Setenv("AGENT_TRIAGE_JEV_MODEL", "typesafe/jev-1.13")
	t.Setenv("OPENROUTER_API_KEY", "fixture-openrouter-key")
	t.Setenv("GITHUB_TOKEN", "fixture-github-token")
	t.Setenv("GH_ACCESS_TOKEN", "fixture-access-token")
	t.Setenv("AGENT_PROJECT_TOKEN", "fixture-project-token")
	source := filepath.Join(root, "source")
	workspace := filepath.Join(root, "candidate")
	prepared := filepath.Join(root, "prepared")
	output := filepath.Join(root, "output")
	handoff := filepath.Join(root, "handoff")
	for name, content := range map[string]string{
		"AGENTS.md":                                       "Follow project conventions.\n",
		".agents/skills/docs-authoring/SKILL.md":          "Document shipped behavior.\n",
		".agents/skills/english-developer-style/SKILL.md": "Write for developers.\n",
		"help/README.md":                                  "# Help\n",
		"help/docs/readme.md":                             "# Help\n\nOld instruction.\n",
	} {
		writeFixtureFile(t, filepath.Join(source, name), content, 0600)
	}
	for _, args := range [][]string{{"init", "-q", "--initial-branch=main"}, {"add", "."}, {"-c", "user.name=Test", "-c", "user.email=test@example.test", "commit", "-qm", "baseline"}} {
		if err := git(ctx, source, args...); err != nil {
			t.Fatal(err)
		}
	}
	base, err := exec.Command("git", "-C", source, "rev-parse", "HEAD").Output()
	if err != nil {
		t.Fatal(err)
	}
	sha := strings.TrimSpace(string(base))
	plan := docgithub.Plan{
		Version: "docs-plan-v2", IssueState: "closed", Repository: "org/repo", IssueNumber: 1, IssueNodeID: "ISSUE",
		IssueTitle: "Document behavior", IssueBodyHash: docgithub.Digest("Issue body"), DefaultBranch: "main", BaseSHA: sha,
		Project:         docgithub.Project{ID: "PROJECT", Number: 12, ItemID: "ITEM", StatusFieldID: "FIELD", ReviewOptionID: "REVIEW", DoneOptionID: "DONE", ReviewStatus: "In doc review", DoneStatus: "Done"},
		ImplementingPRs: []docpacket.PR{{Number: 2, MergeSHA: sha, Target: "main"}},
	}
	issue, err := json.Marshal(docpacket.Issue{Number: 1, Title: plan.IssueTitle, Body: "Issue body", PRs: plan.ImplementingPRs})
	if err != nil {
		t.Fatal(err)
	}
	packet := doctriage.Packet{
		ID: "issue-1", Scope: "Complete issue change", Repository: plan.Repository, Issue: issue,
		BaseSHA: sha, HeadSHA: sha, DocsSHA: sha, ChangedPaths: []string{"engine/file.go"},
		Diff: "implementation diff", Documentation: []doctriage.Document{{Path: "help/docs/readme.md", Content: "Old instruction."}}, Complete: true,
	}
	if tc.supplemental {
		if !tc.lockOnly {
			writeFixtureFile(t, filepath.Join(source, "engine/consumer.go"), "updated consumer", 0600)
		}
		writeFixtureFile(t, filepath.Join(source, "package-lock.json"), "root dependency contents", 0600)
		writeFixtureFile(t, filepath.Join(source, "ui/package-lock.json"), "nested dependency contents", 0600)
		if err := git(ctx, source, "add", "."); err != nil {
			t.Fatal(err)
		}
		if err := git(ctx, source, "-c", "user.name=Test", "-c", "user.email=test@example.test", "commit", "-qm", "reference issue"); err != nil {
			t.Fatal(err)
		}
		head, err := exec.Command("git", "-C", source, "rev-parse", "HEAD").Output()
		if err != nil {
			t.Fatal(err)
		}
		sha = strings.TrimSpace(string(head))
		plan.BaseSHA, packet.DocsSHA = sha, sha
		plan.SupplementalPRs = []docgithub.SupplementalPR{{Number: 3, MergeSHA: sha}}
		packet.MarkImplementationIncomplete("Review supplemental PR #3.")
	}
	plan.PacketSHA256 = docgithub.Digest(packet)
	plan.ID = docgithub.Digest(plan)
	task := "The existing instruction matches the implementation.\n"
	if tc.question != "" {
		task = "Ask: " + tc.question + "\n"
	}
	if tc.patch {
		task = "Update the outdated instruction.\n"
	}
	if tc.newPage {
		task = "Update the instructions and create a page.\n"
	}
	if tc.omitCheck {
		task += "Omit a required check in the fixture response.\n"
	}
	writeFixtureFile(t, filepath.Join(prepared, "task.md"), task, 0600)
	cfg := docpacket.Config{RepositoryPath: source, DocsRef: sha, ResolvePRHead: func(_ context.Context, pr docpacket.PR) (docpacket.PRHead, error) {
		return docpacket.PRHead{SHA: pr.MergeSHA, CommitCount: 1}, nil
	}}
	if err := prepareSupplementalDiffs(ctx, cfg, plan.SupplementalPRs, prepared); err != nil {
		t.Fatal(err)
	}
	if err := save(filepath.Join(prepared, "plan.json"), plan); err != nil {
		t.Fatal(err)
	}
	if err := save(filepath.Join(prepared, "packet.json"), packet); err != nil {
		t.Fatal(err)
	}
	requests := make(chan string, 8)
	transport := http.DefaultTransport
	t.Cleanup(func() { http.DefaultTransport = transport })
	http.DefaultTransport = fixtureTransport(func(r *http.Request) (*http.Response, error) {
		if r.URL.Host != "openrouter.ai" || r.Header.Get("Authorization") != "Bearer fixture-openrouter-key" {
			return nil, fmt.Errorf("invalid upstream request")
		}
		defer r.Body.Close()
		var body jev.Request
		if err := json.NewDecoder(r.Body).Decode(&body); err != nil {
			return nil, err
		}
		var data []byte
		switch r.URL.Path {
		case "/api/alpha/decisions":
			choices := map[string]string{"documentation_action": "no_change", "documentation_reason": "outside_help_scope", "change_attribution": "unchanged"}
			if tc.route != "docs-no-change" {
				choices = map[string]string{"documentation_action": "needed", "documentation_reason": "stale_guidance", "change_attribution": "change_related"}
			}
			answers := make(map[string]jev.Answer)
			for name, question := range body.Questions {
				probabilities := make(map[string]float64)
				for option := range question.Criteria {
					probabilities[option] = 0
				}
				probabilities[choices[name]] = 1
				if tc.route == "docs-assess" && name == "documentation_action" {
					probabilities[choices[name]] = .68
					probabilities["no_change"] = .32
				}
				answers[name] = jev.Answer{Type: "choice", Choice: choices[name], Probabilities: probabilities}
			}
			data, _ = json.Marshal(map[string]any{"id": "decision", "model": body.Model, "answers": answers, "usage": map[string]any{"output_tokens": 30, "cost": .004}})
		case "/api/v1/chat/completions":
			data = fmt.Appendf(nil, `{"id":"native-%d","model":%q,"usage":{"prompt_tokens":100,"completion_tokens":10,"cost":0.001,"prompt_tokens_details":{"cached_tokens":0}}}`, len(requests), body.Model)
		default:
			return nil, fmt.Errorf("unexpected OpenRouter path %s", r.URL.Path)
		}
		requests <- body.Model
		return &http.Response{StatusCode: 200, Header: http.Header{"Content-Type": []string{"application/json"}}, Body: io.NopCloser(strings.NewReader(string(data)))}, nil
	})
	runtime := filepath.Join(root, "opencode")
	writeFixtureFile(t, runtime, hostedRuntimeFixture, 0700)
	var stdout bytes.Buffer
	workErr := run(ctx, &stdout, []string{
		"work", "--hosted", "--prepared", prepared, "--source", source, "--workspace", workspace, "--output", output,
		"--runtime", runtime, "--runtime-version", "opencode v2.6.7", "--model", "openrouter/openai/gpt-6-luna", "--effort", "medium",
		"--handoff", handoff,
	})
	if tc.omitCheck {
		if workErr == nil || workErr.Error() != "missing required documentation checks: documentation_index" {
			t.Fatalf("unexpected work error: %v", workErr)
		}
		if _, err := os.Lstat(handoff); !os.IsNotExist(err) {
			t.Fatalf("failed work created a publication handoff: %v", err)
		}
		workDir := filepath.Join(output, "work")
		checkRejectedDiff(t, source, workspace, prepared, workDir, sha)
		var report workcycle.Report
		if err := read(filepath.Join(workDir, "report.json"), &report); err != nil {
			t.Fatal(err)
		}
		notice := documentationStopNotice(prepared, workDir, report)
		if notice == nil || notice.Reason != "rejected" || !strings.HasSuffix(notice.Signature.Line(), "<sub>🤖 openai/gpt-6-luna medium out=40 usd=0.005</sub>") || !strings.Contains(notice.Signature.Line(), "typesafe/jev-1.16 out=30 usd=0.004") {
			t.Fatalf("unexpected stop notice: %+v", notice)
		}
		t.Setenv("OPENROUTER_API_KEY", "openai/gpt-6-luna")
		notice = documentationStopNotice(prepared, workDir, report)
		if notice == nil || notice.Reason != "rejected" || notice.Signature.Line() != "" {
			t.Fatalf("stop notice exposed a credential: %+v", notice)
		}
		return output
	}
	if tc.question != "" {
		if _, err := os.Lstat(handoff); !os.IsNotExist(err) {
			t.Fatalf("%s created a publication handoff: %v", tc.question, err)
		}
		if tc.question == "verification-blocked" {
			if workErr == nil || !strings.Contains(workErr.Error(), tc.question) || stdout.Len() != 0 {
				t.Fatalf("blocked work returned %q, %v, want only a verification error", stdout.String(), workErr)
			}
			return output
		}
	}
	if workErr != nil {
		t.Fatal(workErr)
	}
	wantStatus := "docs-no-change"
	if tc.patch {
		wantStatus = "docs-ready-for-pr"
	} else if tc.question != "" {
		wantStatus = tc.question
	}
	var result map[string]any
	if err := json.Unmarshal(stdout.Bytes(), &result); err != nil {
		t.Fatal(err)
	}
	if result["status"] != wantStatus || result["publishable"] != (tc.question == "") {
		t.Fatalf("work returned %v, want status %q and publishable=%t", result, wantStatus, tc.question == "")
	}
	if tc.question != "" {
		return output
	}
	classifier := tc.classifier
	if classifier == "" {
		classifier = jev.DefaultModel
	}
	models := []string{classifier}
	if tc.supplemental {
		models = nil
		diff, err := os.ReadFile(filepath.Join(handoff, "task", "supplemental-3.diff"))
		if err != nil || strings.Contains(string(diff), "updated consumer") == tc.lockOnly ||
			!strings.Contains(string(diff), "\tpackage-lock.json\n") ||
			!strings.Contains(string(diff), "\tui/package-lock.json\n") || !strings.Contains(string(diff), "omits package-lock.json") ||
			strings.Contains(string(diff), "dependency contents") {
			t.Fatalf("unexpected supplemental diff %q: %v", diff, err)
		}
	}
	if tc.route != "docs-no-change" {
		models = append(models, "openai/gpt-6-luna")
	}
	for _, want := range models {
		select {
		case got := <-requests:
			if got != want {
				t.Fatalf("requested %s, want %s", got, want)
			}
		default:
			t.Fatalf("missing OpenRouter request for %s", want)
		}
	}
	if len(requests) != 0 {
		t.Fatalf("unexpected extra model requests: %d", len(requests))
	}
	expected := []string{"feedback.json"}
	excluded := []string{"work/step-0001-docs-author/home", "work/step-0001-docs-author/stdout.jsonl", "work/evidence/step-0001-docs-author/unlisted", "work/step-0002-docs-review"}
	if tc.route != "docs-no-change" {
		expected = append(expected, "work/provider-usage.json", "work/step-0001-docs-author/observed-agent.json")
	} else {
		excluded = append(excluded, "work/provider-usage.json", "work/step-0001-docs-author")
	}
	if tc.patch {
		expected = append(expected, "work/candidate-files/help/docs/readme.md")
	} else {
		excluded = append(excluded, "work/candidate-files")
	}
	for _, name := range expected {
		if _, err := os.Stat(filepath.Join(handoff, name)); err != nil {
			t.Fatal(err)
		}
	}
	for _, name := range excluded {
		if _, err := os.Lstat(filepath.Join(handoff, name)); !os.IsNotExist(err) {
			t.Fatalf("private or unlisted file in handoff: %s (%v)", name, err)
		}
	}
	if err := git(ctx, source, "worktree", "remove", "--force", workspace); err != nil {
		t.Fatal(err)
	}
	publisherWorkspace := filepath.Join(root, "publisher")
	publishedRun := filepath.Join(handoff, "work")
	if err := restore(ctx, prepared, publishedRun, source, publisherWorkspace); err != nil {
		t.Fatal(err)
	}
	patched, err := os.ReadFile(filepath.Join(publisherWorkspace, "help/docs/readme.md"))
	wantPage, wantSignature := "# Help\n\nOld instruction.\n", "<sub>🤖 "+classifier+" out=30 usd=0.004</sub>"
	if tc.route != "docs-no-change" {
		wantSignature = "<sub>🤖 openai/gpt-6-luna medium out=40 usd=0.005</sub>"
	}
	if tc.supplemental {
		wantSignature = "<sub>🤖 openai/gpt-6-luna medium in=100 cached=0 out=10 usd=0.001</sub>"
	}
	if tc.patch {
		wantPage = "# Help\n\nUpdated instruction.\n"
	}
	if err != nil || string(patched) != wantPage {
		t.Fatal(string(patched), err)
	}
	signature, err := agentsignature.ReadRun(publishedRun)
	if err != nil || signature.Line() != wantSignature {
		t.Fatal(signature.Line(), err)
	}
	var report workcycle.Report
	if err := read(filepath.Join(publishedRun, "report.json"), &report); err != nil {
		t.Fatal(err)
	}
	wantObservations := 1
	if tc.route == "docs-no-change" {
		wantObservations = 0
	}
	if report.Request.DocumentationEntry.Route != tc.route || report.Workflow != "docs-author" || len(report.Observations) != wantObservations {
		t.Fatalf("unexpected author report: %s, %s, %d observations", report.Request.DocumentationEntry.Route, report.Workflow, len(report.Observations))
	}
	if tc.route == "docs-write" {
		rejectInvalidAuthorProof(t, plan, publishedRun, publisherWorkspace)
	}
	leaked := filepath.Join(output, "task/task.md")
	writeFixtureFile(t, leaked, "fixture-openrouter-key", 0600)
	rejected := filepath.Join(root, "rejected-handoff")
	if err := exportHandoff(ctx, plan, output, publisherWorkspace, rejected); err == nil || !strings.Contains(err.Error(), "controller credential") {
		t.Fatal("handoff accepted a controller credential", err)
	}
	if _, err := os.Lstat(rejected); !os.IsNotExist(err) {
		t.Fatal("rejected handoff left transferable files", err)
	}
	return output
}

func checkRejectedDiff(t *testing.T, source, workspace, prepared, runDir, base string) {
	t.Helper()
	ctx := context.Background()
	output := filepath.Join(t.TempDir(), "rejected.patch")
	if err := run(ctx, io.Discard, []string{"rejected-diff", "--prepared", prepared, "--run", runDir, "--workspace", workspace, "--output", output}); err != nil {
		t.Fatal(err)
	}
	restored := filepath.Join(t.TempDir(), "restored")
	if err := git(ctx, source, "worktree", "add", "--detach", restored, base); err != nil {
		t.Fatal(err)
	}
	if err := git(ctx, restored, "apply", output); err != nil {
		t.Fatal(err)
	}
	body, err := os.ReadFile(filepath.Join(restored, "help/docs/readme.md"))
	if err != nil || string(body) != "# Help\n\nUpdated instruction.\n" {
		t.Fatal(string(body), err)
	}

	reportPath := filepath.Join(runDir, "report.json")
	var report workcycle.Report
	if err := read(reportPath, &report); err != nil {
		t.Fatal(err)
	}
	for _, tc := range []struct {
		name, path, content, problem string
		symlink                      bool
	}{
		{"credential", "help/docs/readme.md", "fixture-openrouter-key", "controller credential", false},
		{"organization bot token", "help/docs/readme.md", "fixture-access-token", "controller credential", false},
		{"project token", "help/docs/readme.md", "fixture-project-token", "controller credential", false},
		{"binary file", "help/docs/readme.md", "\x00private data", "requires text files", false},
		{"outside help", "help/README.md", "Unexpected edit.", "outside the supported help scope", false},
		{"symlink", "help/docs/readme.md", "../README.md", "requires regular files", true},
		{"untracked file", "help/docs/other.md", "Unexpected file.", "requires tracked paths", false},
	} {
		t.Run(tc.name, func(t *testing.T) {
			if err := git(ctx, workspace, "restore", "--", "help"); err != nil {
				t.Fatal(err)
			}
			target := filepath.Join(workspace, tc.path)
			if tc.symlink {
				if err := os.Remove(target); err != nil {
					t.Fatal(err)
				}
				if err := os.Symlink(tc.content, target); err != nil {
					t.Fatal(err)
				}
			} else {
				writeFixtureFile(t, target, tc.content, 0600)
			}
			snapshot, err := localwork.SnapshotWorkspace(ctx, workspace, base)
			if err != nil {
				t.Fatal(err)
			}
			report.Candidate = snapshot
			if err := save(reportPath, report); err != nil {
				t.Fatal(err)
			}
			output := filepath.Join(t.TempDir(), "rejected.patch")
			err = exportRejectedDiff(ctx, prepared, runDir, workspace, output)
			if err == nil || !strings.Contains(err.Error(), tc.problem) {
				t.Fatalf("unexpected diff validation: %v", err)
			}
			if _, err := os.Lstat(output); !os.IsNotExist(err) {
				t.Fatalf("unsafe diff left a file: %v", err)
			}
		})
	}
}

func rejectInvalidAuthorProof(t *testing.T, plan docgithub.Plan, runDir, workspace string) {
	t.Helper()
	reportPath := filepath.Join(runDir, "report.json")
	receiptPath := filepath.Join(runDir, "receipt.json")
	original, err := os.ReadFile(reportPath)
	if err != nil {
		t.Fatal(err)
	}
	var receipt map[string]any
	if err := read(receiptPath, &receipt); err != nil {
		t.Fatal(err)
	}
	for _, tc := range []struct {
		name   string
		damage func(*workcycle.Report)
	}{
		{"missing required check", func(r *workcycle.Report) {
			r.Observations[0].Declaration.Checks = r.Observations[0].Declaration.Checks[1:]
		}},
		{"independent approval", func(r *workcycle.Report) {
			r.Observations = append(r.Observations, workcycle.Observation{Stage: "docs-review"})
		}},
		{"failed additional check", func(r *workcycle.Report) {
			r.Observations[0].Declaration.Checks[4].Outcome = "fail"
		}},
		{"duplicate required check", func(r *workcycle.Report) {
			r.Observations[0].Declaration.Checks[4] = r.Observations[0].Declaration.Checks[0]
		}},
		{"routing evidence reused for a check", func(r *workcycle.Report) {
			r.Observations[0].Declaration.Checks[0].Evidence = r.Request.DocumentationEntry.Evidence
		}},
	} {
		t.Run(tc.name, func(t *testing.T) {
			var report workcycle.Report
			if err := json.Unmarshal(original, &report); err != nil {
				t.Fatal(err)
			}
			tc.damage(&report)
			if err := save(reportPath, report); err != nil {
				t.Fatal(err)
			}
			body, err := os.ReadFile(reportPath)
			if err != nil {
				t.Fatal(err)
			}
			receipt["report_sha256"] = fmt.Sprintf("%x", sha256.Sum256(body))
			if err := save(receiptPath, receipt); err != nil {
				t.Fatal(err)
			}
			if _, err := docgithub.ValidateCandidate(context.Background(), plan, runDir, workspace); err == nil {
				t.Fatal("publication accepted an invalid author proof")
			}
		})
	}
}

func writeFixtureFile(t *testing.T, path, text string, mode os.FileMode) {
	t.Helper()
	if err := os.MkdirAll(filepath.Dir(path), 0700); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(path, []byte(text), mode); err != nil {
		t.Fatal(err)
	}
}

// editorconfig-checker-disable: preserve Python indentation.
const hostedRuntimeFixture = `#!/usr/bin/env python3
import json, os, sqlite3, sys, urllib.request
from pathlib import Path

assert 'OPENROUTER_API_KEY' not in os.environ
assert 'GITHUB_TOKEN' not in os.environ
assert 'GH_ACCESS_TOKEN' not in os.environ
assert 'AGENT_PROJECT_TOKEN' not in os.environ
if sys.argv[1] == '--version':
    print('opencode v2.6.7')
    sys.exit(0)

model, variant = sys.argv[sys.argv.index('--model') + 1].split('#')
prompt = Path(sys.argv[sys.argv.index('--file') + 1]).read_text()
invocation = json.loads(prompt.split('Controller input:\n', 1)[1].split('\n\nSource base commit:', 1)[0])
stage = invocation['stage']
assert stage == 'docs-author'
task = Path(os.environ['DOCS_TASK'])
assert str(task / 'packet.json') in prompt and str(task / 'jev-report.json') in prompt
assert '$DOCS_TASK/plan.json' in prompt
assert all((task / name).is_file() for name in ('packet.json', 'plan.json', 'jev-report.json'))
assert '$DOCS_ROUTING' in prompt and json.loads(Path(os.environ['DOCS_ROUTING']).read_text())['route'] in ('docs-assess', 'docs-write')
scratch = Path(os.environ['DOCS_SCRATCH'])
assert scratch.is_dir() and not scratch.is_relative_to(Path(os.environ['DOCS_EVIDENCE']))
assert Path(os.environ['DOCS_FETCH']) == Path.cwd() / 'ui/scripts/fetch-documentation.mjs'
docs = json.loads((scratch / '.documentation-config.json').read_text())['documentation']
assert docs == {'source': 'local', 'path': str(Path.cwd() / 'help/docs')}
assert 'DOCS_SCRATCH' in prompt and 'DOCS_EVIDENCE' in prompt
assert 'markdownlint --config .github/linters/.markdownlint.json' in prompt
assert 'If prior state can prevent an update' in prompt
assert 'Complete the investigation, any needed edit, and your own final checks in this session.' in prompt
assert 'one passing result for each required ID: diff_scope, source_facts, structure_links, documentation_index.' in prompt
config = json.loads(os.environ['OPENCODE_CONFIG_CONTENT'])
assert config['experimental']['subagent_depth'] == 0
for action in ('subagent', 'websearch', 'question'):
    assert {'action': action, 'resource': '*', 'effect': 'deny'} in config['permissions']
provider = config['providers']['openrouter']['settings']
assert provider['baseURL'].startswith('http://127.0.0.1:')
assert provider['apiKey'] == 'qip-local-provider-relay'
remote_model = model.removeprefix('openrouter/')
request = urllib.request.Request(provider['baseURL'] + '/chat/completions', data=json.dumps({'model': remote_model}).encode(),
    headers={'Authorization': 'Bearer ' + provider['apiKey'], 'Content-Type': 'application/json'})
with urllib.request.urlopen(request, timeout=10) as reply:
    assert json.load(reply)['model'] == remote_model

db_path = Path(os.environ['XDG_DATA_HOME']) / 'opencode/opencode.db'
db_path.parent.mkdir(parents=True)
db = sqlite3.connect(db_path)
db.executescript('CREATE TABLE session_v2(id TEXT, parent_id TEXT); CREATE TABLE session_message(id INTEGER, session_id TEXT, type TEXT, data TEXT);')
db.execute("INSERT INTO session_v2 VALUES ('fixture', NULL)")
db.execute("INSERT INTO session_message VALUES (1, 'fixture', 'assistant', ?)", [json.dumps({'model': {'providerID': 'openrouter', 'id': remote_model, 'variant': variant}})])
db.commit()
db.close()

home = Path(os.environ['HOME'])
evidence = home.parent.parent / 'evidence' / home.parent.name
proof = evidence / 'proof.txt'
proof.write_text('Checked the documentation against the implementation.\n')
(evidence / 'unlisted').write_text('fixture-openrouter-key')
refs = [str(proof)]
doc = {'decision': 'needed', 'reason': 'stale_guidance', 'summary': 'Update the outdated instruction.',
       'claims': [{'id': 'instruction', 'behavior': 'Reader instruction', 'attribution': 'change_related',
                   'needs_change': True, 'source_evidence': refs, 'documentation_evidence': refs, 'action': 'Update the existing page.'}],
       'pr_title': 'docs: update the instruction', 'pr_body': 'Document the shipped behavior. Related #1'}
response = {'evidence': refs}
if invocation['request']['task'].startswith('Update'):
    Path('help/docs/readme.md').write_text('# Help\n\nUpdated instruction.\n')
    if 'create a page' in invocation['request']['task']:
        Path('help/docs/new.md').write_text('# New instructions\n')
    response['checks'] = [{'id': check['id'], 'outcome': 'pass', 'evidence': refs} for check in invocation['request']['required_checks']]
    if 'Omit a required check' in invocation['request']['task']:
        response['checks'].pop()
    output = evidence / 'markdownlint.out'
    output.write_bytes(b'')
    report = evidence / 'markdownlint-result.txt'
    report.write_text('command=markdownlint help/docs/readme.md\nexit_code=0\n')
    response['checks'].append({'id': 'markdownlint', 'outcome': 'pass', 'evidence': [str(report), str(output)]})
else:
    doc.update(decision='no_change', reason='already_covered', issue_comment='The existing instruction still matches the implementation.')
    doc['claims'][0].update(attribution='unchanged', needs_change=False, action='Keep the existing instruction.')
if invocation['request']['task'].startswith('Ask: '):
    response['question'] = {'kind': invocation['request']['task'].split()[1], 'text': 'Which release applies?',
                            'needed': 'Confirm the release.', 'evidence': refs}
else:
    response['documentation'] = doc
print(json.dumps({'type': 'text', 'sessionID': 'fixture', 'part': {'type': 'text', 'messageID': 'fixture', 'text': json.dumps(response)}}))
`

// editorconfig-checker-enable
