package main

import (
	"context"
	"encoding/json"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestDryRunNeedsNoKeyAndPreservesEarlierOutput(t *testing.T) {
	root := t.TempDir()
	p := filepath.Join(root, "packet.json")
	out := filepath.Join(root, "out")
	if e := os.WriteFile(p, []byte(`{"task_id":"t","phase":"intake","task":"fix"}`), 0600); e != nil {
		t.Fatal(e)
	}
	args := []string{"--packet", p, "--output", out}
	if e := run(context.Background(), args); e != nil {
		t.Fatal(e)
	}
	if _, e := os.Stat(filepath.Join(out, "request.json")); e != nil {
		t.Fatal(e)
	}
	if _, e := os.Stat(filepath.Join(out, "report.json")); !os.IsNotExist(e) {
		t.Fatal("dry run produced a prediction")
	}
	if e := run(context.Background(), args); e == nil {
		t.Fatal("existing output overwritten")
	}
}

func TestTriageVersionIsIndependentOfDocumentation(t *testing.T) {
	t.Setenv("AGENT_DOCS_JEV_MODEL", "typesafe/jev-1.13")
	for _, tc := range []struct{ name, saved, setting, want string }{
		{"default", "", "", "typesafe/jev-1.16"},
		{"repository setting", "", "typesafe/jev-1.14", "typesafe/jev-1.14"},
		{"saved packet", "typesafe/jev-1.14", "", "typesafe/jev-1.14"},
		{"override saved packet", "typesafe/jev-1.14", "typesafe/jev-1.15", "typesafe/jev-1.15"},
	} {
		t.Run(tc.name, func(t *testing.T) {
			t.Setenv("AGENT_TRIAGE_JEV_MODEL", tc.setting)
			root := t.TempDir()
			packet := filepath.Join(root, "input.json")
			if err := os.WriteFile(packet, []byte(`{"task_id":"t","phase":"pre-ready","task":"Update the UI label","pre_ready_model":"`+tc.saved+`"}`), 0600); err != nil {
				t.Fatal(err)
			}
			if err := run(t.Context(), []string{"--packet", packet, "--output", filepath.Join(root, "result")}); err != nil {
				t.Fatal(err)
			}
			raw, err := os.ReadFile(filepath.Join(root, "result", "request.json"))
			if err != nil {
				t.Fatal(err)
			}
			var request struct{ Model string }
			if err = json.Unmarshal(raw, &request); err != nil || request.Model != tc.want {
				t.Fatalf("request model = %q, err = %v, want %q", request.Model, err, tc.want)
			}
		})
	}
}

func TestInvalidSavedTriageModelIdentifiesPacketField(t *testing.T) {
	t.Setenv("AGENT_TRIAGE_JEV_MODEL", "")
	root := t.TempDir()
	packet := filepath.Join(root, "input.json")
	if err := os.WriteFile(packet, []byte(`{"task_id":"t","phase":"pre-ready","task":"Update the UI label","pre_ready_model":"typesafe/jev-latest"}`), 0600); err != nil {
		t.Fatal(err)
	}
	err := run(t.Context(), []string{"--packet", packet, "--output", filepath.Join(root, "result")})
	if err == nil || !strings.Contains(err.Error(), "pre_ready_model") {
		t.Errorf("run with an unpinned packet model returned %v, want an error naming pre_ready_model", err)
	}
}
