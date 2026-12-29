package main

import (
	"testing"

	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/docgithub"
)

func TestSchedulerAttemptRequiresTrustedWorkflowEvent(t *testing.T) {
	plan := docgithub.Plan{Repository: "org/repo", DefaultBranch: "main"}
	t.Setenv("GITHUB_ACTIONS", "true")
	t.Setenv("GITHUB_REPOSITORY", "org/repo")
	t.Setenv("GITHUB_REF", "refs/heads/main")
	t.Setenv("GITHUB_RUN_ID", "500")
	t.Setenv("GITHUB_RUN_ATTEMPT", "2")
	for _, tc := range []struct {
		name, event, workflowRef string
		want                     docgithub.ScheduledAttempt
	}{
		{"removed schedule", "schedule", "org/repo/.github/workflows/agent-docs-schedule.yaml@refs/heads/main", docgithub.ScheduledAttempt{}},
		{"dispatched queue", "workflow_dispatch", "org/repo/.github/workflows/agent-docs-schedule.yaml@refs/heads/main", docgithub.ScheduledAttempt{RunID: 500, Attempt: 2}},
		{"documentation command", "issue_comment", "org/repo/.github/workflows/agent-control.yaml@refs/heads/main", docgithub.ScheduledAttempt{RunID: 500, Attempt: 2}},
		{"controller dispatch", "workflow_dispatch", "org/repo/.github/workflows/agent-control.yaml@refs/heads/main", docgithub.ScheduledAttempt{}},
		{"legacy command workflow", "issue_comment", "org/repo/.github/workflows/agent-docs-schedule.yaml@refs/heads/main", docgithub.ScheduledAttempt{}},
		{"implementation merge", "pull_request_target", "org/repo/.github/workflows/agent-docs-schedule.yaml@refs/heads/main", docgithub.ScheduledAttempt{RunID: 500, Attempt: 2}},
		{"nondefault workflow ref", "issue_comment", "org/repo/.github/workflows/agent-control.yaml@refs/heads/topic", docgithub.ScheduledAttempt{}},
		{"foreign workflow", "issue_comment", "other/repo/.github/workflows/agent-control.yaml@refs/heads/main", docgithub.ScheduledAttempt{}},
	} {
		t.Run(tc.name, func(t *testing.T) {
			t.Setenv("GITHUB_EVENT_NAME", tc.event)
			t.Setenv("GITHUB_WORKFLOW_REF", tc.workflowRef)
			got, err := schedulerAttempt(plan)
			if got != tc.want || (err == nil) != (tc.want.RunID != 0) {
				t.Errorf("schedulerAttempt(%q, %q) = %+v, %v; want %+v", tc.event, tc.workflowRef, got, err, tc.want)
			}
		})
	}
}

func TestManualRefreshRequiresTheInitialDocumentationDispatch(t *testing.T) {
	plan := docgithub.Plan{Repository: "org/repo", DefaultBranch: "main"}
	const manual = "org/repo/.github/workflows/agent-docs.yaml@refs/heads/main"
	for _, tc := range []struct {
		name, event, ref, allow string
		want                    bool
	}{
		{"initial assessment", "workflow_dispatch", manual, "true", true},
		{"reassessment", "workflow_dispatch", manual, "false", false},
		{"queue needs a claim", "workflow_dispatch", "org/repo/.github/workflows/agent-docs-schedule.yaml@refs/heads/main", "true", false},
		{"command", "issue_comment", manual, "true", false},
		{"other branch", "workflow_dispatch", "org/repo/.github/workflows/agent-docs.yaml@refs/heads/topic", "true", false},
	} {
		t.Run(tc.name, func(t *testing.T) {
			t.Setenv("DOCS_ALLOW_REFRESH", tc.allow)
			t.Setenv("GITHUB_EVENT_NAME", tc.event)
			t.Setenv("GITHUB_WORKFLOW_REF", tc.ref)
			if got := manualRefreshAllowed(plan); got != tc.want {
				t.Errorf("manualRefreshAllowed() = %t, want %t", got, tc.want)
			}
		})
	}
}
