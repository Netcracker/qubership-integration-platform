package main

import (
	"errors"
	"testing"

	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/hostedrevision"
)

func TestManualRevisionObservationRequiresTheOriginatingWorkflowAndPull(t *testing.T) {
	const repository = "org/repo"
	const ref = "refs/heads/main"
	const control = repository + "/.github/workflows/agent-control.yaml@" + ref
	for _, tt := range []struct {
		name        string
		workflowRef string
		pull        string
	}{
		{"another workflow", repository + "/.github/workflows/agent-work.yaml@" + ref, "4"},
		{"another revision", repository + "/.github/workflows/agent-control.yaml@refs/heads/another", "4"},
		{"another pull request", control, "5"},
	} {
		t.Run(tt.name, func(t *testing.T) {
			t.Setenv("GITHUB_WORKFLOW_REF", tt.workflowRef)
			t.Setenv("INPUT_PULL_REQUEST", tt.pull)
			pull, err := manualRevisionTarget(t.Context(), nil, []byte(`{"issue":{"number":4}}`), repository, ref)
			if pull != 0 || !errors.Is(err, hostedrevision.ErrUnauthorized) {
				t.Fatalf("manual revision observation target = %d, %v", pull, err)
			}
		})
	}
}
