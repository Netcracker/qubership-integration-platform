package main

import (
	"context"
	"encoding/json"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/agentsignature"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/doccycle"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/doctriage"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/experimentruntime"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/jev"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/openrouterusage"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/workcycle"
)

func TestWorkSummaryPreservesSafeQuestion(t *testing.T) {
	t.Setenv("OPENROUTER_API_KEY", "configured-work-key")
	run, out := t.TempDir(), t.TempDir()
	writeFixtureFile(t, filepath.Join(run, "work", "report.json"), `{
		"workflow": "docs-author", "status": "needs-human", "observations": [{"stage":"docs-author"}],
		"question": {"kind": "needs-human", "text": "Which import layouts should help explain?\n[Untrusted markup](https://example.com)",
			"needed": "Confirm the archive contract. Token configured-work-key. Bearer sk-external-example-key.",
			"evidence":["/tmp/keep-private.txt"]}
	}`, 0600)
	if err := writeWorkSummary("", run, out, "success", ""); err != nil {
		t.Fatal(err)
	}
	data, err := os.ReadFile(filepath.Join(out, "summary.json"))
	if err != nil {
		t.Fatal(err)
	}
	var summary struct {
		Question workcycle.Question `json:"question"`
		Stop     struct {
			Stage    string `json:"stage"`
			Reason   string `json:"reason"`
			NextStep string `json:"next_step"`
		} `json:"stop"`
	}
	if err := json.Unmarshal(data, &summary); err != nil {
		t.Fatal(err)
	}
	if !strings.Contains(summary.Question.Text, "Which import layouts should help explain?") || !strings.Contains(summary.Question.Needed, "Confirm the archive contract.") ||
		summary.Stop.Stage != "docs-author" || summary.Stop.Reason != "needs-human" || summary.Stop.NextStep == "" {
		t.Fatalf("missing question or stop information: %s", data)
	}
	for _, private := range []string{"configured-work-key", "sk-external-example-key", "keep-private.txt"} {
		if strings.Contains(string(data), private) {
			t.Errorf("summary contains private information %q", private)
		}
	}
}

func TestWorkSummaryDistinguishesRejectedAuthorResults(t *testing.T) {
	for _, tc := range []struct{ name, error, code, reason string }{
		{"legacy observation", "documentation author observation does not match the final candidate and evidence", "", "author-observation-mismatch"},
		{"legacy result format", "decode stage result: legacy diagnostic", "", "rejected-result-format"},
		{"code takes priority over legacy wording", "decode stage result: /tmp/private-file.log", "evidence-file-missing", "evidence-file-missing"},
		{"code survives wrapped error", "wrapped diagnostic: /tmp/private-file.log", "evidence-file-empty", "evidence-file-empty"},
		{"result format code", "wrapped diagnostic: /tmp/private-file.log", "rejected-result-format", "rejected-result-format"},
		{"unknown code", "wrapped diagnostic: /tmp/private-file.log", "unexpected-bot-value", "rejected"},
	} {
		t.Run(tc.name, func(t *testing.T) {
			report := workcycle.Report{Status: "rejected", Error: tc.error, RejectionCode: tc.code, Observations: []workcycle.Observation{{Stage: doccycle.AuthorStage}}}
			d := collectWorkDiagnostics(report, doctriage.Routing{}, classifierDiagnostics{}, authorDiagnostics{}, nil, "failure")
			if d.Stop == nil || d.Stop.Stage != string(doccycle.AuthorStage) || d.Stop.Reason != tc.reason || d.Stop.NextStep == "" {
				t.Errorf("collectWorkDiagnostics() stop = %+v, want docs-author with reason %s and a next step", d.Stop, tc.reason)
			}
			if got := formatWorkSummary(d, ""); strings.Contains(got, "private-file.log") || strings.Contains(got, "unexpected-bot-value") {
				t.Errorf("summary exposed a private path or an unrecognized code:\n%s", got)
			}
		})
	}
}

func TestWorkSummaryExplainsMissingIssueComment(t *testing.T) {
	run, out := t.TempDir(), t.TempDir()
	if err := os.Mkdir(filepath.Join(run, "work"), 0700); err != nil {
		t.Fatal(err)
	}
	driver := summaryAuthorDriver{report: filepath.Join(run, "work", "report.json")}
	request := workcycle.Request{TaskID: "issue-1", Task: "Review the help.", Context: "The current help covers the issue."}
	if report, err := doccycle.RunAuthor(t.Context(), request, driver); err == nil || report.Status != "rejected" {
		t.Fatalf("RunAuthor() = status %q, error %v, want a rejected result", report.Status, err)
	}
	if err := writeWorkSummary("", run, out, "failure", ""); err != nil {
		t.Fatal(err)
	}
	var summary workDiagnostics
	if err := read(filepath.Join(out, "summary.json"), &summary); err != nil {
		t.Fatal(err)
	}
	want := workStop{
		Stage: "docs-author", Reason: "author-issue-comment-missing",
		Detail:   "The no-change result omits the explanation for the issue.",
		NextStep: "Explain why the current help is sufficient in `documentation.issue_comment`.",
	}
	if summary.Stop == nil || *summary.Stop != want {
		t.Errorf("work summary stop = %+v, want %+v", summary.Stop, &want)
	}
	if got := formatWorkSummary(summary, ""); !strings.Contains(got, want.NextStep) {
		t.Errorf("formatWorkSummary() = %s, want remedy %q", got, want.NextStep)
	}
}

type summaryAuthorDriver struct{ report string }

func (d summaryAuthorDriver) Snapshot(context.Context) (workcycle.Snapshot, error) {
	return workcycle.Snapshot{ID: "unchanged"}, nil
}

func (d summaryAuthorDriver) Run(_ context.Context, invocation workcycle.Invocation) (workcycle.Response, error) {
	evidence := []string{"implementation.txt"}
	return workcycle.Response{
		CandidateID: invocation.Candidate.ID,
		Evidence:    evidence,
		Documentation: &workcycle.DocumentationDecision{
			Decision: "no_change", Reason: "already_covered", Summary: "The help describes the issue.",
			Claims: []workcycle.DocClaim{{
				ID: "current-help", Behavior: "Import accepts ZIP archives.", Attribution: "unchanged",
				SourceEvidence: evidence, DocumentationEvidence: evidence, Action: "Keep the current import help.",
			}},
		},
	}, nil
}

func (d summaryAuthorDriver) Save(_ context.Context, report workcycle.Report) error {
	return save(d.report, report)
}

func TestWorkSummaryOutputs(t *testing.T) {
	noChange := "docs-no-change"
	assess := "docs-assess"
	write := "docs-write"
	jevCost := 0.00013482
	authorCost := 0.035465595
	attempts := 14
	attempted := true
	skipped := false
	const logURL = "https://github.com/example/repo/actions/runs/123/attempts/1"

	cases := []struct {
		name       string
		outcome    string
		report     workcycle.Report
		routing    doctriage.Routing
		classifier classifierDiagnostics
		provider   authorDiagnostics
		profile    experimentruntime.Profile
		want       []string
	}{
		{
			name:    "automatic no change",
			outcome: "success",
			report: workcycle.Report{Status: "docs-no-change",
				Request: workcycle.Request{DocumentationEntry: &workcycle.DocumentationEntry{Route: noChange}}},
			routing: doctriage.Routing{Version: "docs-routing-v1", Route: noChange, Recommendation: doctriage.Recommendation{Reason: "outside_help_scope"}},
			classifier: classifierDiagnostics{Attempted: &attempted, RequestedModel: "typesafe/jev-1.14",
				Response: &jev.Response{Model: "typesafe/jev-1.14-20261014", Usage: &jev.Usage{Cost: &jevCost}}},
			want: []string{"Result** `docs-no-change`", "outside the scope of product help",
				"Jev** Served by `typesafe/jev-1.14-20261014`", "Author** Skipped.", "Total model cost** USD 0.00013482"},
		},
		{
			name:    "preflight followed by rejected author output",
			outcome: "failure",
			report: workcycle.Report{Status: "rejected", Error: "decode stage result: do-not-publish",
				Request:      workcycle.Request{DocumentationEntry: &workcycle.DocumentationEntry{Route: assess}},
				Observations: []workcycle.Observation{{Stage: doccycle.AuthorStage}}},
			classifier: classifierDiagnostics{Mode: "preflight", Attempted: &skipped},
			provider:   authorDiagnostics{Attempts: &attempts, Cost: &authorCost},
			profile:    experimentruntime.Profile{Model: "openrouter/openai/gpt-6-luna"},
			want: []string{"author returned an invalid result", "Issue evidence was incomplete", "Jev** Skipped.",
				"Attempted 14 OpenRouter requests.", "Served model unknown. Requested `openrouter/openai/gpt-6-luna`",
				"Total model cost** USD 0.035465595", logURL},
		},
		{
			name:    "documented change with partial usage",
			outcome: "success",
			report:  workcycle.Report{Status: "docs-ready-for-pr"},
			routing: doctriage.Routing{Version: "docs-routing-v2", Route: write, ReasonCode: doctriage.RouteRecommendationAccepted,
				Recommendation: doctriage.Recommendation{Reason: "stale_guidance"}},
			classifier: classifierDiagnostics{Attempted: &attempted,
				Response: &jev.Response{Model: "typesafe/jev-1.14-20261014", Usage: &jev.Usage{Cost: &jevCost}}},
			provider: authorDiagnostics{Attempts: &attempts, ReportedPortion: &authorCost,
				Generations: []openrouterusage.Generation{{ServedModel: "openai/luna-served"}, {ServedModel: "do-not-publish", Conflict: true}}},
			want: []string{"outdated product help", "Served by `openai/luna-served`. Cost unknown.",
				"Total model cost** Unknown (reported subtotal USD 0.035600415)"},
		},
		{
			name:    "failure before reports",
			outcome: "failure",
			want:    []string{"Result** `unknown` (Actions step `failure`)", "Jev** Execution unknown.", "Total model cost** Unknown", logURL},
		},
	}

	for _, c := range cases {
		t.Run(c.name, func(t *testing.T) {
			d := collectWorkDiagnostics(c.report, c.routing, c.classifier, c.provider, nil, c.outcome)
			d.RoutingReason = explainRoute(d.Route, c.routing, c.classifier)
			d.JevActivity = describeClassifier(c.classifier, d.JevCost, false)
			d.AuthorActivity = describeAuthor(d, c.provider, experimentruntime.Progress{}, c.profile, agentsignature.Identity{})
			got := formatWorkSummary(d, logURL)
			for _, wanted := range c.want {
				if !strings.Contains(got, wanted) {
					t.Errorf("summary missing %q:\n%s", wanted, got)
				}
			}
			if strings.Contains(got, "do-not-publish") {
				t.Errorf("summary exposed untrusted content:\n%s", got)
			}
		})
	}
}

func TestRouteSummaryUsesReasonCodeAndAttributesAssessment(t *testing.T) {
	for _, tc := range []struct {
		name   string
		code   doctriage.RoutingReason
		reason string
		want   string
	}{
		{"controller rejected conflicting answers", doctriage.RouteAnswersConflict, "insufficient_evidence", "Jev returned conflicting answers, so the workflow selected assessment."},
		{"controller required current help", doctriage.RouteMissingHelpEvidence, "insufficient_evidence", "The workflow selected assessment because the recommendation required current help evidence."},
		{"Jev reported unclear scope", doctriage.RouteInvestigation, "scope_unclear", "Jev could not determine the scope of the help update."},
	} {
		t.Run(tc.name, func(t *testing.T) {
			routing := doctriage.Routing{Version: "docs-routing-v2", Route: "docs-assess", ReasonCode: tc.code,
				Recommendation: doctriage.Recommendation{Action: "investigate", Reason: tc.reason},
				Notes:          []string{"Classifier request failed; use the assessor."}}
			if got := explainRoute(&routing.Route, routing, classifierDiagnostics{}); got != tc.want {
				t.Fatalf("route explanation = %q, want %q", got, tc.want)
			}
		})
	}
}

func TestWorkSummaryReadsLegacyWorkRouting(t *testing.T) {
	run := t.TempDir()
	out := t.TempDir()
	writeFixtureFile(t, filepath.Join(run, "work", "routing.json"), `{
		"version": "docs-routing-v1",
		"route": "docs-assess",
		"notes": ["No-change probability or margin is below the configured threshold."],
		"recommendation": {"action": "no_change", "reason": "outside_help_scope", "attribution": "unchanged"}
	}`, 0600)
	if err := writeWorkSummary("", run, out, "failure", ""); err != nil {
		t.Fatal(err)
	}
	var summary workDiagnostics
	if err := read(filepath.Join(out, "summary.json"), &summary); err != nil {
		t.Fatal(err)
	}
	if summary.Route == nil || *summary.Route != "docs-assess" || summary.RoutingReason != "The Jev recommendation fell below the routing policy thresholds." {
		t.Fatalf("legacy route summary = %+v", summary)
	}
}

func TestWorkSummaryWritesUnknownDiagnostics(t *testing.T) {
	out := t.TempDir()
	if err := writeWorkSummary("", filepath.Join(out, "missing"), out, "skipped", ""); err != nil {
		t.Fatal(err)
	}
	var summary workDiagnostics
	if err := read(filepath.Join(out, "summary.json"), &summary); err != nil {
		t.Fatal(err)
	}
	if summary.Status != nil || summary.Route != nil || summary.JevAttempted != nil || summary.AuthorAttempts != nil ||
		summary.RequiredChecks == nil || summary.Stages == nil || summary.MissingChecks == nil {
		t.Fatalf("unexpected diagnostics %+v", summary)
	}
	if summary.JevActivity.State != "skipped" || summary.AuthorActivity.State != "skipped" {
		t.Fatalf("unexpected activity %+v", summary)
	}
}

func TestDocsProcessExit(t *testing.T) {
	stop, _ := describeWorkStop(workcycle.Report{Status: "rejected", Error: "exit status 1"}, "failure", true)
	if stop == nil || stop.Reason != "runtime-exit" {
		t.Fatalf("unexpected stop: %+v", stop)
	}
}

func TestDocsLastRequest(t *testing.T) {
	run, out := t.TempDir(), t.TempDir()
	writeFixtureFile(t, filepath.Join(run, "work", "report.json"), `{"status":"rejected","error":"exit status 1"}`, 0600)
	writeFixtureFile(t, filepath.Join(run, "work", "step-0001-docs-author", openrouterusage.TraceFilename), `{"requests":[{"http_status":200,"outcome":"completed"},{"http_status":429,"outcome":"http_error","provider":"private text","stream_outcome":"not_received"}]}`, 0600)
	if err := writeWorkSummary("", run, out, "failure", ""); err != nil {
		t.Fatal(err)
	}
	data, err := os.ReadFile(filepath.Join(out, "summary.json"))
	if err != nil || !strings.Contains(string(data), "HTTP 429") || strings.Contains(string(data), "private text") {
		t.Fatalf("invalid diagnostics %s: %v", data, err)
	}
}

func TestDocsCreditReservationGuidance(t *testing.T) {
	stop := &workStop{Reason: "runtime-exit"}
	describeLastRequest(stop, 20, openrouterusage.Request{RequestResult: openrouterusage.RequestResult{HTTPStatus: 402, ProviderErrorCode: 402, Outcome: "credits_in_flight"}})
	if !strings.Contains(stop.Detail, "HTTP 402") || !strings.Contains(stop.NextStep, "other requests") {
		t.Fatalf("missing guidance: %+v", stop)
	}
}

func TestDocsWorkspaceBudget(t *testing.T) {
	stop := &workStop{Reason: "runtime-exit"}
	describeLastRequest(stop, 2, openrouterusage.Request{RequestResult: openrouterusage.RequestResult{HTTPStatus: 403, ProviderErrorCode: 403, Outcome: "workspace_budget_exceeded"}})
	if !strings.Contains(stop.Detail, "HTTP 403") || !strings.Contains(stop.NextStep, "workspace budget") {
		t.Fatalf("missing budget guidance: %+v", stop)
	}
}

func TestClassifierDiagnosticDoesNotCopyUntrustedText(t *testing.T) {
	attempted := true
	report := classifierDiagnostics{Attempted: &attempted, HTTPStatus: 403, ProviderReason: "private response"}
	got := describeClassifier(report, nil, false).Description
	if !strings.Contains(got, "HTTP 403 Forbidden") || strings.Contains(got, "private") {
		t.Fatal(got)
	}
	report.ProviderReason = "workspace_budget_exceeded"
	if got = describeClassifier(report, nil, false).Description; !strings.Contains(got, "budget exceeded") {
		t.Fatal(got)
	}
}
