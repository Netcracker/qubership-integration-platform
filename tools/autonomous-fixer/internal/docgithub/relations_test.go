package docgithub

import (
	"bytes"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"slices"
	"strings"
	"testing"
	"time"

	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/docpacket"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/fixer"
)

func TestDuplicateUsesOnlyTheVerifiedCanonicalResult(t *testing.T) {
	c, a := relatedReviewFixture(t)
	a.reason = "DUPLICATE"
	a.canonical = 10
	a.completeRelatedPublication(t, false)

	prepared, err := Prepare(t.Context(), c, 1, 12)
	if err != nil {
		t.Fatal(err)
	}
	resolution := prepared.Plan.Resolution
	if resolution == nil || resolution.Kind != "duplicate" || resolution.Canonical == nil ||
		resolution.Canonical.Issue != 10 || resolution.Canonical.CommentID != 89 {
		t.Fatalf("Prepare() resolution = %+v, want the verified review on issue #10, comment 89", resolution)
	}
	p := bindRelationshipPlan(prepared.Plan)
	for range 2 {
		result, err := Publish(t.Context(), c, p, "", PublishOptions{Actor: "alice", Apply: true})
		if err != nil || result.Status != "completed" || result.PRNumber != 0 ||
			!strings.Contains(result.IssueComment, "/issues/10#issuecomment-89") {
			t.Fatalf("Publish() = %+v, %v, want completion with the canonical result link", result, err)
		}
	}
	if a.commentCreates != 1 || a.doneCalls != 1 || a.closeCalls != 0 || a.prCreates != 0 {
		t.Errorf("writes = %d comments, %d project updates, %d issue closures, %d PRs; want 1, 1, 0, 0",
			a.commentCreates, a.doneCalls, a.closeCalls, a.prCreates)
	}
}

func TestDuplicateCanUseTheCanonicalsMergedManualHelpPR(t *testing.T) {
	c, a := relatedReviewFixture(t)
	a.reason = "DUPLICATE"
	a.canonical = 10
	a.completeManualDocumentation(t)

	prepared, err := Prepare(t.Context(), c, 1, 12)
	if err != nil {
		t.Fatal(err)
	}
	result, err := Publish(t.Context(), c, bindRelationshipPlan(prepared.Plan), "", PublishOptions{Actor: "alice", Apply: true})
	if err != nil || result.Status != "completed" || result.PRNumber != 0 ||
		!strings.Contains(result.IssueComment, "merged documentation PR #3") || a.doneCalls != 1 || a.prCreates != 0 {
		t.Errorf("Publish() = %+v, %v, %d project updates, %d new PRs; want completion using manual documentation PR #3",
			result, err, a.doneCalls, a.prCreates)
	}
}

func TestMixedManualPRDoesNotCertifyCanonicalDocumentation(t *testing.T) {
	c, a := relatedReviewFixture(t)
	a.reason = "DUPLICATE"
	a.canonical = 10
	a.completeManualDocumentation(t)
	a.prFiles = append(a.prFiles, map[string]string{"filename": "engine/unrelated.go"})
	a.pr.ChangedFiles = 2

	_, err := Prepare(t.Context(), c, 1, 12)
	wantReviewHold(t, err, "related-documentation-unverified", []int{10}, []int{3})
}

func TestManualDocumentationDoesNotCertifyLaterImplementation(t *testing.T) {
	c, a := relatedReviewFixture(t)
	a.reason = "DUPLICATE"
	a.canonical = 10
	a.completeManualDocumentation(t)
	a.mergeSHA = strings.Repeat("b", 40)

	_, err := Prepare(t.Context(), c, 1, 12)
	wantReviewHold(t, err, "related-documentation-unverified", []int{10}, []int{2, 3})
}

func TestCanonicalRequirementEditInvalidatesPreparedManualEvidence(t *testing.T) {
	c, a := relatedReviewFixture(t)
	a.reason = "DUPLICATE"
	a.canonical = 10
	a.completeManualDocumentation(t)
	prepared, err := Prepare(t.Context(), c, 1, 12)
	if err != nil {
		t.Fatal(err)
	}
	a.relatedBody = "Support the new and legacy configurations."

	_, err = Publish(t.Context(), c, bindRelationshipPlan(prepared.Plan), "", PublishOptions{Actor: "alice", Apply: true})
	if !errors.Is(err, errStaleRelationships) || a.commentCreates != 0 || a.doneCalls != 0 {
		t.Errorf("Publish() = %v, %d comments, %d project updates; want stale manual evidence before any write", err, a.commentCreates, a.doneCalls)
	}
}

func TestDuplicateWaitsWhenCanonicalRequirementsChangedAfterMerge(t *testing.T) {
	for _, field := range []string{"body", "title"} {
		t.Run(field, func(t *testing.T) {
			c, a := relatedReviewFixture(t)
			a.reason = "DUPLICATE"
			a.canonical = 10
			a.completeManualDocumentation(t)
			edited := a.pr.MergedAt.Add(time.Hour)
			switch field {
			case "body":
				a.relatedBody = "Support the new and legacy configurations."
				a.relatedBodyEditedAt = edited
			case "title":
				a.relatedTitle = "Support legacy configurations"
				a.relatedTitleRenamedAt = edited
			}

			_, err := Prepare(t.Context(), c, 1, 12)
			wantReviewHold(t, err, "related-documentation-unverified", []int{10}, []int{3})
		})
	}
}

func TestDuplicateWaitsWhenCanonicalReviewIsUnverified(t *testing.T) {
	c, a := relatedReviewFixture(t)
	a.reason = "DUPLICATE"
	a.canonical = 10
	a.completeRelatedPublication(t, false)
	a.relatedComments[0].User = fixer.GitHubUser{Login: "another-user", ID: 11}

	_, err := Prepare(t.Context(), c, 1, 12)
	wantReviewHold(t, err, "duplicate-awaiting-canonical", []int{10}, nil)
}

func TestDuplicateWithIndependentImplementationNeedsMaintainerReview(t *testing.T) {
	c, a := relatedReviewFixture(t)
	a.reason = "DUPLICATE"
	a.canonical = 10
	a.completeRelatedPublication(t, false)
	a.independentImplementation = true

	_, err := Prepare(t.Context(), c, 1, 12)
	wantReviewHold(t, err, "duplicate-conflicting-evidence", []int{10}, []int{7})
}

func TestDuplicateCycleNeedsMaintainerReview(t *testing.T) {
	c, a := relatedReviewFixture(t)
	a.reason = "DUPLICATE"
	a.canonical = 10
	a.relatedCanonical = 1
	a.completeRelatedPublication(t, false)

	_, err := Prepare(t.Context(), c, 1, 12)
	wantReviewHold(t, err, "cyclic-review-relationships", []int{1}, nil)
}

func TestDuplicatePublicationStopsWhenTheCanonicalRelationshipChanges(t *testing.T) {
	c, a := relatedReviewFixture(t)
	a.reason = "DUPLICATE"
	a.canonical = 10
	a.completeRelatedPublication(t, false)
	prepared, err := Prepare(t.Context(), c, 1, 12)
	if err != nil {
		t.Fatal(err)
	}
	a.reason = "COMPLETED"
	a.canonical = 0

	_, err = Publish(t.Context(), c, bindRelationshipPlan(prepared.Plan), "", PublishOptions{Actor: "alice", Apply: true})
	if err == nil || !strings.Contains(err.Error(), "relationships changed") || a.commentCreates != 0 || a.doneCalls != 0 {
		t.Errorf("Publish() = %v, %d comments, %d project updates; want relationship change before writes", err, a.commentCreates, a.doneCalls)
	}
}

func TestParentWaitsForItsChildsOpenDocumentationPR(t *testing.T) {
	c, a := relatedReviewFixture(t)
	a.children = []int{10}
	a.completeRelatedPublication(t, true)
	a.pr.State = "open"
	a.pr.Merged = false

	_, err := Prepare(t.Context(), c, 1, 12)
	wantReviewHold(t, err, "parent-awaiting-children", []int{10}, []int{3})
}

func TestParentWithOnlyChildImplementationReachesResidualAssessment(t *testing.T) {
	c, a := relatedReviewFixture(t)
	a.children = []int{10}
	a.completeRelatedPublication(t, true)

	result, err := Prepare(t.Context(), c, 1, 12)
	if err != nil {
		t.Fatal(err)
	}
	if len(result.Plan.ImplementingPRs) != 0 || len(result.Issue.PRs) != 0 ||
		len(result.Issue.RelatedDocumentation) != 1 || result.Issue.RelatedDocumentation[0].Issue != 10 ||
		result.Issue.RelatedDocumentation[0].PullRequest != 3 || result.Issue.RelatedDocumentation[0].Result == awaitingMergeComment {
		t.Errorf("Prepare() issue = %+v, want verified documentation PR #3 from child #10 and no residual implementation PRs", result.Issue)
	}
}

func TestParentKeepsItsOwnCommitFromTheSamePullRequest(t *testing.T) {
	c, a := relatedReviewFixture(t)
	a.children = []int{10}
	a.scopedSharedImplementation = true
	a.completeRelatedPublication(t, false)

	result, err := Prepare(t.Context(), c, 1, 12)
	if err != nil {
		t.Fatal(err)
	}
	if len(result.Plan.ImplementingPRs) != 1 || result.Plan.ImplementingPRs[0].Number != 2 ||
		!slices.Equal(result.Plan.ImplementingPRs[0].Commits, []string{strings.Repeat("e", 40)}) {
		t.Errorf("Prepare() implementation is %v, want only the parent commit from PR #2", result.Plan.ImplementingPRs)
	}
}

func TestParentKeepsItsExplicitCommitWhenChildUsedTheWholePR(t *testing.T) {
	c, a := relatedReviewFixture(t)
	a.children = []int{10}
	a.rootImplementation = false
	a.rootScopedImplementation = true
	a.completeRelatedPublication(t, false)

	result, err := Prepare(t.Context(), c, 1, 12)
	if err != nil {
		t.Fatal(err)
	}
	want := []string{strings.Repeat("e", 40)}
	prs := result.Plan.ImplementingPRs
	if len(prs) != 1 || prs[0].Number != 2 || !slices.Equal(prs[0].Commits, want) {
		t.Errorf("Prepare() parent implementation = %v, want commits %v from PR #2", prs, want)
	}
}

func TestNotPlannedCompletesDocumentationWithoutClosingIssueAgain(t *testing.T) {
	c, a := relatedReviewFixture(t)
	a.reason = "NOT_PLANNED"
	a.rootImplementation = false
	prepared, err := Prepare(t.Context(), c, 1, 12)
	if err != nil {
		t.Fatal(err)
	}

	result, err := Publish(t.Context(), c, bindRelationshipPlan(prepared.Plan), "", PublishOptions{Actor: "alice", Apply: true})
	if err != nil || result.Status != "completed" || result.PRNumber != 0 || a.closeCalls != 0 ||
		a.doneCalls != 1 || !strings.Contains(result.IssueComment, "closed without plans") {
		t.Errorf("Publish() = %+v, %v, %d issue closes, %d project updates; want a recorded not-planned completion",
			result, err, a.closeCalls, a.doneCalls)
	}
}

func TestNotPlannedWithLandedImplementationNeedsMaintainerReview(t *testing.T) {
	c, a := relatedReviewFixture(t)
	a.reason = "NOT_PLANNED"

	_, err := Prepare(t.Context(), c, 1, 12)
	wantReviewHold(t, err, "not-planned-conflicting-evidence", nil, []int{2})
}

func wantReviewHold(t *testing.T, err error, reason string, issues, prs []int) {
	t.Helper()
	var hold *ReviewHold
	if !errors.As(err, &hold) || hold.Reason != reason || !slices.Equal(hold.Issues, issues) || !slices.Equal(hold.PullRequests, prs) {
		t.Errorf("Prepare() hold = %+v (%v), want %q for issues %v and PRs %v", hold, err, reason, issues, prs)
	}
}

func bindRelationshipPlan(p Plan) Plan {
	if p.Resolution != nil {
		p.PacketSHA256 = Digest(p.Resolution)
	}
	p.ID = ""
	p.ID = Digest(p)
	return p
}

type relatedReviewAPI struct {
	*publicationAPI
	reason                     string
	canonical                  int
	relatedCanonical           int
	relatedTitle               string
	relatedBody                string
	relatedBodyEditedAt        time.Time
	relatedTitleRenamedAt      time.Time
	children                   []int
	relatedComments            []issueComment
	rootImplementation         bool
	independentImplementation  bool
	rootScopedImplementation   bool
	scopedSharedImplementation bool
	manualDocumentation        bool
}

func relatedReviewFixture(t *testing.T) (*Client, *relatedReviewAPI) {
	t.Helper()
	a := &relatedReviewAPI{
		publicationAPI: &publicationAPI{
			plan: Plan{Repository: "org/repo", IssueTitle: "Parent request", BaseSHA: strings.Repeat("a", 40)}, state: "closed", project: "REVIEW",
			head: strings.Repeat("a", 40), viewerLogin: "agent-bot",
		},
		reason: "COMPLETED", rootImplementation: true, relatedTitle: "Child request", relatedBody: "Implement the child feature.",
	}
	server := http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Method != "GET" && strings.HasPrefix(r.URL.Path, "/repos/org/repo/issues/10") {
			t.Errorf("the documentation review changed related issue #10: %s %s", r.Method, r.URL.Path)
		}
		a.serve(w, r)
	})
	return projectClientFixture(t, "org/repo", server), a
}

func (a *relatedReviewAPI) completeRelatedPublication(t *testing.T, withPR bool) {
	t.Helper()
	implementation := docpacket.PR{Number: 2, MergeSHA: a.head, Target: "main"}
	if a.scopedSharedImplementation {
		implementation.Commits = []string{strings.Repeat("f", 40)}
	}
	p := bindRelationshipPlan(Plan{
		Version: "docs-plan-v2", Repository: "org/repo", IssueNumber: 10, IssueNodeID: "ISSUE-10",
		IssueTitle: "Child request", IssueBodyHash: Digest(a.relatedBody), IssueState: "closed",
		DefaultBranch: "main", BaseSHA: a.head, PacketSHA256: strings.Repeat("b", 64),
		Project:         Project{Number: 12, ID: "PROJECT", ItemID: "ITEM", StatusFieldID: "FIELD", ReviewOptionID: "REVIEW", DoneOptionID: "DONE"},
		ImplementingPRs: []docpacket.PR{implementation},
	})
	state := Publication{
		PlanID: p.ID, Plan: &p, Decision: "no_change", Status: "completed", Applied: true,
		CandidateDigest: strings.Repeat("c", 64), IssueComment: "The current help already describes the child feature.",
	}
	if withPR {
		state.Decision = "needed"
		state.PRNumber = 3
		state.CommitSHA = strings.Repeat("d", 40)
		state.MergedHeadSHA = state.CommitSHA
		state.Branch = fmt.Sprintf("agent/docs/10/%s", p.ID[:12])
		a.pr = &pullRequest{Number: 3, State: "closed", Merged: true, ChangedFiles: 1, Body: "Related #10\n\n" + marker(p)}
		a.pr.User.Login = a.viewerLogin
		a.pr.Head.SHA = state.CommitSHA
		a.pr.Head.Ref = state.Branch
		a.pr.Head.Repo.FullName = "org/repo"
		a.pr.Base.Ref = "main"
		a.pr.Base.Repo.FullName = "org/repo"
		a.prFiles = []map[string]string{{"filename": "help/docs/readme.md"}}
		a.mergeSHA = a.head
	}
	encoded, err := json.Marshal(state)
	if err != nil {
		t.Fatal(err)
	}
	a.relatedComments = []issueComment{{
		ID: 89, User: fixer.GitHubUser{Login: a.viewerLogin, ID: 99},
		Body: marker(p) + "\n" + state.IssueComment + "\n\n<!-- qip-docs-state:" + base64.StdEncoding.EncodeToString(encoded) + " -->",
	}}
}

func (a *relatedReviewAPI) completeManualDocumentation(t *testing.T) {
	t.Helper()
	a.completeRelatedPublication(t, true)
	a.relatedComments = []issueComment{}
	a.pr.Body = "Closes #10"
	a.pr.MergedAt = time.Date(2026, 11, 3, 10, 0, 0, 0, time.UTC)
	a.manualDocumentation = true
}

func (a *relatedReviewAPI) serve(w http.ResponseWriter, r *http.Request) {
	write := func(value any) { _ = json.NewEncoder(w).Encode(value) }
	graph := func(value any) { write(map[string]any{"data": value}) }
	switch r.URL.Path {
	case "/users/agent-bot":
		write(fixer.GitHubUser{ID: 99, Login: a.viewerLogin})
		return
	case "/repos/org/repo/issues/10":
		write(map[string]any{
			"number": 10, "node_id": "ISSUE-10", "title": a.relatedTitle, "body": a.relatedBody, "state": "closed",
			"updated_at": "2026-11-04T10:00:00Z",
		})
		return
	case "/repos/org/repo/compare/" + a.mergeSHA + "..." + a.head:
		write(map[string]string{"status": "ahead"})
		return
	case "/repos/org/repo/compare/" + a.head + "..." + a.mergeSHA:
		write(map[string]string{"status": "behind"})
		return
	case "/repos/org/repo/issues/10/comments":
		write(a.relatedComments)
		return
	case "/repos/org/repo/pulls/7/files":
		write([]map[string]string{{"filename": "engine/separate-feature.go"}})
		return
	case "/repos/org/repo/commits/" + strings.Repeat("e", 40):
		write(map[string]any{"files": []map[string]string{{"filename": "engine/parent-feature.go"}}})
		return
	case "/repos/org/repo/commits/" + strings.Repeat("f", 40):
		write(map[string]any{"files": []map[string]string{{"filename": "engine/child-feature.go"}}})
		return
	case "/repos/org/repo/actions/variables/AGENT_ORG_BOT_LOGIN":
		write(map[string]string{"value": a.viewerLogin})
		return
	case "/graphql":
		body, _ := io.ReadAll(r.Body)
		r.Body = io.NopCloser(bytes.NewReader(body))
		var request struct {
			Query     string
			Variables struct {
				Number int
				Node   string
			}
		}
		_ = json.Unmarshal(body, &request)
		if strings.Contains(request.Query, "itemTypes:[RENAMED_TITLE_EVENT]") && request.Variables.Number == 10 {
			var renamed []any
			if !a.relatedTitleRenamedAt.IsZero() {
				renamed = append(renamed, map[string]any{"createdAt": a.relatedTitleRenamedAt})
			}
			var edited any
			if !a.relatedBodyEditedAt.IsZero() {
				edited = a.relatedBodyEditedAt
			}
			issue := map[string]any{
				"id": "ISSUE-10", "title": a.relatedTitle, "body": a.relatedBody,
				"createdAt": "2026-11-01T10:00:00Z", "lastEditedAt": edited,
				"timelineItems": map[string]any{"nodes": renamed},
			}
			graph(map[string]any{"repository": map[string]any{"issue": issue}})
			return
		}
		if strings.Contains(request.Query, "subIssues(first:") {
			ref := func(number int) map[string]any {
				node := "ISSUE"
				if number == 10 {
					node = "ISSUE-10"
				}
				return map[string]any{"id": node, "number": number, "repository": map[string]string{"nameWithOwner": "org/repo"}}
			}
			issue := ref(request.Variables.Number)
			state, reason := "CLOSED", "COMPLETED"
			nodes := []any{}
			if request.Variables.Number == 1 {
				state, reason = strings.ToUpper(a.state), a.reason
				if a.canonical > 0 {
					issue["duplicateOf"] = ref(a.canonical)
				}
				for _, child := range a.children {
					nodes = append(nodes, ref(child))
				}
			}
			if request.Variables.Number == 10 && a.relatedCanonical > 0 {
				reason = "DUPLICATE"
				issue["duplicateOf"] = ref(a.relatedCanonical)
			}
			issue["state"], issue["stateReason"] = state, reason
			issue["subIssues"] = map[string]any{"totalCount": len(nodes), "nodes": nodes}
			graph(map[string]any{"repository": map[string]any{"issue": issue}})
			return
		}
		if strings.Contains(request.Query, "itemTypes:[CROSS_REFERENCED_EVENT,CLOSED_EVENT]") {
			issueNode := "ISSUE"
			if request.Variables.Number == 10 {
				issueNode = "ISSUE-10"
			}
			var nodes []any
			if request.Variables.Number == 10 || a.rootImplementation {
				number := 2
				if issueNode == "ISSUE" && a.independentImplementation {
					number = 7
				}
				pr := a.implementationPR(number)
				if a.scopedSharedImplementation {
					pr["closingIssuesReferences"] = map[string]any{"nodes": []map[string]string{{"id": "ISSUE"}, {"id": "ISSUE-10"}}}
				}
				nodes = append(nodes, map[string]any{"closer": pr})
			}
			if request.Variables.Number == 10 && a.manualDocumentation {
				nodes = append(nodes, map[string]any{"closer": a.implementationPR(3)})
			}
			graph(map[string]any{"repository": map[string]any{"issue": map[string]any{"id": issueNode, "timelineItems": map[string]any{"nodes": nodes}}}})
			return
		}
		if (a.scopedSharedImplementation || a.rootScopedImplementation && request.Variables.Number == 1) &&
			strings.Contains(request.Query, "itemTypes:[REFERENCED_EVENT]") {
			var commits []string
			if a.scopedSharedImplementation {
				commits = append(commits, strings.Repeat("f", 40))
			}
			if request.Variables.Number == 1 {
				commits = append(commits, strings.Repeat("e", 40))
			}
			var nodes []any
			for _, sha := range commits {
				commit := map[string]any{
					"oid": sha, "message": fmt.Sprintf("Implement the feature\n\nRefs #%d", request.Variables.Number),
					"associatedPullRequests": map[string]any{"nodes": []any{a.implementationPR(2)}},
				}
				nodes = append(nodes, map[string]any{"isDirectReference": true, "commitRepository": map[string]string{"nameWithOwner": "org/repo"}, "commit": commit})
			}
			graph(map[string]any{"repository": map[string]any{"issue": map[string]any{"number": request.Variables.Number, "timelineItems": map[string]any{"nodes": nodes}}}})
			return
		}
		if strings.Contains(request.Query, "projectV2(number:") && request.Variables.Node == "ISSUE-10" {
			relatedProject := *a.publicationAPI
			relatedProject.project = "DONE"
			relatedProject.serve(w, r)
			return
		}
	}
	a.publicationAPI.serve(w, r)
}

func (a *relatedReviewAPI) implementationPR(number int) map[string]any {
	merge := a.head
	if number == 3 {
		merge = a.mergeSHA
	}
	return map[string]any{
		"number": number, "merged": true, "state": "MERGED", "baseRefName": "main",
		"repository": map[string]string{"nameWithOwner": "org/repo"}, "mergeCommit": map[string]string{"oid": merge},
	}
}

func TestCompletedCommentReplacesPendingMergeMessage(t *testing.T) {
	state := Publication{Decision: "needed", PRNumber: 57, IssueComment: awaitingMergeComment}
	if got := state.completedComment(); got != "Documentation PR #57 was merged." {
		t.Errorf("completed message = %q", got)
	}
}
