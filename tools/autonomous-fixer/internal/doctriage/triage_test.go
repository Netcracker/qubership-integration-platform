package doctriage

import (
	"context"
	"encoding/json"
	"errors"
	"strings"
	"testing"

	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/jev"
)

type fake struct {
	action, reason, attribution string
	err                         error
	request                     jev.Request
}

func (f *fake) Classify(_ context.Context, r jev.Request) (jev.Response, error) {
	f.request = r
	answers := map[string]jev.Answer{}
	choices := map[string]string{"documentation_action": f.action, "documentation_reason": f.reason, "change_attribution": f.attribution}
	for key, q := range r.Questions {
		probabilities := map[string]float64{}
		for option := range q.Criteria {
			probabilities[option] = 0
		}
		probabilities[choices[key]] = 1
		answers[key] = jev.Answer{Type: "choice", Choice: choices[key], Probabilities: probabilities}
	}
	return jev.Response{ID: "test", Model: r.Model, Answers: answers}, f.err
}
func packet() Packet {
	return Packet{ID: "case", Scope: "single behavior", Repository: "owner/repo", Issue: json.RawMessage(`{"title":"issue"}`), Complete: true, BaseSHA: "base", HeadSHA: "head", DocsSHA: "docs", ChangedPaths: []string{"module/file"}, Diff: "actual patch", Documentation: []Document{{Path: "help/docs/readme.md", Content: "actual help"}}}
}
func TestRecommendationsSelectThreeBranchesWithoutGitHubEffects(t *testing.T) {
	cases := []fake{
		{action: "needed", reason: "missing_guidance", attribution: "change_related"},
		{action: "needed", reason: "stale_guidance", attribution: "change_related"},
		{action: "no_change", reason: "already_covered", attribution: "unchanged"},
		{action: "no_change", reason: "restored_behavior", attribution: "unchanged"},
		{action: "no_change", reason: "no_explanation_needed", attribution: "unchanged"},
		{action: "no_change", reason: "internal_only", attribution: "unchanged"},
		{action: "no_change", reason: "outside_help_scope", attribution: "unchanged"},
		{action: "no_change", reason: "preexisting_only", attribution: "preexisting_independent"},
		{action: "investigate", reason: "scope_unclear", attribution: "unclear"},
	}
	for _, f := range cases {
		t.Run(f.reason, func(t *testing.T) {
			r, e := Evaluate(context.Background(), packet(), jev.DefaultModel, &f)
			if e != nil || r.Recommendation.Action != f.action || r.Recommendation.Reason != f.reason || len(r.AssessmentNotes) != 0 {
				t.Fatalf("%+v %v", r, e)
			}
			expected := "docs-assess"
			if f.action == "needed" {
				expected = "docs-write"
			}
			if f.reason == "internal_only" || f.reason == "outside_help_scope" {
				expected = "docs-no-change"
			}
			if r.AssessmentRequired != (expected == "docs-assess") || r.SuggestedRoute != expected || r.EffectiveRoute != "observe_only" || r.Mode != "shadow" {
				t.Fatal("classifier bypassed assessment", r)
			}
		})
	}
}
func TestConflictRetainsRawPredictionAndRequestsInvestigation(t *testing.T) {
	for _, f := range []fake{
		{action: "needed", reason: "already_covered", attribution: "change_related"},
		{action: "needed", reason: "stale_guidance", attribution: "preexisting_independent"},
		{action: "needed", reason: "stale_guidance", attribution: "unclear"},
		{action: "no_change", reason: "missing_guidance", attribution: "unchanged"},
		{action: "no_change", reason: "preexisting_only", attribution: "change_related"},
		{action: "investigate", reason: "scope_unclear", attribution: "unchanged"},
	} {
		r, e := Evaluate(context.Background(), packet(), jev.DefaultModel, &f)
		if e != nil || r.Recommendation.Action != "investigate" || len(r.AssessmentNotes) == 0 || r.Response.Answers["documentation_action"].Choice != f.action {
			t.Fatal(r, e)
		}
	}
}
func TestIncompleteEvidenceCannotBecomeNoChange(t *testing.T) {
	for _, change := range []func(*Packet){func(p *Packet) { p.Complete = false }, func(p *Packet) { p.Diff = "" }, func(p *Packet) { p.Documentation = nil }} {
		p := packet()
		change(&p)
		r, e := Evaluate(context.Background(), p, jev.DefaultModel, &fake{action: "no_change", reason: "already_covered", attribution: "unchanged"})
		if e != nil || r.Recommendation.Action != "investigate" || r.Response.Answers["documentation_action"].Choice != "no_change" {
			t.Fatal(r, e)
		}
	}
}
func TestNoChangeWithOnlyMissingMappings(t *testing.T) {
	p := packet()
	p.Complete = false
	p.PartialContext = true
	p.OnlyMissingMappings = true
	p.Diff = "diff --git a/module/file b/module/file"
	classifier := &fake{action: "no_change", reason: "internal_only", attribution: "unchanged"}
	check := func(want string) {
		t.Helper()
		report, err := Evaluate(t.Context(), p, jev.DefaultModel, classifier)
		if err != nil || report.SuggestedRoute != want {
			t.Fatalf("route = %q, err = %v, want %q", report.SuggestedRoute, err, want)
		}
	}
	check("docs-no-change")
	report, err := Evaluate(t.Context(), p, jev.DefaultModel, classifier)
	if err != nil {
		t.Fatal(err)
	}
	route, err := SelectRoute(p, report, DefaultRoutingPolicy())
	if err != nil || route.Version != "docs-routing-v4" {
		t.Fatalf("mapping exception uses routing version %q, err = %v", route.Version, err)
	}
	if _, err := ReplayRoute(p, report, DefaultRoutingPolicy(), "docs-routing-v3"); err == nil {
		t.Fatal("v3 accepted a packet with the v4 mapping exception")
	}
	p.MarkImplementationIncomplete("Missing linked PR.")
	check("docs-assess")
}

func TestNoChangeWithOptionalRetrievalGaps(t *testing.T) {
	p := packet()
	p.Complete = false
	p.PartialContext = true
	p.Diff = "diff --git a/module/file b/module/file"
	p.Limitations = []string{"Local links exceeded the page limit."}
	classifier := &fake{action: "no_change", reason: "outside_help_scope", attribution: "unchanged"}
	archived, err := Evaluate(t.Context(), p, jev.DefaultModel, classifier)
	if err != nil {
		t.Fatal(err)
	}
	oldRoute, err := ReplayRoute(p, archived, DefaultRoutingPolicy(), "docs-routing-v4")
	if err != nil || oldRoute.Route != "docs-assess" {
		t.Fatalf("ReplayRoute() = %q, err = %v, want docs-assess", oldRoute.Route, err)
	}

	p.OnlyOptionalRetrievalGaps = true
	report, err := Evaluate(t.Context(), p, jev.DefaultModel, classifier)
	if err != nil {
		t.Fatal(err)
	}
	if report.InputSHA256 != archived.InputSHA256 {
		t.Errorf("Evaluate() input digest = %q, want archived digest %q", report.InputSHA256, archived.InputSHA256)
	}
	route, err := ReplayRoute(p, report, DefaultRoutingPolicy(), "docs-routing-v4")
	if err != nil || route.Route != "docs-no-change" {
		t.Fatalf("ReplayRoute() = %q, err = %v, want docs-no-change", route.Route, err)
	}
	if _, err := ReplayRoute(p, report, DefaultRoutingPolicy(), "docs-routing-v3"); err == nil {
		t.Error("ReplayRoute() accepted an optional retrieval gap with docs-routing-v3")
	}
	p.MarkImplementationIncomplete("Missing linked PR.")
	if p.OnlyOptionalRetrievalGaps {
		t.Error("MarkImplementationIncomplete() retained the optional retrieval exception")
	}
}

func TestFailureCannotBecomeNoChange(t *testing.T) {
	r, e := Evaluate(context.Background(), packet(), jev.DefaultModel, &fake{err: errors.New("unavailable")})
	if e == nil || r.Recommendation.Action != "investigate" || r.Response != nil || !r.AssessmentRequired || r.Error == "" {
		t.Fatal(r, e)
	}
}
func TestArchiveIdentifiersDoNotHintAtExpectedOutcome(t *testing.T) {
	p := packet()
	p.ID = "expected-no-change"
	f := &fake{action: "investigate", reason: "insufficient_evidence", attribution: "unclear"}
	a, _ := Evaluate(context.Background(), p, jev.DefaultModel, f)
	input, _ := json.Marshal(f.request.State)
	if strings.Contains(string(input), p.ID) {
		t.Fatal("archive ID leaked into input")
	}
	p.ID = "expected-needed"
	b, _ := Evaluate(context.Background(), p, jev.DefaultModel, f)
	if a.InputSHA256 != b.InputSHA256 || a.PacketSHA256 == b.PacketSHA256 {
		t.Fatal("model and archive identities are not separated")
	}
	p.Documentation[0].Content = "updated"
	c, _ := Evaluate(context.Background(), p, jev.DefaultModel, f)
	if c.InputSHA256 == b.InputSHA256 {
		t.Fatal("evidence change did not affect input")
	}
}

func TestRequestRejectsIncompleteHelpExcerpts(t *testing.T) {
	for name, excerpt := range map[string]Document{
		"blank path":    {Path: " ", Content: "Logging settings"},
		"blank content": {Path: "help/docs/logging.md", Content: "\n"},
	} {
		t.Run(name, func(t *testing.T) {
			p := packet()
			p.Complete = false
			p.PartialContext = true
			p.HelpExcerpts = []Document{p.Documentation[0], excerpt}
			if _, err := Request(p, jev.DefaultModel); err == nil {
				t.Fatal("accepted an incomplete help excerpt")
			}
		})
	}
}

func TestRequestValidatesPartialContextLimits(t *testing.T) {
	doc := Document{Path: "help/docs/current.md", Content: "text"}
	for _, tc := range []struct {
		name     string
		complete bool
		excerpts []Document
		valid    bool
	}{
		{"both modes", true, nil, false},
		{"too many sections", false, []Document{doc, doc, doc, doc}, false},
		{"oversized section", false, []Document{{Path: doc.Path, Content: strings.Repeat("x", 16385)}}, false},
		{"boundary", false, []Document{doc, doc, {Path: doc.Path, Content: strings.Repeat("x", 16384)}}, true},
	} {
		t.Run(tc.name, func(t *testing.T) {
			p := packet()
			p.PartialContext = true
			p.Complete = tc.complete
			p.HelpExcerpts = tc.excerpts
			_, err := Request(p, jev.DefaultModel)
			if (err == nil) != tc.valid {
				t.Fatalf("valid=%v, err=%v", tc.valid, err)
			}
		})
	}
}

func TestProviderErrorFieldsReachDocumentationReport(t *testing.T) {
	f := &fake{err: &jev.APIError{StatusCode: 402, Reason: "credits_in_flight"}}
	report, err := Evaluate(t.Context(), packet(), jev.DefaultModel, f)
	if err == nil || report.HTTPStatus != 402 || report.ProviderReason != "credits_in_flight" || !report.AssessmentRequired {
		t.Fatal(report, err)
	}
}
