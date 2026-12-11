package fixer

import (
	"os"
	"path/filepath"
	"slices"
	"strings"
	"testing"
)

func TestOnlyControllerSubscribesToComments(t *testing.T) {
	workflows, err := filepath.Glob("../../../../.github/workflows/agent-*.y*ml")
	if err != nil {
		t.Fatal(err)
	}
	var subscribers []string
	for _, path := range workflows {
		source, err := os.ReadFile(path)
		if err != nil {
			t.Fatal(err)
		}
		if strings.Contains(string(source), "\n  issue_comment:\n") {
			subscribers = append(subscribers, filepath.Base(path))
		}
	}
	if !slices.Equal(subscribers, []string{"agent-control.yaml"}) {
		t.Fatalf("issue_comment subscribers = %v, want only agent-control.yaml", subscribers)
	}
}

func TestEventJobsSkipTheConfiguredServiceAccount(t *testing.T) {
	for _, tc := range []struct{ workflow, job, actor string }{
		{"control", "control", "sender"},
		{"control", "control", "comment.user"},
		{"control", "revise-command", "comment.user"},
		{"control", "docs-command", "comment.user"},
		{"pre-ready", "wait-for-pr", "sender"},
		{"review-submitted", "notify", "review.user"},
		{"ci", "observe", "workflow_run.actor"},
	} {
		source, err := os.ReadFile(filepath.Join("../../../../.github/workflows", "agent-"+tc.workflow+".yaml"))
		if err != nil {
			t.Fatal(err)
		}
		_, job, found := strings.Cut(string(source), "\n  "+tc.job+":\n    if: >-\n")
		if !found {
			t.Fatalf("%s/%s: missing job condition", tc.workflow, tc.job)
		}
		var lines []string
		for _, line := range strings.Split(job, "\n") {
			if !strings.HasPrefix(line, "      ") {
				break
			}
			lines = append(lines, strings.TrimSpace(line))
		}
		condition := strings.Join(lines, " ")
		actor := "github.event." + tc.actor
		guard := actor + ".type == 'User' && " + actor + ".login != vars.AGENT_ORG_BOT_LOGIN"
		if !strings.Contains(condition, guard) {
			t.Errorf("%s/%s: missing service account guard for %s", tc.workflow, tc.job, tc.actor)
		}
	}
}

func TestManualTriageBypassesOnlyTheGracePeriod(t *testing.T) {
	source, err := os.ReadFile("../../../../.github/workflows/agent-pre-ready.yaml")
	if err != nil {
		t.Fatal(err)
	}
	before, triage, ok := strings.Cut(string(source), "\n  triage:\n")
	if !ok || strings.Contains(before, "concurrency:") || !strings.Contains(triage, "    concurrency:\n") {
		t.Fatal("the grace period must run outside the issue lock")
	}
	if !strings.Contains(triage, "needs: wait-for-pr") || !strings.Contains(triage, "(needs.wait-for-pr.result == 'success' || github.event_name == 'workflow_dispatch')") {
		t.Fatal("automatic triage must pass admission before classification")
	}
}
