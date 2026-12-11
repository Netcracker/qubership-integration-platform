package main

import (
	"encoding/json"
	"testing"

	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/fixer"
)

func TestCurrentIssueRequiresTheClassifiedSnapshot(t *testing.T) {
	body := "Original description"
	issue := fixer.Issue{State: "open", Title: "Original title", Body: &body}
	task := issue.Title + "\n\n" + body
	for _, tc := range []struct {
		name   string
		change func(*fixer.Issue)
		want   bool
	}{
		{"current", func(*fixer.Issue) {}, true},
		{"edited", func(i *fixer.Issue) { i.Title = "Updated" }, false},
		{"assigned", func(i *fixer.Issue) { i.Labels = []fixer.Label{{Name: "ready-for-agent"}} }, false},
		{"closed", func(i *fixer.Issue) { i.State = "closed" }, false},
		{"pull request", func(i *fixer.Issue) { i.PullRequest = json.RawMessage("{}") }, false},
	} {
		t.Run(tc.name, func(t *testing.T) {
			i := issue
			tc.change(&i)
			if got := currentIssue(i, task); got != tc.want {
				t.Errorf("currentIssue = %t, want %t", got, tc.want)
			}
		})
	}
}
