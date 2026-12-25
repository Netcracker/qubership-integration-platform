package docgithub

import (
	"encoding/json"
	"errors"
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
		name           string
		closed         []map[string]string
		message        string
		mergeReference bool
		reverseOnly    bool
		commitCloser   bool
		hasReference   bool
		wantScope      []string
	}{
		{
			name:         "squash message closes both issues",
			message:      "Ship the form (#2)\n\nFixes #1, resolves org/repo#3",
			commitCloser: true, hasReference: true,
			wantScope: []string{commit},
		},
		{
			name:         "PR lists this issue and squash closes another",
			closed:       []map[string]string{{"id": "ISSUE"}},
			message:      "Ship the form (#2)\n\nFixes #3",
			hasReference: true, wantScope: []string{commit},
		},
		{
			name:         "merge commit is not part of the original branch",
			closed:       []map[string]string{{"id": "ISSUE"}, {"id": "ANOTHER"}},
			message:      "Ship the form (#2)\n\nFixes #1\nFixes #3",
			hasReference: true, mergeReference: true, wantScope: []string{commit},
		},
		{
			name:         "a mention or a foreign closer does not narrow the PR",
			closed:       []map[string]string{{"id": "ISSUE"}},
			message:      "Ship the form (#2)\n\nRefs #3\nFixes other/repo#5\nCloses #1",
			hasReference: true,
		},
		{
			name:         "closing commit belongs to a PR that lists only the other issue",
			closed:       []map[string]string{{"id": "ANOTHER"}},
			commitCloser: true,
			hasReference: true,
			wantScope:    []string{commit},
		},
		{
			name:        "shared PR linked only from the issue",
			closed:      []map[string]string{{"id": "ISSUE"}, {"id": "ANOTHER"}},
			reverseOnly: true,
		},
		{
			name:         "reverse link preserves explicit commit scope",
			closed:       []map[string]string{{"id": "ISSUE"}, {"id": "ANOTHER"}},
			reverseOnly:  true,
			hasReference: true,
			wantScope:    []string{commit},
		},
		{
			name:         "single issue with a commit reference",
			closed:       []map[string]string{{"id": "ISSUE"}},
			hasReference: true,
		},
		{
			name:         "multiple issues with a commit reference",
			closed:       []map[string]string{{"id": "ISSUE"}, {"id": "ANOTHER"}},
			hasReference: true,
			wantScope:    []string{commit},
		},
		{
			name:   "multiple issues share the full implementation",
			closed: []map[string]string{{"id": "ISSUE"}, {"id": "ANOTHER"}},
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
				if r.URL.Path == "/repos/org/repo/pulls/2/files" {
					write([]map[string]string{{"filename": "ui/Trigger.tsx"}, {"filename": "ui/Settings.tsx"}})
					return
				}
				if r.URL.Path == "/repos/org/repo/commits/"+commit || r.URL.Path == "/repos/org/repo/commits/"+merge {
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
				if strings.Contains(request.Query, "mergeCommit{oid message}") {
					pr["mergeCommit"] = map[string]string{"oid": merge, "message": tc.message}
				}
				nodes := []any{map[string]any{"closer": pr}}
				if tc.commitCloser {
					nodes = []any{map[string]any{"closer": map[string]any{
						"oid": merge, "repository": pr["repository"],
						"associatedPullRequests": map[string]any{"nodes": []any{pr}},
					}}}
				}
				var reverse []any
				if tc.reverseOnly {
					nodes = nil
					if strings.Contains(request.Query, "closedByPullRequestsReferences") && strings.Contains(request.Query, "includeClosedPrs:true") {
						reverse = []any{pr}
					}
				}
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
					if tc.mergeReference {
						nodes = append(nodes, map[string]any{
							"isDirectReference": true, "commitRepository": pr["repository"],
							"commit": map[string]any{"oid": merge, "message": tc.message, "associatedPullRequests": map[string]any{"nodes": []any{pr}}},
						})
					}
				}
				write(map[string]any{"data": map[string]any{"repository": map[string]any{"issue": map[string]any{
					"number": 1, "id": "ISSUE", "timelineItems": map[string]any{"nodes": nodes},
					"closedByPullRequestsReferences": map[string]any{"nodes": reverse},
				}}}})
			})
			links, err := client.classifyImplementationLinks(t.Context(), 1, nil)
			if err != nil {
				t.Fatal(err)
			}
			if len(links.PRs) != 1 || links.PRs[0].Number != 2 || links.PRs[0].MergeSHA != merge ||
				!slices.Equal(links.PRs[0].Commits, tc.wantScope) || len(links.Excluded) != 0 || len(links.Ambiguous) != 0 {
				t.Errorf("classifyImplementationLinks(1) = %+v, want directly closing PR #2 at %s with commit scope %v", links, merge, tc.wantScope)
			}
		})
	}
}

func TestReverseClosingReferencesRequireMatchingImplementation(t *testing.T) {
	client := projectClientFixture(t, "org/repo", func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/graphql" {
			t.Errorf("unexpected GitHub request: %s", r.URL.Path)
			http.NotFound(w, r)
			return
		}
		candidate := func(n int, repo, target, issue string, merged bool) linkedPR {
			pr := linkedPR{Number: n, Merged: merged, BaseRefName: target}
			pr.Repository.NameWithOwner = repo
			pr.ClosingIssuesReferences.Nodes = []struct{ ID string }{{issue}}
			return pr
		}
		prs := []linkedPR{
			candidate(1, "other/repo", "main", "ISSUE", true),
			candidate(2, "org/repo", "release/1.0", "ISSUE", true),
			candidate(3, "org/repo", "main", "OTHER", true),
			candidate(4, "org/repo", "main", "ISSUE", false),
			candidate(5, "org/repo", "main", "ISSUE", true),
		}
		issue := map[string]any{"id": "ISSUE", "closedByPullRequestsReferences": map[string]any{"nodes": prs}}
		if err := json.NewEncoder(w).Encode(map[string]any{"data": map[string]any{"repository": map[string]any{"issue": issue}}}); err != nil {
			t.Error(err)
		}
	})
	refs, err := client.linkedReferences(t.Context(), 42)
	if err != nil || len(refs) != 1 || refs[5].Number != 5 || !refs[5].closesIssue {
		t.Fatalf("got references %v, error %v", refs, err)
	}
}

func TestClosingCommitRequiresOneVerifiedMerge(t *testing.T) {
	const repo = "org/repo"
	sha := strings.Repeat("a", 40)
	pr := linkedPR{Number: 2, Merged: true, State: "MERGED", BaseRefName: "main"}
	pr.Repository.NameWithOwner = repo
	pr.MergeCommit.OID = sha
	foreign, release, other, open, second := pr, pr, pr, pr, pr
	foreign.Repository.NameWithOwner = "other/repo"
	release.BaseRefName = "release/1.0"
	other.MergeCommit.OID = strings.Repeat("b", 40)
	open.Merged = false
	second.Number = 3
	clientFor := func(t *testing.T, owner string, prs []linkedPR, more bool) *Client {
		t.Helper()
		return projectClientFixture(t, repo, func(w http.ResponseWriter, r *http.Request) {
			var request struct{ Query string }
			if err := json.NewDecoder(r.Body).Decode(&request); err != nil {
				t.Error(err)
			}
			var nodes []any
			if strings.Contains(request.Query, "associatedPullRequests") {
				closer := map[string]any{"oid": sha, "repository": map[string]string{"nameWithOwner": owner},
					"associatedPullRequests": map[string]any{"nodes": prs, "pageInfo": map[string]bool{"hasNextPage": more}}}
				nodes = append(nodes, map[string]any{"closer": closer})
			}
			issue := map[string]any{"id": "ISSUE", "timelineItems": map[string]any{"nodes": nodes}}
			if err := json.NewEncoder(w).Encode(map[string]any{"data": map[string]any{"repository": map[string]any{"issue": issue}}}); err != nil {
				t.Error(err)
			}
		})
	}
	for _, tc := range []struct {
		name, owner string
		prs         []linkedPR
		match       bool
	}{
		{"merge without a reverse link", repo, []linkedPR{pr}, true},
		{"another repository closed the issue", "other/repo", []linkedPR{pr}, false},
		{"associations without a matching merge", repo, []linkedPR{foreign, release, other, open}, false},
	} {
		t.Run(tc.name, func(t *testing.T) {
			refs, err := clientFor(t, tc.owner, tc.prs, false).linkedReferences(t.Context(), 42)
			if err != nil || tc.match != (refs[2].closesIssue && refs[2].MergeCommit.OID == sha) || !tc.match && len(refs) != 0 {
				t.Errorf("linkedReferences() = %v, error %v, want match %v", refs, err, tc.match)
			}
		})
	}
	for _, tc := range []struct {
		name    string
		prs     []linkedPR
		more    bool
		wantErr error
	}{
		{"two matching merges", []linkedPR{pr, second}, false, errAmbiguousClosingPRs},
		{"incomplete associations", []linkedPR{pr}, true, errIncompleteClosingPRs},
	} {
		t.Run(tc.name, func(t *testing.T) {
			_, err := clientFor(t, repo, tc.prs, tc.more).linkedReferences(t.Context(), 42)
			if !errors.Is(err, tc.wantErr) {
				t.Errorf("linkedReferences() error = %v, want %v", err, tc.wantErr)
			}
		})
	}
}
