package docgithub

import (
	"bytes"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"strings"
	"testing"

	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/fixer"
)

func TestSharedDocumentationPRHoldsPublication(t *testing.T) {
	for _, apply := range []bool{false, true} {
		t.Run(fmt.Sprintf("apply=%t", apply), func(t *testing.T) {
			plan, run, source := publicationFixture(t, true)
			client, api, _ := sharedDocumentationFixture(t, plan, siblingDocumentationPR{
				shared: true, path: "help/docs/readme.md",
			})
			_, err := Publish(t.Context(), client, plan, run, PublishOptions{
				Actor: "alice", Apply: apply, SourcePath: source,
			})
			wantReviewHold(t, err, "overlapping-docs-pr", nil, []int{4})
			if api.commentCreates != 0 || api.branchCreates != 0 || api.prCreates != 0 {
				t.Fatalf("held publication created %d comments, %d branches, and %d pull requests", api.commentCreates, api.branchCreates, api.prCreates)
			}
		})
	}
}

func TestSharedDocumentationPRRequiresAnOverlappingPageAndImplementation(t *testing.T) {
	for _, tc := range []struct {
		name        string
		sibling     siblingDocumentationPR
		wantBlocked bool
	}{
		{"shared implementation, different page", siblingDocumentationPR{shared: true, path: "help/docs/other.md"}, false},
		{"different implementation, same page", siblingDocumentationPR{path: "help/docs/readme.md"}, false},
		{"linked manual PR", siblingDocumentationPR{manual: true, linked: true, shared: true, path: "help/docs/readme.md"}, true},
		{"linked manual PR that renames the page", siblingDocumentationPR{manual: true, linked: true, shared: true, path: "help/docs/renamed.md", previousPath: "help/docs/readme.md"}, true},
		{"manual PR with a mention only", siblingDocumentationPR{manual: true, shared: true, path: "help/docs/readme.md"}, false},
		{"linked manual PR for different implementation", siblingDocumentationPR{manual: true, linked: true, path: "help/docs/readme.md"}, false},
		{"implementation files precede help changes", siblingDocumentationPR{manual: true, linked: true, shared: true, path: "engine/code.go", rejectFileRead: true}, false},
	} {
		t.Run(tc.name, func(t *testing.T) {
			plan, run, source := publicationFixture(t, true)
			client, api, _ := sharedDocumentationFixture(t, plan, tc.sibling)
			_, err := Publish(t.Context(), client, plan, run, PublishOptions{
				Actor: "alice", Apply: true, SourcePath: source,
			})
			if tc.wantBlocked {
				wantReviewHold(t, err, OverlappingDocsPR, nil, []int{4})
				if api.branchCreates != 0 || api.prCreates != 0 {
					t.Fatal("held publication created a branch or pull request")
				}
			} else if err != nil || api.prCreates != 1 {
				t.Fatalf("Publish() = %v, created %d pull requests, want a successful publication", err, api.prCreates)
			}
		})
	}
}

func TestOverlappingDocumentationPRIncludesVerifiedChildImplementation(t *testing.T) {
	for _, scenario := range []string{"manual sibling", "bot sibling", "candidate"} {
		t.Run(scenario, func(t *testing.T) {
			c, a := relatedReviewFixture(t)
			a.completeManualParentDocumentation(t, false)
			a.reason, a.canonical, a.manualDocumentation = "COMPLETED", 0, false
			a.independentImplementation = true
			if scenario == "candidate" {
				a.children = []int{20}
				a.rootImplementation = false
				a.relatedImplementation = 7
			}
			prepared, err := Prepare(t.Context(), c, 1, 12)
			if err != nil {
				t.Fatal(err)
			}
			plan := prepared.Plan
			if scenario == "bot sibling" {
				issue, err := c.relatedIssue(t.Context(), relatedIssue{Number: 10, ID: "ISSUE-10"})
				if err != nil {
					t.Fatal(err)
				}
				scope, err := c.reviewRelationships(t.Context(), issue, plan.Project, plan.BaseSHA)
				if err != nil {
					t.Fatal(err)
				}
				sibling := plan
				sibling.IssueNumber, sibling.IssueNodeID = issue.Number, issue.NodeID
				sibling.IssueTitle, sibling.IssueBodyHash = issue.Title, Digest(issue.Body)
				sibling.ImplementingPRs, sibling.RelatedDocumentation = scope.PRs, scope.Children
				sibling.PacketSHA256 = strings.Repeat("b", 64)
				sibling.compactRelationshipEvidence()
				sibling = bindRelationshipPlan(sibling)
				state := Publication{PlanID: sibling.ID, Plan: &sibling, Status: "awaiting-merge", Applied: true, CandidateDigest: strings.Repeat("d", 64)}
				a.pr = a.completeDocumentationPR(&state, 3)
				a.relatedComments = []issueComment{a.completedReceipt(t, state)}
			} else {
				a.pr.Head.Ref, a.pr.User.Login = "manual-help", "alice"
			}
			a.pr.State, a.pr.Merged, a.openDocumentation = "open", false, true
			current, err := Revalidate(t.Context(), c, plan)
			if err != nil {
				t.Fatal(err)
			}
			p := publisher{client: c, plan: plan}
			err = p.checkOverlappingDocumentationPRs(t.Context(), current, []CandidateFile{{Path: "help/docs/readme.md"}})
			wantReviewHold(t, err, OverlappingDocsPR, nil, []int{3})
		})
	}
}

func TestUnverifiedAgentPRStopsPublicationOnlyForAnOverlappingPage(t *testing.T) {
	for _, path := range []string{"help/docs/other.md", "help/docs/readme.md"} {
		t.Run(path, func(t *testing.T) {
			plan, run, source := publicationFixture(t, true)
			client, api, other := sharedDocumentationFixture(t, plan, siblingDocumentationPR{shared: true, path: path})
			other.Body = "Related #3"
			_, err := Publish(t.Context(), client, plan, run, PublishOptions{
				Actor: "alice", Apply: true, SourcePath: source,
			})
			if path == "help/docs/readme.md" {
				if err == nil || !strings.Contains(err.Error(), "no matching authenticated documentation state") || api.prCreates != 0 {
					t.Fatalf("Publish() = %v, created %d pull requests, want a stop for unverifiable overlapping PR", err, api.prCreates)
				}
			} else if err != nil || api.prCreates != 1 {
				t.Fatalf("Publish() = %v, created %d pull requests, want a successful publication", err, api.prCreates)
			}
		})
	}
}

func TestScheduledOverlapWaitsForClosureBeforeFreshAssessment(t *testing.T) {
	for _, merged := range []bool{false, true} {
		t.Run(fmt.Sprintf("merged=%t", merged), func(t *testing.T) {
			plan, run, source := publicationFixture(t, true)
			plan.RequestID, plan.ID = "42:2", ""
			plan.ID = Digest(plan)
			attempt := ScheduledAttempt{RunID: 42, Attempt: 2}
			options := PublishOptions{Actor: "alice", Apply: true, SourcePath: source, Attempt: attempt}
			client, api, other := sharedDocumentationFixture(t, plan, siblingDocumentationPR{
				shared: true, path: "help/docs/readme.md",
			})
			claim := issueComment{ID: 5, User: fixer.GitHubUser{ID: 99}, Body: scheduleReceipt(scheduleBasis(plan), attempt) + "\nChecking documentation."}
			api.comments = []issueComment{claim}
			for range 2 {
				_, err := Publish(t.Context(), client, plan, run, options)
				wantReviewHold(t, err, OverlappingDocsPR, nil, []int{4})
				hold, _, err := scheduleIssueBlock(t.Context(), client, client.API, plan, 99, ScheduledAttempt{})
				if err != nil {
					t.Fatal(err)
				}
				wantReviewHold(t, hold, OverlappingDocsPR, nil, []int{4})
			}
			if len(api.comments) != 1 || api.comments[0].ID != claim.ID || api.prCreates != 0 || !strings.Contains(api.comments[0].Body, "pull/4") {
				t.Fatal("expected a single updated claim with the blocking PR link and no publication")
			}

			other.State, other.Merged = "closed", merged
			next := plan
			if merged {
				api.head = strings.Repeat("f", 40)
				next.BaseSHA = api.head
				_, err := Publish(t.Context(), client, plan, run, options)
				if !errors.Is(err, errStaleBase) {
					t.Fatalf("old candidate after merge = %v, want stale base", err)
				}
			}
			hold, _, err := scheduleIssueBlock(t.Context(), client, client.API, next, 99, ScheduledAttempt{})
			if hold != nil || err != nil {
				t.Fatalf("closed blocker holds next assessment: %+v, %v", hold, err)
			}
		})
	}
}

func TestInterruptedPublicationWaitsForOverlapBeforeRetry(t *testing.T) {
	plan, run, source := publicationFixture(t, true)
	client, api, other := sharedDocumentationFixture(t, plan, siblingDocumentationPR{
		shared: true, path: "help/docs/readme.md",
	})
	options := PublishOptions{Actor: "alice", Apply: true, SourcePath: source}
	other.State = "closed"
	api.branchFailure = http.StatusUnprocessableEntity
	state, err := Publish(t.Context(), client, plan, run, options)
	if err == nil || state.Status != "publishing" || state.PRAttempted || api.prCreates != 0 {
		t.Fatalf("Publish() = %+v, %v, want the admitted publication after the branch rejection", state, err)
	}
	other.State = "open"
	api.branchFailure = 0
	state, err = Publish(t.Context(), client, plan, run, options)
	wantReviewHold(t, err, OverlappingDocsPR, nil, []int{4})
	if state.Status != "publishing" || state.PRAttempted || api.prCreates != 0 || api.branchCreates != 1 {
		t.Fatalf("held Publish() = %+v, want the admitted publication to wait before writing", state)
	}
	other.State = "closed"
	state, err = Publish(t.Context(), client, plan, run, options)
	if err != nil || state.Status != "awaiting-merge" || api.prCreates != 1 || api.commentCreates != 1 {
		t.Fatalf("resumed Publish() = %+v, %v, want the original publication to reach review", state, err)
	}
}

type siblingDocumentationPR struct {
	manual, linked, shared, rejectFileRead bool
	path, previousPath                     string
}

func sharedDocumentationFixture(t *testing.T, plan Plan, setup siblingDocumentationPR) (*Client, *publicationAPI, *pullRequest) {
	t.Helper()
	api := &publicationAPI{
		viewerLogin: "agent-bot", orgBotLogin: "agent-bot", plan: plan, state: "closed",
		project: "REVIEW", head: plan.BaseSHA,
	}
	sibling := plan
	sibling.IssueNumber, sibling.IssueNodeID = 3, "SIBLING"
	sibling.ImplementingPRs = append(sibling.ImplementingPRs[:0:0], plan.ImplementingPRs...)
	if !setup.shared {
		sibling.ImplementingPRs[0].Number = 5
	}
	sibling.ID = ""
	sibling.ID = Digest(sibling)
	p := publisher{plan: sibling}
	other := &pullRequest{Number: 4, State: "open", ChangedFiles: 1}
	other.Head.Ref, other.Head.SHA = p.documentationBranch(), strings.Repeat("c", 40)
	other.Head.Repo.FullName, other.Base.Repo.FullName = plan.Repository, plan.Repository
	other.Base.Ref = plan.DefaultBranch
	other.Body = "Related #3\n\n" + marker(sibling)
	other.User.Login = "agent-bot"
	if setup.manual {
		other.Head.Ref, other.User.Login = "manual-help", "alice"
	}
	comment := issueComment{ID: 2}
	comment.User.ID, comment.User.Login = 99, "agent-bot"
	comment.Body = p.stateCommentBody(p.bindPublicationState(Publication{
		Decision: "needed", Status: "awaiting-merge", PRNumber: 4,
		Branch: other.Head.Ref, CommitSHA: other.Head.SHA, CandidateDigest: strings.Repeat("d", 64),
	}))
	client := projectClientFixture(t, plan.Repository, func(w http.ResponseWriter, r *http.Request) {
		switch r.URL.Path {
		case "/graphql":
			body, err := io.ReadAll(r.Body)
			if err != nil {
				t.Errorf("read GraphQL request: %v", err)
				w.WriteHeader(http.StatusBadRequest)
				return
			}
			r.Body = io.NopCloser(bytes.NewReader(body))
			if bytes.Contains(body, []byte("pullRequests(first:")) {
				var nodes []any
				if other.State == "open" {
					var issues []any
					if setup.linked {
						issues = append(issues, map[string]any{"number": 3, "id": "SIBLING", "repository": map[string]string{"nameWithOwner": plan.Repository}})
					}
					nodes = append(nodes, map[string]any{
						"number": other.Number, "headRefName": other.Head.Ref,
						"headRepository":          map[string]string{"nameWithOwner": other.Head.Repo.FullName},
						"author":                  map[string]string{"login": other.User.Login},
						"files":                   map[string]any{"nodes": []any{map[string]string{"path": setup.path}}},
						"closingIssuesReferences": map[string]any{"nodes": issues},
					})
				}
				_ = json.NewEncoder(w).Encode(map[string]any{"data": map[string]any{
					"repository": map[string]any{"pullRequests": map[string]any{"nodes": nodes}},
				}})
				return
			}
			var request struct {
				Query     string
				Variables struct{ Number int }
			}
			if json.Unmarshal(body, &request) == nil && request.Variables.Number == 3 && strings.Contains(request.Query, "timelineItems") {
				var nodes []any
				if strings.Contains(request.Query, "CLOSED_EVENT") {
					nodes = append(nodes, map[string]any{"closer": map[string]any{
						"number": sibling.ImplementingPRs[0].Number, "merged": true, "baseRefName": "main",
						"repository":  map[string]string{"nameWithOwner": plan.Repository},
						"mergeCommit": map[string]string{"oid": plan.BaseSHA},
					}})
				}
				_ = json.NewEncoder(w).Encode(map[string]any{"data": map[string]any{
					"repository": map[string]any{"issue": map[string]any{
						"number": 3, "id": "SIBLING", "timelineItems": map[string]any{"nodes": nodes},
					}},
				}})
				return
			}
		case "/repos/org/repo/issues/3/comments":
			_ = json.NewEncoder(w).Encode([]issueComment{comment})
			return
		case "/repos/org/repo/pulls/4":
			_ = json.NewEncoder(w).Encode(other)
			return
		case "/repos/org/repo/pulls/4/files":
			if setup.rejectFileRead {
				t.Error("publication read the file list for an implementation PR")
			}
			_ = json.NewEncoder(w).Encode([]map[string]string{{"filename": setup.path, "previous_filename": setup.previousPath}})
			return
		case "/repos/org/repo/pulls/5/files":
			_ = json.NewEncoder(w).Encode([]map[string]string{{"filename": "engine/other.go"}})
			return
		}
		api.serve(w, r)
	})
	return client, api, other
}
