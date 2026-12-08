package localwork

import "testing"

func TestHostedResultSubmission(t *testing.T) {
	const question = `{"outcome":"needs-human","question":"Which target?"}`
	var s hostedSubmission
	for _, payload := range []string{
		`{}`, `{"outcome":"unknown"}`, `{"outcome":"blocked"}`,
		`{"outcome":"needs-human","question":" "}`,
		`{"outcome":"fixed","reason":"still blocked"}`, `{"outcome":"fixed","extra":1}`,
		`{"outcome":"fixed"} {}`, "Outcome: fixed",
	} {
		if _, err := s.accept(t.Context(), 0, payload); err == nil || s.Outcome != "" {
			t.Fatalf("invalid result %q set outcome %q, err=%v", payload, s.Outcome, err)
		}
	}
	for _, payload := range []string{question, `{"outcome":"needs-human","question":"Which\ntarget?"}`} {
		if _, err := s.accept(t.Context(), 0, payload); err != nil {
			t.Fatal(err)
		}
	}
	for _, payload := range []string{`{"outcome":"fixed"}`, question} {
		if _, err := s.accept(t.Context(), 0, payload); err == nil {
			t.Fatalf("accepted conflicting submission %s", payload)
		}
		if status, _ := s.report("Outcome: fixed"); status != "author-reported" {
			t.Fatalf("conflicting submissions produced terminal status %q", status)
		}
	}
}
