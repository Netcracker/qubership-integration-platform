package docgithub

import "testing"

func TestEngineeringProjectTransitions(t *testing.T) {
	for _, tc := range []struct {
		initial, from, to, target string
		changes                   bool
	}{
		{"BACKLOG", "Backlog", "In progress", "WORK", true},
		{"WORK", "In progress", "In review", "PR", true},
		{"HOLD", "Backlog", "In progress", "HOLD", false},
		{"QA", "In progress", "In review", "QA", false},
		{"REVIEW", "In progress", "In review", "REVIEW", false},
	} {
		t.Run(tc.initial+" to "+tc.to, func(t *testing.T) {
			client, api := apiFixture(t, Plan{Repository: "org/repo"})
			api.project = tc.initial
			api.expectedProjectOption = tc.target
			for i := range 2 {
				moved, err := client.AdvanceProjectStatus(t.Context(), 1, 12, tc.from, tc.to)
				if err != nil || moved != (i == 0 && tc.changes) || api.project != tc.target {
					t.Fatalf("move %d: changed=%t status=%q err=%v", i, moved, api.project, err)
				}
			}
		})
	}
}
