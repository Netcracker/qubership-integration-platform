package tasktriage

import (
	"context"
	"encoding/json"
	"fmt"
	"strings"
	"testing"
	"unicode/utf8"

	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/jev"
)

func TestPreReadyUsesOnlyIntakeSnapshot(t *testing.T) {
	p := Packet{Phase: "pre-ready", TaskID: "issue", Task: "Use the contract to settle the expected behavior.", Context: "External contract unavailable.", Diff: "future patch", SourceHints: []string{"later source"}}
	req, err := Build(p)
	if err != nil {
		t.Fatal(err)
	}
	state := req.State.(map[string]any)
	if len(state) != 2 || !strings.Contains(state["issue_at_intake"].(string), "contract") || state["known_access_and_scope"] != p.Context || len(req.Questions) != 2 {
		t.Fatal(req)
	}
	if got := req.Questions["next_step"].Instructions; strings.Contains(got, "Use repository facts") {
		t.Errorf("next_step instructions with access context only = %q, want no repository guidance", got)
	}
	r := jev.Response{Answers: map[string]jev.Answer{
		"next_step":           answer(req.Questions["next_step"], "request_info", .95),
		"missing_information": answer(req.Questions["missing_information"], "integration_contract", .80),
	}}
	s := Select(p, r)
	if s.PreReadyAction != "request_info" || s.MissingInformation != "integration_contract" {
		t.Fatal(s)
	}
	r.Answers["missing_information"] = answer(req.Questions["missing_information"], "integration_contract", .60)
	if s = Select(p, r); s.PreReadyAction != "uncertain" {
		t.Fatal(s)
	}
}

func TestPreReadyBoundsRepositoryFactsSeparatelyFromAccess(t *testing.T) {
	var p Packet
	raw := `{
		"phase": "pre-ready",
		"task_id": "issue",
		"task": "Open the session list.",
		"context": "The environment is available.",
		"repository_facts": "The command is registered. Password=fixture-value ` + strings.Repeat("\u00e9", 1000) + `"
	}`
	if err := json.Unmarshal([]byte(raw), &p); err != nil {
		t.Fatal(err)
	}
	req, err := Build(p)
	if err != nil {
		t.Fatal(err)
	}
	state := req.State.(map[string]any)
	if got := state["known_access_and_scope"]; got != "The environment is available." {
		t.Errorf("known_access_and_scope = %q, want %q", got, "The environment is available.")
	}
	facts, _ := state["repository_facts"].(string)
	if !strings.HasPrefix(facts, "The command is registered. Password=<REDACTED> ") ||
		!strings.HasSuffix(facts, " [excerpt truncated]") || len(facts) > 2000 || !utf8.ValidString(facts) {
		t.Errorf("repository_facts = %q, want a redacted excerpt of at most 2000 UTF-8 bytes", facts)
	}
	if got := req.Questions["next_step"].Instructions; !strings.Contains(got, "Use repository facts") {
		t.Errorf("next_step instructions with repository facts = %q, want repository guidance", got)
	}
	r := jev.Response{Answers: map[string]jev.Answer{"next_step": answer(req.Questions["next_step"], "ready", .95)}}
	if got := Select(p, r).PreReadyAction; got != "ready" {
		t.Errorf("Select with truncated repository facts = %q, want ready", got)
	}
}

func TestCoverageAdviceBindsQuestionOrderAndAbstainsOnWeakResults(t *testing.T) {
	p := Packet{Phase: "coverage-evidence", TaskID: "issue", CoverageEvidence: []CoverageEvidence{
		{ID: "session-list", Consumer: "browser", Requirement: "Open from Sessions", Observation: "Opened direct URL"},
		{ID: "root", Consumer: "browser", Requirement: "Return to root", Observation: "Test passed"},
	}}
	req, err := Build(p)
	if err != nil {
		t.Fatal(err)
	}
	r := jev.Response{Answers: map[string]jev.Answer{
		"case_1": answer(req.Questions["case_1"], "mismatch", .95),
		"case_2": answer(req.Questions["case_2"], "insufficient", .60),
	}}
	s := Select(p, r)
	if s.CoverageAssessment["session-list"] != "mismatch" || s.CoverageAssessment["root"] != "uncertain" {
		t.Fatal(s)
	}
	if result, err := Evaluate(context.Background(), p, &fake{}); err != nil || result.Error == "" || Validate(result) != nil {
		t.Fatal(result, err)
	}
}

func TestAdvisoryRequestsRedactAndBoundProviderInput(t *testing.T) {
	p := Packet{Phase: "pre-ready", TaskID: "issue",
		Task:    "Authorization: Basic ZXhhbXBsZTpydW50aW1l\nAccess from /home/example/private/source\n" + strings.Repeat("a", 13000),
		Context: "Call https://example.test/foo?x-amz-signature=signed-value&name=check"}
	req, err := Build(p)
	if err != nil {
		t.Fatal(err)
	}
	state := req.State.(map[string]any)
	task := state["issue_at_intake"].(string)
	if strings.Contains(task, "ZXhhbXBsZTpydW50aW1l") || strings.Contains(task, "/home/example") || !strings.HasSuffix(task, " [excerpt truncated]") ||
		strings.Contains(state["known_access_and_scope"].(string), "signed-value") {
		t.Fatal("request retained unbounded or sensitive inputs")
	}
	for _, score := range []float64{.74, .95} {
		r := jev.Response{Answers: map[string]jev.Answer{"next_step": answer(req.Questions["next_step"], "ready", score)}}
		if selection := Select(p, r); selection.PreReadyAction != "uncertain" || selection.LeansReady {
			t.Errorf("Select(truncated issue, %.2f) = %+v, want uncertain without an implementation hint", score, selection)
		}
	}
}

func TestPreReadyThresholdOnlyChangesImplementationAdvice(t *testing.T) {
	p := Packet{Phase: "pre-ready", TaskID: "issue", Task: "Restore the title of the Help tab."}
	req, err := Build(p)
	if err != nil {
		t.Fatal(err)
	}
	for _, tc := range []struct {
		choice string
		score  float64
		want   string
		lean   bool
	}{
		{"ready", .45, "uncertain", false},
		{"ready", .69, "uncertain", true},
		{"ready", .74, "uncertain", true},
		{"ready", .75, "ready", false},
		{"diagnose", .70, "diagnose", false},
		{"request_info", .70, "request_info", false},
	} {
		t.Run(fmt.Sprintf("%s-%.2f", tc.choice, tc.score), func(t *testing.T) {
			r := jev.Response{Answers: map[string]jev.Answer{
				"next_step":           answer(req.Questions["next_step"], tc.choice, tc.score),
				"missing_information": answer(req.Questions["missing_information"], "expected_behavior", .70),
			}}
			got := Select(p, r)
			if got.LeansReady != tc.lean {
				t.Errorf("Select() leans ready = %t, want %t", got.LeansReady, tc.lean)
			}
			if got.PreReadyAction != tc.want || got.MissingInformation != "expected_behavior" {
				t.Errorf("Select() = %+v, want %s and expected_behavior", got, tc.want)
			}
		})
	}
}
