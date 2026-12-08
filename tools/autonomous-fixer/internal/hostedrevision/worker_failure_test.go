package hostedrevision

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
)

const revisionMetrics = `{"workflow":"fix-issue","task_id":"qip-3-revise-13",
"profile":{"Model":"openrouter/openai/author","Effort":"high"},"openrouter":{
"attempts":1,"generations":[{"generation_sha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
"requested_model":"openai/author","served_model":"openai/served","input_tokens":1200,
"cached_input_tokens":200,"output_tokens":10,"cost_usd":0.002}]}}`

func TestFailedRevisionSignsItsReceiptOnce(t *testing.T) {
	f, c, a := acceptedFixture(t)
	dir := t.TempDir()
	if err := os.WriteFile(filepath.Join(dir, "qip-hosted-metrics.json"), []byte(revisionMetrics), 0600); err != nil {
		t.Fatal(err)
	}

	for range 2 {
		if err := c.ReportWorkerFailure(t.Context(), a, Result{}, dir); err != nil {
			t.Fatal(err)
		}
	}

	if got := RevisionResultStatus(f.comments, c.authors, a); got != "failed" {
		t.Errorf("revision receipt status = %q, want failed", got)
	}
	if f.writes != 2 {
		t.Errorf("receipt writes = %d, want one admission and one terminal receipt", f.writes)
	}
	const footer = "<sub>🤖 openai/served in=1k cached=200 out=10 usd=0.002</sub>"
	if body := f.comments[len(f.comments)-1].Body; !strings.HasSuffix(body, "\n\n"+footer) {
		t.Errorf("revision receipt does not end with %s: %s", footer, body)
	}
}

func TestRevisionFailureCanBeReportedWithoutUsableUsage(t *testing.T) {
	for _, tc := range []struct {
		name        string
		metrics     string
		preparation bool
	}{
		{name: "missing metrics"},
		{name: "wrong task", metrics: strings.Replace(revisionMetrics, "qip-3-revise-13", "qip-3-revise-15", 1)},
		{name: "no served generation", metrics: `{"workflow":"fix-issue","task_id":"qip-3-revise-13",
"profile":{"Model":"openrouter/openai/author"},"openrouter":{"attempts":1,"unknown_generations":1}}`},
		{name: "preparation failure", metrics: revisionMetrics, preparation: true},
	} {
		t.Run(tc.name, func(t *testing.T) {
			f, c, a := acceptedFixture(t)
			dir := t.TempDir()
			if tc.metrics != "" {
				if err := os.WriteFile(filepath.Join(dir, "qip-hosted-metrics.json"), []byte(tc.metrics), 0600); err != nil {
					t.Fatal(err)
				}
			}

			if err := c.ReportWorkerFailure(t.Context(), a, Result{PreparationFailed: tc.preparation}, dir); err != nil {
				t.Fatal(err)
			}

			if got := RevisionResultStatus(f.comments, c.authors, a); got != "failed" {
				t.Errorf("revision receipt status = %q, want failed", got)
			}
			if body := f.comments[len(f.comments)-1].Body; strings.Contains(body, "<sub>🤖 ") {
				t.Errorf("revision receipt includes an unverified signature: %s", body)
			}
		})
	}
}
