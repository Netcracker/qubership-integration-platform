package docgithub

import (
	"encoding/json"
	"fmt"
	"net/http"
	"slices"
	"strconv"
	"strings"
	"testing"
)

func TestScopedReferencesFindsIssueCommitsInsideLargePR(t *testing.T) {
	const repository = "Netcracker/qubership-integration-platform"
	const merge = "714d3b194a85827dcb16884266af057812d0890b"
	commits := []struct {
		number int
		sha    string
	}{
		{688, "ac6c7e34135d84e21e88e26c4d117ff6ba423b32"},
		{689, "69305286f0c69ecd7293a1faf7faa7c78651a87f"},
		{690, "87895b02e497ee186e34a0eb409dd43a51eb0606"},
		{691, "b96a670f12e0d91326d6859869d1277571bdb11d"},
		{692, "50823850e67765af35601d988872dfa34db40a20"},
		{693, "a3771c68223d70a77176dacb4dd5e10aed5e9f1f"},
	}
	linked := map[string]any{
		"number": 1095, "merged": true, "state": "MERGED", "baseRefName": "main",
		"repository":  map[string]string{"nameWithOwner": repository},
		"mergeCommit": map[string]string{"oid": merge},
	}
	for _, issue := range commits {
		t.Run(strconv.Itoa(issue.number), func(t *testing.T) {
			client := projectClientFixture(t, repository, func(w http.ResponseWriter, r *http.Request) {
				var request struct {
					Query     string
					Variables struct {
						Number int
						Cursor string
					}
				}
				if err := json.NewDecoder(r.Body).Decode(&request); err != nil {
					t.Errorf("decode GraphQL request: %v", err)
					w.WriteHeader(http.StatusBadRequest)
					return
				}
				if r.URL.Path != "/graphql" || request.Variables.Number != issue.number ||
					!strings.Contains(request.Query, "itemTypes:[REFERENCED_EVENT]") {
					t.Errorf("unexpected GitHub request for issue #%d: %s %s", issue.number, r.URL.Path, request.Query)
					w.WriteHeader(http.StatusBadRequest)
					return
				}
				event := func(repo, sha, message string, prs ...any) map[string]any {
					return map[string]any{
						"isDirectReference": true, "commitRepository": map[string]string{"nameWithOwner": repo},
						"commit": map[string]any{"oid": sha, "message": message, "associatedPullRequests": map[string]any{"nodes": prs}},
					}
				}
				var nodes []map[string]any
				page := map[string]any{"hasNextPage": false}
				explicit := fmt.Sprintf("Implement the change\n\nRefs #%d", issue.number)
				if request.Variables.Cursor == "" {
					nodes = []map[string]any{
						event(repository, strings.Repeat("a", 40), explicit),
						event(repository, strings.Repeat("b", 40), fmt.Sprintf("Follow-up to #%d", issue.number), linked),
						event("somewhere/else", strings.Repeat("c", 40), explicit, linked),
					}
					page = map[string]any{"hasNextPage": true, "endCursor": "next"}
				} else if request.Variables.Cursor == "next" {
					nodes = []map[string]any{event(repository, issue.sha, explicit, linked), event(repository, issue.sha, explicit, linked)}
				}
				response := map[string]any{"data": map[string]any{"repository": map[string]any{"issue": map[string]any{
					"number": issue.number, "timelineItems": map[string]any{"nodes": nodes, "pageInfo": page},
				}}}}
				if err := json.NewEncoder(w).Encode(response); err != nil {
					t.Errorf("encode GraphQL response: %v", err)
				}
			})
			result, err := client.scopedReferences(t.Context(), issue.number)
			if err != nil {
				t.Fatal(err)
			}
			got := result[1095]
			if len(result) != 1 || got.PR.MergeCommit.OID != merge || !slices.Equal(got.Commits, []string{issue.sha}) {
				t.Errorf("scopedReferences(%d) = %+v, want PR #1095 at %s with only commit %s", issue.number, result, merge, issue.sha)
			}
		})
	}
}

func TestLinkedScopesADirectlyClosingPRWithSharedCommitEvidence(t *testing.T) {
	const repository = "org/repo"
	merge := strings.Repeat("a", 40)
	commit := strings.Repeat("b", 40)
	for _, tc := range []struct {
		name         string
		closed       []map[string]string
		hasReference bool
		filesPath    string
		wantScope    []string
	}{
		{
			name:         "single issue with a commit reference",
			closed:       []map[string]string{{"id": "ISSUE"}},
			hasReference: true,
			filesPath:    "/repos/org/repo/pulls/2/files",
		},
		{
			name:         "multiple issues with a commit reference",
			closed:       []map[string]string{{"id": "ISSUE"}, {"id": "ANOTHER"}},
			hasReference: true,
			filesPath:    "/repos/org/repo/commits/" + commit,
			wantScope:    []string{commit},
		},
		{
			name:      "multiple issues share the full implementation",
			closed:    []map[string]string{{"id": "ISSUE"}, {"id": "ANOTHER"}},
			filesPath: "/repos/org/repo/pulls/2/files",
		},
	} {
		t.Run(tc.name, func(t *testing.T) {
			pr := map[string]any{
				"number": 2, "merged": true, "state": "MERGED", "baseRefName": "main",
				"repository":              map[string]string{"nameWithOwner": repository},
				"mergeCommit":             map[string]string{"oid": merge},
				"closingIssuesReferences": map[string]any{"nodes": tc.closed},
			}
			client := projectClientFixture(t, repository, func(w http.ResponseWriter, r *http.Request) {
				write := func(response any) {
					if err := json.NewEncoder(w).Encode(response); err != nil {
						t.Errorf("encode GitHub response: %v", err)
					}
				}
				if r.URL.Path == tc.filesPath && len(tc.wantScope) == 0 {
					write([]map[string]string{{"filename": "ui/Trigger.tsx"}, {"filename": "ui/Settings.tsx"}})
					return
				}
				if r.URL.Path == tc.filesPath && len(tc.wantScope) > 0 {
					write(map[string]any{"files": []map[string]string{{"filename": "ui/Trigger.tsx"}}})
					return
				}
				if r.URL.Path != "/graphql" {
					t.Errorf("unexpected GitHub request: %s %s", r.Method, r.URL.Path)
					http.NotFound(w, r)
					return
				}
				var request struct{ Query string }
				if err := json.NewDecoder(r.Body).Decode(&request); err != nil {
					t.Errorf("decode GraphQL request: %v", err)
					w.WriteHeader(http.StatusBadRequest)
					return
				}
				nodes := []any{map[string]any{"closer": pr}}
				if strings.Contains(request.Query, "itemTypes:[REFERENCED_EVENT]") {
					nodes = nil
					if tc.hasReference {
						nodes = []any{map[string]any{
							"isDirectReference": true, "commitRepository": map[string]string{"nameWithOwner": repository},
							"commit": map[string]any{
								"oid": commit, "message": "Update the trigger\n\nRefs #1",
								"associatedPullRequests": map[string]any{"nodes": []any{pr}},
							},
						}}
					}
				}
				write(map[string]any{"data": map[string]any{"repository": map[string]any{"issue": map[string]any{
					"number": 1, "id": "ISSUE", "timelineItems": map[string]any{"nodes": nodes},
				}}}})
			})
			selected, excluded, ambiguous, err := client.linked(t.Context(), 1, nil)
			if err != nil {
				t.Fatal(err)
			}
			if len(selected) != 1 || selected[0].Number != 2 || selected[0].MergeSHA != merge ||
				!slices.Equal(selected[0].Commits, tc.wantScope) || len(excluded) != 0 || len(ambiguous) != 0 {
				t.Errorf("linked(1) selected %v, excluded %v, ambiguous %v; want directly closing PR #2 at %s with commit scope %v", selected, excluded, ambiguous, merge, tc.wantScope)
			}
		})
	}
}
