package localwork

import (
	"encoding/json"
	"strings"
	"testing"
)

func TestHostedResultSubmission(t *testing.T) {
	const question = `{"outcome":"needs-human","question":"Which target?"}`
	var s hostedSubmission
	for _, payload := range []string{
		`{"outcome":"no-change","reason":"Already fixed."}`, `{"outcome":"fixed","verification":"Passed."}`,
		`{}`, `{"outcome":"unknown"}`, `{"outcome":"blocked"}`,
		`{"outcome":"needs-human","question":" "}`,
		`{"outcome":"fixed","reason":"still blocked"}`, `{"outcome":"fixed","extra":1}`,
		`{"outcome":"fixed"} {}`, "Outcome: fixed",
	} {
		if _, err := s.accept(payload, "revision"); err == nil || s.Outcome != "" {
			t.Fatalf("invalid result %q set outcome %q, err=%v", payload, s.Outcome, err)
		}
	}
	for _, payload := range []string{question, `{"outcome":"needs-human","question":"Which\ntarget?"}`} {
		if _, err := s.accept(payload, "revision"); err != nil {
			t.Fatal(err)
		}
	}
	for _, payload := range []string{`{"outcome":"fixed"}`, question} {
		if _, err := s.accept(payload, "revision"); err == nil {
			t.Fatalf("accepted conflicting submission %s", payload)
		}
		if status, _ := s.report("Outcome: fixed"); status != "author-reported" {
			t.Fatalf("conflicting submissions produced terminal status %q", status)
		}
	}
}

func TestNewFixRequiresDraftBeforeAcceptingTheSubmission(t *testing.T) {
	var s hostedSubmission
	for _, payload := range []string{
		`{"outcome":"fixed"}`,
		`{"outcome":"no-change","reason":"Already fixed.","verification":"The case passed twice."}`,
		strings.Replace(fixedWithDraft, "Command: npm test", " ", 1),
		strings.Replace(fixedWithDraft, "The module test exercises the importer.", "", 1),
		strings.Replace(fixedWithDraft, `"fixed"`, `"blocked","reason":"build failed"`, 1),
	} {
		if _, err := s.accept(payload, "fix"); err == nil || s.Outcome != "" {
			t.Fatalf("accepted incomplete or misplaced draft %s", payload)
		}
	}
	for i := 0; i < 2; i++ {
		if _, err := s.accept(fixedWithDraft, "fix"); err != nil {
			t.Fatalf("valid submission %d after correction: %v", i, err)
		}
	}
	if _, err := s.accept(strings.Replace(fixedWithDraft, "Keep explicit false.", "Drop the value.", 1), "fix"); err == nil || s.Outcome != "conflict" {
		t.Fatalf("changed draft produced %q, %v, want conflict", s.Outcome, err)
	}
}

func TestCIRevisionRequiresBothVerificationResults(t *testing.T) {
	var s hostedSubmission
	const once = `{"outcome":"no-change","reason":"No patch needed.","verification":"The case passed."}`
	if _, err := s.accept(once, "ci-revision"); err == nil || s.Outcome != "" {
		t.Fatal("one observation authorized a CI retry")
	}
	const twice = `{"outcome":"no-change","reason":"No patch needed.","verification":"The case passed.","repeat":"Passed again with fresh data."}`
	if _, err := s.accept(twice, "ci-revision"); err != nil {
		t.Fatal(err)
	}
	if status, summary := s.report(""); status != "no-change" || !strings.Contains(summary, "fresh data") {
		t.Fatalf("status %s, missing repeat in %q", status, summary)
	}
}

func TestNewFixRejectsLossyDraftBeforeAcceptingCorrection(t *testing.T) {
	for _, tc := range []struct{ name, old, value string }{
		{"long title", "fix(schemas): Preserve boolean defaults", "fix(schemas): " + strings.Repeat("x", 83)},
		{"unsupported title", "fix(schemas): Preserve boolean defaults", "Update the importer"},
		{"long section", "Keep explicit false.", strings.Repeat("a", 2000) + " Migrate the deployment flags."},
	} {
		t.Run(tc.name, func(t *testing.T) {
			var s hostedSubmission
			if _, err := s.accept(strings.Replace(fixedWithDraft, tc.old, tc.value, 1), "fix"); err == nil || s.Outcome != "" {
				t.Fatalf("invalid draft outcome=%q, err=%v, want correction request", s.Outcome, err)
			}
			if _, err := s.accept(fixedWithDraft, "fix"); err != nil || s.Outcome != "fixed" {
				t.Fatalf("corrected draft outcome=%q, err=%v", s.Outcome, err)
			}
		})
	}
}

func TestDraftLimitsApplyBeforeEscapingAndToTheRenderedBody(t *testing.T) {
	var payload hostedSubmission
	if err := json.Unmarshal([]byte(fixedWithDraft), &payload); err != nil {
		t.Fatal(err)
	}
	d := &payload.PullRequest
	d.Title = "fix(ui): " + strings.Repeat("x", 86)
	d.What = strings.Repeat("é", 2000)
	d.BreakingChanges = "Migrate the deployment flags."
	d.UserVisibleChanges = "The list reflects the new flags."
	submit := func() (hostedSubmission, error) {
		t.Helper()
		data, err := json.Marshal(payload)
		if err != nil {
			t.Fatal(err)
		}
		var result hostedSubmission
		_, err = result.accept(string(data), "fix")
		return result, err
	}
	got, err := submit()
	if err != nil || got.PullRequest != *d {
		t.Fatalf("draft at the limit changed, title length=%d, section length=%d, err=%v", len([]rune(got.PullRequest.Title)), len([]rune(got.PullRequest.What)), err)
	}
	large := strings.Repeat(":", 2000)
	d.Why, d.What, d.Verification, d.EndToEnd, d.Reviewer, d.BreakingChanges, d.UserVisibleChanges = large, large, large, large, large, large, large
	rejected, err := submit()
	if err == nil || rejected.Outcome != "" || !strings.Contains(err.Error(), "formatted description") {
		t.Fatalf("escaped draft outcome=%q, err=%v, want a shorter description", rejected.Outcome, err)
	}
}
