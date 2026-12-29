package main

import (
	"context"
	"encoding/json"
	"io"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/docgithub"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/docpacket"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/doctriage"
)

func TestIncompletePacketSkipsCredentialLookup(t *testing.T) {
	t.Setenv("OPENROUTER_API_KEY", "")
	p := doctriage.Packet{ID: "issue-12", Scope: "implementation", Repository: "o/r", Issue: json.RawMessage(`{"number":12}`), Complete: false, Limitations: []string{"source was truncated"}}
	key := filepath.Join(t.TempDir(), "key-that-does-not-exist")
	report, e := classifyPacket(context.Background(), p, key, "typesafe/jev-1.16")
	if e != nil || !doctriage.IsPreflightSkip(report) || report.RequestAttempted || report.Response != nil {
		t.Fatal(report, e)
	}
	p.PartialContext = true
	p.Diff = "diff --git a/path b/path"
	p.Documentation = []doctriage.Document{{Path: "help/docs/guide.md", Content: "Current guide"}}
	p.BaseSHA = "base"
	p.HeadSHA = "head"
	p.DocsSHA = "docs"
	p.ChangedPaths = []string{"file"}
	if _, e = classifyPacket(context.Background(), p, key, "typesafe/jev-1.16"); e == nil {
		t.Fatal("usable partial packet skipped the provider credential lookup")
	}
}

func TestWorkPersistsRouteBeforeWorktreeFailure(t *testing.T) {
	t.Setenv("AGENT_DOCS_JEV_MODEL", "typesafe/jev-1.13")
	t.Setenv("AGENT_TRIAGE_JEV_MODEL", "typesafe/jev-1.14")
	root := t.TempDir()
	prepared := filepath.Join(root, "prepared")
	output := filepath.Join(root, "result")
	base := strings.Repeat("a", 40)
	packet := doctriage.Packet{ID: "issue-12", Scope: "implementation", Repository: "o/r",
		Issue: json.RawMessage(`{"number":12}`), DocsSHA: base}
	plan := docgithub.Plan{
		Version: "docs-plan-v2", IssueState: "closed", Repository: packet.Repository, IssueNumber: 12,
		IssueNodeID: "ISSUE", IssueTitle: "Update workflow", IssueBodyHash: docgithub.Digest("Issue body"),
		DefaultBranch: "main", BaseSHA: base, PacketSHA256: docgithub.Digest(packet),
		Project:         docgithub.Project{ID: "PROJECT", ItemID: "ITEM", StatusFieldID: "FIELD", ReviewOptionID: "REVIEW", DoneOptionID: "DONE"},
		ImplementingPRs: []docpacket.PR{{Number: 42, MergeSHA: base, Target: "main"}},
	}
	plan.ID = docgithub.Digest(plan)
	if err := os.Mkdir(prepared, 0700); err != nil {
		t.Fatal(err)
	}
	if err := save(filepath.Join(prepared, "packet.json"), packet); err != nil {
		t.Fatal(err)
	}
	if err := save(filepath.Join(prepared, "plan.json"), plan); err != nil {
		t.Fatal(err)
	}
	config := filepath.Join(root, "config.json")
	writeFixtureFile(t, config, `{}`, 0600)
	err := run(context.Background(), io.Discard, []string{"work", "--prepared", prepared, "--output", output,
		"--source", filepath.Join(root, "missing-repo"), "--workspace", filepath.Join(root, "candidate"), "--runtime-config", config})
	if err == nil || !strings.Contains(err.Error(), "git worktree") {
		t.Fatalf("work error = %v, want worktree failure", err)
	}
	var request struct{ Model string }
	var report doctriage.Report
	if err = read(filepath.Join(output, "jev-request.json"), &request); err != nil {
		t.Fatal(err)
	}
	if err = read(filepath.Join(output, "jev-report.json"), &report); err != nil {
		t.Fatal(err)
	}
	if request.Model != "typesafe/jev-1.13" || report.RequestedModel != request.Model {
		t.Errorf("preflight request = %q, report = %q, want documentation override typesafe/jev-1.13", request.Model, report.RequestedModel)
	}
	var routing doctriage.Routing
	if err = read(filepath.Join(output, "routing.json"), &routing); err != nil {
		t.Fatal(err)
	}
	if routing.Route != "docs-assess" || routing.ReasonCode != doctriage.RouteIncompleteEvidence {
		t.Fatalf("early routing = %+v", routing)
	}
	diagnostics := t.TempDir()
	if err = writeWorkSummary(prepared, output, diagnostics, "failure", ""); err != nil {
		t.Fatal(err)
	}
	var summary workDiagnostics
	if err = read(filepath.Join(diagnostics, "summary.json"), &summary); err != nil {
		t.Fatal(err)
	}
	if summary.Status != nil || summary.Route == nil || *summary.Route != "docs-assess" ||
		summary.RoutingReason != "Issue evidence was incomplete, so the workflow selected assessment." {
		t.Fatalf("early failure summary = %+v", summary)
	}
}
