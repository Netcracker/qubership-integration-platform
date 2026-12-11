package docgithub

import (
	"bytes"
	"encoding/json"
	"io"
	"net/http"
	"slices"
	"strings"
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
			client := competingPRClient(t, api, &competing)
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

func competingPRClient(t *testing.T, api *publicationAPI, competing *atomic.Bool) *Client {
	t.Helper()
	pr := func(number int, state string, merged bool) map[string]any {
		return map[string]any{
			"number": number, "state": state, "merged": merged, "baseRefName": "main",
			"repository":              map[string]string{"nameWithOwner": api.plan.Repository},
			"mergeCommit":             map[string]string{"oid": api.plan.BaseSHA},
			"closingIssuesReferences": map[string]any{"nodes": []any{map[string]string{"id": api.plan.IssueNodeID}}},
		}
	}
	return projectClientFixture(t, api.plan.Repository, func(w http.ResponseWriter, r *http.Request) {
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
					writeLinkedTestPRs(w, t, api.plan.IssueNodeID, pr(2, "MERGED", true), pr(4, "OPEN", false))
					return
				}
			}
		}
		api.serve(w, r)
	})
}

func TestMergedDocumentationPRWaitsForCompetingPR(t *testing.T) {
	for _, initial := range []string{"open", "closed"} {
		t.Run(initial, func(t *testing.T) {
			plan, run, source := publicationFixture(t, true)
			plan.IssueState, plan.ID = initial, ""
			plan.ID = Digest(plan)
			_, api := apiFixture(t, plan)
			api.state = initial
			var competing atomic.Bool
			c := competingPRClient(t, api, &competing)
			options := PublishOptions{Actor: "alice", Apply: true, SourcePath: source}
			if _, err := Publish(t.Context(), c, plan, run, options); err != nil {
				t.Fatal(err)
			}
			api.pr.Merged, api.pr.State = true, "closed"
			api.mergeSHA = strings.Repeat("f", 40)
			api.head = api.mergeSHA
			competing.Store(true)
			for range 2 {
				_, err := Reconcile(t.Context(), c, plan, options)
				wantReviewHold(t, err, "existing-docs-pr", nil, []int{4})
				if api.closeCalls != 0 || api.doneCalls != 0 {
					t.Fatalf("competing PR open: %d issue closes, %d project updates", api.closeCalls, api.doneCalls)
				}
			}
			competing.Store(false)
			for range 2 {
				state, err := Reconcile(t.Context(), c, plan, options)
				if err != nil || state.Status != "completed" {
					t.Fatalf("Reconcile() = %s, %v", state.Status, err)
				}
			}
			wantCloses := 0
			if initial == "open" {
				wantCloses = 1
			}
			if api.closeCalls != wantCloses || api.doneCalls != 1 {
				t.Errorf("after competing PR closed: %d issue closes, %d project updates", api.closeCalls, api.doneCalls)
			}
		})
	}
}
