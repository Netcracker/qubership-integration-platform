package docgithub

import (
	"bytes"
	"encoding/json"
	"io"
	"net/http"
	"slices"
	"sync/atomic"
	"testing"
)

func TestPublishWaitsForDocumentationPROpenedBeforeFinalWrite(t *testing.T) {
	tests := []struct {
		name        string
		needed      bool
		beforeWrite func(Publication) bool
		wantStatus  string
	}{
		{"before moving the project item to Done", false, func(s Publication) bool { return s.ProjectDoneAttempted }, "completed"},
		{"before creating the pull request", true, func(s Publication) bool { return s.PRAttempted }, "awaiting-merge"},
	}
	for _, tc := range tests {
		t.Run(tc.name, func(t *testing.T) {
			plan, run, source := publicationFixture(t, tc.needed)
			api := &publicationAPI{
				viewerLogin: "agent-bot", orgBotLogin: "agent-bot", plan: plan, state: "closed",
				project: "REVIEW", head: plan.BaseSHA,
			}
			var opened, competing atomic.Bool
			api.publicationWrite = func(state Publication) {
				if tc.beforeWrite(state) && !opened.Swap(true) {
					competing.Store(true)
				}
			}
			pr := func(number int, state string, merged bool) map[string]any {
				return map[string]any{
					"number": number, "state": state, "merged": merged, "baseRefName": "main",
					"repository":              map[string]string{"nameWithOwner": plan.Repository},
					"mergeCommit":             map[string]string{"oid": plan.BaseSHA},
					"closingIssuesReferences": map[string]any{"nodes": []any{map[string]string{"id": plan.IssueNodeID}}},
				}
			}
			client := projectClientFixture(t, plan.Repository, func(w http.ResponseWriter, r *http.Request) {
				if competing.Load() {
					if r.URL.Path == "/repos/org/repo/pulls/4/files" {
						_ = json.NewEncoder(w).Encode([]map[string]string{{"filename": "help/docs/readme.md"}})
						return
					}
					if r.URL.Path == "/graphql" {
						body, err := io.ReadAll(r.Body)
						if err != nil {
							t.Errorf("read GraphQL request: %v", err)
							w.WriteHeader(http.StatusBadRequest)
							return
						}
						r.Body = io.NopCloser(bytes.NewReader(body))
						if bytes.Contains(body, []byte("CROSS_REFERENCED_EVENT,CLOSED_EVENT")) {
							writeLinkedTestPRs(w, t, plan.IssueNodeID, pr(2, "MERGED", true), pr(4, "OPEN", false))
							return
						}
					}
				}
				api.serve(w, r)
			})
			options := PublishOptions{Actor: "alice", Apply: true, SourcePath: source}
			for i := 0; i < 2; i++ {
				got, err := Publish(t.Context(), client, plan, run, options)
				hold := AsReviewHold(err)
				if hold == nil || hold.Reason != "existing-docs-pr" || !slices.Equal(hold.PullRequests, []int{4}) ||
					got.ProjectDoneAttempted || got.PRAttempted {
					t.Fatalf("Publish() = %+v, %v, want a hold for PR #4 without a pending write", got, err)
				}
			}
			if api.doneCalls != 0 || api.prCreates != 0 || api.commentCreates != 1 {
				t.Fatalf("publication while PR #4 was open made %d Done updates, %d PRs, and %d comments, want 0, 0, and 1", api.doneCalls, api.prCreates, api.commentCreates)
			}
			competing.Store(false)
			for i := 0; i < 2; i++ {
				got, err := Publish(t.Context(), client, plan, run, options)
				if err != nil || got.Status != tc.wantStatus {
					t.Fatalf("retry Publish() = %+v, %v, want status %q", got, err, tc.wantStatus)
				}
			}
			if api.doneCalls+api.prCreates != 1 || api.commentCreates != 1 {
				t.Errorf("resumed publication made %d Done updates, %d PRs, and %d comments, want one completion and one total comment", api.doneCalls, api.prCreates, api.commentCreates)
			}
		})
	}
}

func writeLinkedTestPRs(w http.ResponseWriter, t *testing.T, id string, merged, open map[string]any) {
	t.Helper()
	if err := json.NewEncoder(w).Encode(map[string]any{
		"data": map[string]any{"repository": map[string]any{"issue": map[string]any{
			"id": id, "timelineItems": map[string]any{
				"nodes": []any{map[string]any{"closer": merged}, map[string]any{"source": open}},
			},
		}}},
	}); err != nil {
		t.Errorf("encode GraphQL response: %v", err)
	}
}
