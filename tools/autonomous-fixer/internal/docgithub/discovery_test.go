package docgithub

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"io"
	"maps"
	"net/http"
	"reflect"
	"slices"
	"strings"
	"testing"

	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/docpacket"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/fixer"
)

type referencedPR struct {
	state, closes, file string
}

type scheduleAPI struct {
	mergedPR           map[string]any
	referenceFiles     []map[string]string
	referenceFileCount int
	filesStatus        int
	publicationAPI
	activeRuns         []fixer.WorkflowRun
	attempts           map[string]fixer.WorkflowRun
	jobs               map[string][]any
	reference          *referencedPR
	referenceTitle     string
	referenceBody      string
	implementationFile string
	secondEligible     bool
	nextHead           string
	repoReads          int
	headReads          int
}

func scheduleFixture(t *testing.T) (*Client, *scheduleAPI, Plan) {
	t.Helper()
	base := strings.Repeat("a", 40)
	a := &scheduleAPI{
		publicationAPI: publicationAPI{
			viewerLogin: "agent-bot", orgBotLogin: "agent-bot", plan: Plan{Repository: "org/repo", IssueTitle: "Document the change", BaseSHA: base},
			state: "closed", project: "REVIEW", head: base,
		},
		attempts: map[string]fixer.WorkflowRun{}, jobs: map[string][]any{},
	}
	c := projectClientFixture(t, a.plan.Repository, a.serve)
	prepared, err := Prepare(t.Context(), c, 1, 12)
	if err != nil {
		t.Fatal(err)
	}
	plan := prepared.Plan
	plan.PacketSHA256 = strings.Repeat("b", 64)
	plan.ID = ""
	plan.ID = Digest(plan)
	return c, a, plan
}

func (a *scheduleAPI) serve(w http.ResponseWriter, r *http.Request) {
	write := func(v any) { _ = json.NewEncoder(w).Encode(v) }
	graph := func(v any) { write(map[string]any{"data": v}) }
	if r.URL.Path == "/graphql" {
		body, _ := io.ReadAll(r.Body)
		r.Body = io.NopCloser(bytes.NewReader(body))
		var query struct {
			Query     string
			Variables map[string]any
		}
		_ = json.Unmarshal(body, &query)
		if strings.Contains(query.Query, "pullRequest(number:$number)") && a.mergedPR != nil {
			pr := a.mergedPR
			if !strings.Contains(query.Query, "mergeCommit{message}") {
				pr = maps.Clone(pr)
				delete(pr, "mergeCommit")
			}
			graph(map[string]any{"repository": map[string]any{"pullRequest": pr}})
			return
		}
		if strings.Contains(query.Query, "items(first:100,after:") {
			item := func(number int, repo, option string, archived bool) any {
				return map[string]any{
					"isArchived":       archived,
					"fieldValueByName": map[string]any{"optionId": option, "field": map[string]string{"id": "FIELD"}},
					"content":          map[string]any{"__typename": "Issue", "number": number, "repository": map[string]string{"nameWithOwner": repo}},
				}
			}
			items := []any{item(2, "org/repo", "DONE", false), item(9, "other/repo", "REVIEW", false)}
			page := map[string]any{"hasNextPage": true, "endCursor": "NEXT"}
			if query.Variables["cursor"] == "NEXT" {
				items = []any{item(1, "org/repo", "REVIEW", false), item(3, "org/repo", "REVIEW", true)}
				if a.secondEligible {
					items = append(items, item(4, "org/repo", "REVIEW", false))
				}
				page = map[string]any{"hasNextPage": false}
			}
			project := map[string]any{
				"id":    "PROJECT",
				"field": map[string]any{"id": "FIELD", "options": []any{map[string]string{"name": "In doc review", "id": "REVIEW"}}},
				"items": map[string]any{"nodes": items, "pageInfo": page},
			}
			graph(map[string]any{"repository": map[string]any{"owner": map[string]any{"projectV2": project}}})
			return
		}
		if strings.Contains(query.Query, "subIssues(first:") {
			id := "ISSUE"
			if query.Variables["number"] == float64(4) {
				id = "ISSUE-4"
			}
			graph(map[string]any{"repository": map[string]any{"issue": map[string]any{"id": id, "number": query.Variables["number"], "state": strings.ToUpper(a.state), "subIssues": map[string]any{"totalCount": 0, "nodes": []any{}}}}})
			return
		}
		if strings.Contains(query.Query, "itemTypes:[REFERENCED_EVENT]") {
			graph(map[string]any{"repository": map[string]any{"issue": map[string]any{"number": query.Variables["number"], "timelineItems": map[string]any{"nodes": []any{}}}}})
			return
		}
		if a.reference != nil && strings.Contains(query.Query, "timelineItems") {
			implementation := map[string]any{"number": 2, "merged": true, "baseRefName": "main", "repository": map[string]string{"nameWithOwner": "org/repo"}, "mergeCommit": map[string]string{"oid": a.plan.BaseSHA}}
			existing := map[string]any{"number": 3, "state": a.reference.state, "merged": a.reference.state == "MERGED", "baseRefName": "main", "repository": map[string]string{"nameWithOwner": "org/repo"}}
			existing["changedFiles"] = a.referenceFileCount
			existing["title"] = a.referenceTitle
			existing["bodyText"] = a.referenceBody
			existing["mergeCommit"] = map[string]string{"oid": a.plan.BaseSHA}
			if a.reference.closes != "" {
				existing["closingIssuesReferences"] = map[string]any{"nodes": []any{map[string]any{"id": a.reference.closes, "number": 1}}}
			}
			timeline := map[string]any{"nodes": []any{map[string]any{"closer": implementation}, map[string]any{"source": existing}}}
			graph(map[string]any{"repository": map[string]any{"issue": map[string]any{"id": "ISSUE", "timelineItems": timeline}}})
			return
		}
	}
	switch path := strings.TrimPrefix(r.URL.Path, "/repos/org/repo"); {
	case path == "/compare/"+strings.Repeat("b", 40)+"..."+strings.Repeat("a", 40):
		write(map[string]any{"commits": []any{
			map[string]any{"commit": map[string]string{"message": "See #9"}},
			map[string]any{"commit": map[string]string{"message": "Implement change\n\nRefs #1, #1, other/repo#9"}},
		}})
	case path == "":
		a.repoReads++
		write(map[string]string{"default_branch": "main"})
	case path == "/git/ref/heads/main":
		a.headReads++
		a.publicationAPI.serve(w, r)
		if a.nextHead != "" {
			a.head, a.nextHead = a.nextHead, ""
		}
	case path == "/issues/4" && a.secondEligible:
		write(map[string]any{"number": 4, "node_id": "ISSUE-4", "title": "Another documentation review", "body": "Issue body", "state": a.state})
	case path == "/issues/4/comments" && a.secondEligible:
		write([]issueComment{})
	case path == "/users/agent-bot":
		write(fixer.GitHubUser{Login: "agent-bot", ID: 99})
	case path == "/users/org-bot":
		write(fixer.GitHubUser{Login: "org-bot", ID: 99})
	case path == "/actions/workflows/agent-docs.yaml/runs":
		runs := a.activeRuns
		if runs == nil {
			runs = []fixer.WorkflowRun{}
		}
		write(map[string]any{"workflow_runs": runs})
	case strings.HasSuffix(path, "/jobs"):
		if r.URL.Query().Get("filter") != "all" {
			http.Error(w, "expected jobs from all attempts", http.StatusBadRequest)
			return
		}
		jobs := a.jobs[strings.TrimSuffix(path, "/jobs")]
		if jobs == nil {
			jobs = []any{}
		}
		write(map[string]any{"jobs": jobs})
	case strings.HasPrefix(path, "/actions/runs/"):
		run, ok := a.attempts[path]
		if !ok {
			http.NotFound(w, r)
			return
		}
		write(run)
	case path == "/pulls/2/files" && a.filesStatus != 0:
		w.WriteHeader(a.filesStatus)
	case path == "/pulls/2/files" && a.implementationFile != "":
		write([]map[string]string{{"filename": a.implementationFile}})
	case path == "/pulls/3/files" && a.reference != nil:
		if a.referenceFiles != nil {
			write(a.referenceFiles)
		} else {
			write([]map[string]string{{"filename": a.reference.file}})
		}
	default:
		a.publicationAPI.serve(w, r)
	}
}

func TestScheduleDiscoverySharesOneBaseAcrossTheQueue(t *testing.T) {
	c, a, _ := scheduleFixture(t)
	a.secondEligible = true
	a.repoReads, a.headReads = 0, 0
	a.nextHead = strings.Repeat("c", 40)

	report, err := Discover(t.Context(), c, c.API, 12, 0)
	if err != nil {
		t.Fatal(err)
	}
	if len(report.Eligible) != 2 || report.Eligible[0].Issue != 1 || report.Eligible[1].Issue != 4 {
		t.Errorf("Discover() eligible = %v, want issues #1 and #4", report.Eligible)
	}
	if a.repoReads != 1 || a.headReads != 1 {
		t.Errorf("Discover() read the default branch %d times and its head %d times, want one read each", a.repoReads, a.headReads)
	}
	prepared, err := Prepare(t.Context(), c, 4, 12)
	if err != nil || prepared.Plan.BaseSHA != strings.Repeat("c", 40) || a.repoReads != 2 || a.headReads != 2 {
		t.Errorf("Prepare() base = %q, err = %v, branch reads = %d, head reads = %d, want the new branch head and one more read each",
			prepared.Plan.BaseSHA, err, a.repoReads, a.headReads)
	}
}

func TestScheduleDiscoveryReportsEligibleAndSkippedWithoutWriting(t *testing.T) {
	c, a, plan := scheduleFixture(t)
	for _, tc := range []struct {
		name               string
		active             []fixer.WorkflowRun
		reference          *referencedPR
		implementationFile string
		reason             string
	}{
		{name: "eligible"},
		{name: "active manual work", active: []fixer.WorkflowRun{{Status: "queued", DisplayTitle: "qip-docs|1|run"}}, reason: "active-docs-run"},
		{name: "open documentation PR closes this issue", reference: &referencedPR{"OPEN", "ISSUE", "help/docs/topic.md"}, reason: "existing-docs-pr"},
		{name: "open documentation PR mentions this issue", reference: &referencedPR{"OPEN", "", "help/docs/topic.md"}},
		{name: "merged documentation PR mentions this issue", reference: &referencedPR{"MERGED", "", "help/docs/topic.md"}},
		{name: "open documentation PR closes a foreign issue with the same number", reference: &referencedPR{"OPEN", "OTHER_ISSUE", "help/docs/topic.md"}},
		{name: "merged product PR closes a foreign issue with the same number", reference: &referencedPR{"MERGED", "OTHER_ISSUE", "ui/src/App.tsx"}, reason: "ambiguous-implementations"},
		{name: "fixer evaluation mentions the issue", reference: &referencedPR{"MERGED", "OTHER_ISSUE", "tools/autonomous-fixer/internal/docpacket/build.go"}},
		{name: "documentation workflow cites a validation issue", reference: &referencedPR{"MERGED", "OTHER_ISSUE", ".github/workflows/agent-docs.yaml"}},
		{name: "implementing PR changes the documentation workflow", implementationFile: ".github/workflows/agent-docs.yaml"},
		{name: "implementing PR changes the fixer", implementationFile: "tools/autonomous-fixer/internal/docpacket/build.go"},
		{name: "implementing PR changes only e2e tests", implementationFile: "e2e/specs/ui/navigation.spec.ts"},
		{name: "implementing PR changes only module tests", implementationFile: "engine/src/test/java/EngineTest.java"},
	} {
		t.Run(tc.name, func(t *testing.T) {
			a.activeRuns, a.reference, a.implementationFile = tc.active, tc.reference, tc.implementationFile
			report, err := Discover(t.Context(), c, c.API, 12, 0)
			if err != nil || a.commentCreates != 0 {
				t.Fatal(report, err, a.commentCreates)
			}
			wantSkipped := []ScheduleSkip{{Reason: "outside-repository"}, {Issue: 2, Reason: "outside-doc-review"}, {Issue: 3, Reason: "archived"}}
			wantEligible := []ScheduleCandidate{}
			if tc.reason == "" {
				wantEligible = append(wantEligible, ScheduleCandidate{Issue: 1, Basis: scheduleBasis(plan)})
			} else {
				skip := ScheduleSkip{Issue: 1, Reason: tc.reason}
				if tc.reason == "ambiguous-implementations" || tc.reason == "existing-docs-pr" {
					skip.Related = &ReviewHold{Reason: tc.reason, PullRequests: []int{3}}
				}
				if tc.reason == "ambiguous-implementations" {
					skip.Related.References = []pullRequestReference{{Number: 3, Issue: 1}}
				}
				wantSkipped = slices.Insert(wantSkipped, 1, skip)
			}
			if !reflect.DeepEqual(report, ScheduleReport{Eligible: wantEligible, Skipped: wantSkipped}) {
				t.Fatalf("unexpected discovery result: %+v", report)
			}
		})
	}
}

func TestManualPrepareReportsTheBlockingPRBeforeWork(t *testing.T) {
	c, api, _ := scheduleFixture(t)
	for _, test := range []struct {
		pr     referencedPR
		reason string
	}{
		{referencedPR{"OPEN", "ISSUE", "help/docs/topic.md"}, "existing-docs-pr"},
		{referencedPR{"MERGED", "OTHER_ISSUE", "ui/src/App.tsx"}, "ambiguous-implementations"},
	} {
		api.reference = &test.pr
		_, err := PrepareReview(t.Context(), c, 1, 12)
		hold := AsReviewHold(err)
		if hold == nil || hold.Reason != test.reason || !slices.Equal(hold.PullRequests, []int{3}) || !strings.Contains(hold.Message(c.Repository), "https://github.com/org/repo/pull/3") {
			t.Fatalf("manual preparation: got %v, want %s and a link to PR #3", err, test.reason)
		}
	}
}

func TestWeakMergedReferenceExplainsWhatThePRSays(t *testing.T) {
	c, api, _ := scheduleFixture(t)
	api.reference = &referencedPR{"MERGED", "OTHER_ISSUE", "ui/src/App.tsx"}
	api.referenceTitle = "Retire the defect register"
	api.referenceBody = "## Summary\n\nUpdates other/repo#1 and issue #10.\n\n" + strings.Repeat("Long introduction. ", 20) +
		"Migrates archived references including #1 to the issue tracker.\n\nUnrelated changes."

	_, err := PrepareReview(t.Context(), c, 1, 12)
	hold := AsReviewHold(err)
	if hold == nil || hold.Reason != "ambiguous-implementations" {
		t.Fatalf("PrepareReview() error = %v, want an ambiguous implementations hold", err)
	}
	report, err := Discover(t.Context(), c, c.API, 12, 1)
	if err != nil || len(report.Skipped) != 1 || !reflect.DeepEqual(report.Skipped[0].Related, hold) {
		t.Fatalf("Discover() = %+v, %v, want the same hold as manual preparation", report, err)
	}
	message := hold.Message(c.Repository)
	for _, want := range []string{"https://github.com/org/repo/pull/3", "Retire the defect register", "archived references including #1 to the issue tracker",
		"GitHub has no closing link from this PR to issue [#1](https://github.com/org/repo/issues/1)."} {
		if !strings.Contains(message, want) {
			t.Errorf("hold %q omits %q", message, want)
		}
	}
	if strings.Contains(message, "other/repo#1") || strings.Contains(message, "Unrelated changes") {
		t.Errorf("hold %q quotes an unrelated part of the PR", message)
	}
}

func TestManualPrepareListsMergedDocumentationWhenNoProductChangeIsLinked(t *testing.T) {
	c, api, _ := scheduleFixture(t)
	api.implementationFile = "help/docs/README.md"
	_, err := PrepareReview(t.Context(), c, 1, 12)
	hold := AsReviewHold(err)
	if hold == nil || hold.Reason != "missing-implementation" || !slices.Equal(hold.PullRequests, []int{2}) {
		t.Fatalf("got %v, want the merged PR for manual inspection", err)
	}
	if !strings.Contains(hold.Message(c.Repository), "GitHub lists this PR as a closing PR for issue [#1](https://github.com/org/repo/issues/1).") {
		t.Errorf("hold %q omits the merged PR's closing link", hold.Message(c.Repository))
	}
}

func TestWeakMergedReferenceSurvivesWorkflowOutputAsLiteralText(t *testing.T) {
	c, api, _ := scheduleFixture(t)
	api.reference = &referencedPR{"MERGED", "OTHER_ISSUE", "ui/src/App.tsx"}
	api.referenceTitle = "@team\n::set-output name=claimed::true\r\n##[error]"
	api.referenceBody = "Reference #1 ``` <img src=x> ${{ env.ACTION }} [link](https://example.com) " + strings.Repeat("Long description. ", 8192)

	_, err := PrepareReview(t.Context(), c, 1, 12)
	hold := AsReviewHold(err)
	if hold == nil {
		t.Fatalf("PrepareReview() error = %v, want a review hold", err)
	}
	encoded, err := json.Marshal(hold)
	if err != nil {
		t.Fatal(err)
	}
	var decoded ReviewHold
	if err := json.Unmarshal(encoded, &decoded); err != nil {
		t.Fatal(err)
	}
	message := decoded.Message(c.Repository)
	for _, out := range []string{string(encoded), message} {
		for _, unsafe := range []string{"@team", "::", "##[", "${{", "\r", "\n"} {
			if strings.Contains(out, unsafe) {
				t.Errorf("diagnostic contains %q in %q", unsafe, out)
			}
		}
		if len(out) > 1024 {
			t.Errorf("diagnostic contains %d bytes, want at most 1024", len(out))
		}
	}
	if !strings.Contains(message, "Description excerpt ```` Reference #1 ``` <img src=x>") ||
		!strings.Contains(message, "… ````. GitHub") {
		t.Errorf("hold %q does not render the PR excerpt as literal text", message)
	}
}

func TestWeakMergedReferenceWithNoMatchingTextReportsTimelineEvidence(t *testing.T) {
	c, api, _ := scheduleFixture(t)
	api.reference = &referencedPR{"MERGED", "OTHER_ISSUE", "ui/src/App.tsx"}
	api.referenceBody = "The existing body discusses issue #10 and owner/other#1."

	_, err := PrepareReview(t.Context(), c, 1, 12)
	hold := AsReviewHold(err)
	if hold == nil {
		t.Fatalf("PrepareReview() error = %v, want a review hold", err)
	}
	message := hold.Message(c.Repository)
	if !strings.Contains(message, "The reference comes from the GitHub timeline.") || strings.Contains(message, "The existing body") {
		t.Errorf("hold %q does not distinguish the timeline reference from the unrelated body", message)
	}
}

func TestManualReviewPropagatesGitHubReadFailures(t *testing.T) {
	c, api, _ := scheduleFixture(t)
	for _, status := range []int{http.StatusForbidden, http.StatusServiceUnavailable} {
		api.filesStatus = status
		_, prepareErr := PrepareReview(t.Context(), c, 1, 12)
		_, commandErr := Discover(t.Context(), c, c.API, 12, 1)
		for _, err := range []error{prepareErr, commandErr} {
			var response *fixer.HTTPError
			if !errors.As(err, &response) || response.Status != status || AsReviewHold(err) != nil {
				t.Fatalf("read failure %d: got %v, want the GitHub error", status, err)
			}
		}
	}
}

func TestScheduledClaimDeduplicatesAndRecoversBeforeModelWork(t *testing.T) {
	c, a, plan := scheduleFixture(t)
	ctx := context.Background()
	basis := scheduleBasis(plan)
	differentBase := plan
	differentBase.BaseSHA = strings.Repeat("c", 40)
	if scheduleBasis(differentBase) != basis {
		t.Fatal("an unrelated default branch change replaced the schedule basis")
	}
	differentBase.ImplementingPRs = []docpacket.PR{{Number: 8, MergeSHA: strings.Repeat("d", 40), Target: "main"}}
	if scheduleBasis(differentBase) == basis {
		t.Fatal("changed implementation retained the previous schedule basis")
	}
	claim := func(run int64, applied bool, reason string, commentCount int) {
		t.Helper()
		claimed, got, err := ClaimSchedule(ctx, c, c.API, plan, basis, "alice", ScheduledAttempt{RunID: run, Attempt: 1})
		var want *ReviewHold
		if reason != "" {
			want = &ReviewHold{Reason: reason}
		}
		if err != nil || claimed != applied || !reflect.DeepEqual(got, want) || a.commentCreates != commentCount {
			t.Fatalf("claim %d = %v/%s/%v, comments %d", run, claimed, got, err, a.commentCreates)
		}
	}
	a.uncertainComment = true
	claim(500, true, "", 1)
	claim(500, true, "", 1)
	const firstPath = "/actions/runs/500"
	first := fixer.WorkflowRun{ID: 500, RunAttempt: 1, HeadRepository: fixer.Repository{FullName: "org/repo"}, HeadBranch: "main", Event: "schedule", Path: scheduleWorkflow, Status: "in_progress"}
	a.attempts[firstPath] = first
	claim(501, false, "active-docs-run", 1)
	first.Status = "completed"
	a.attempts[firstPath] = first
	job := func(outcome string) any {
		return map[string]any{"name": "Process documentation issue #1 / Work on documentation issue #1", "steps": []any{
			map[string]string{"name": "Run documentation work", "status": "completed", "conclusion": outcome},
		}}
	}
	a.jobs[firstPath] = []any{job("failure")}
	claim(501, false, "basis-already-attempted", 1)
	a.jobs[firstPath] = []any{job("skipped")}
	claim(501, true, "", 2)
}

func TestScheduleHistoryRequiresTrustedWorkflowEvent(t *testing.T) {
	c, api, plan := scheduleFixture(t)
	const path = "/actions/runs/500"
	api.jobs[path] = []any{map[string]any{
		"name":  "Documentation command / Process documentation issue #1 / Work on documentation issue #1",
		"steps": []any{map[string]string{"name": "Run documentation work", "status": "completed", "conclusion": "success"}},
	}}
	for _, tc := range []struct {
		name, event, workflow, want string
	}{
		{"scheduled queue", "schedule", ".github/workflows/agent-docs-schedule.yaml", "basis-already-attempted"},
		{"dispatched queue", "workflow_dispatch", ".github/workflows/agent-docs-schedule.yaml@main", "basis-already-attempted"},
		{"legacy command", "issue_comment", ".github/workflows/agent-docs-schedule.yaml", "basis-already-attempted"},
		{"controller command", "issue_comment", ".github/workflows/agent-control.yaml", "basis-already-attempted"},
		{"controller dispatch", "workflow_dispatch", ".github/workflows/agent-control.yaml", ""},
		{"implementation merge", "pull_request_target", ".github/workflows/agent-docs-schedule.yaml", "basis-already-attempted"},
		{"nondefault workflow ref", "issue_comment", ".github/workflows/agent-control.yaml@topic", ""},
	} {
		t.Run(tc.name, func(t *testing.T) {
			api.attempts[path] = fixer.WorkflowRun{ID: 500, RunAttempt: 1, HeadRepository: fixer.Repository{FullName: "org/repo"}, HeadBranch: "main", Event: tc.event, Path: tc.workflow, Status: "completed"}
			if tc.event == "pull_request_target" {
				run := api.attempts[path]
				run.HeadBranch, run.HeadRepository.FullName = "fix/issue", "contributor/repo"
				api.attempts[path] = run
			}
			got, err := previousScheduleWork(t.Context(), c.API, c.Repository, plan.IssueNumber, ScheduledAttempt{RunID: 500, Attempt: 1})
			if got != tc.want || (err == nil) != (tc.want != "") {
				t.Errorf("previousScheduleWork(%q, %q) = %q, %v; want %q", tc.event, tc.workflow, got, err, tc.want)
			}
		})
	}
}

func TestScheduleRecoversAfterCancellationBeforeRunnerAssignment(t *testing.T) {
	c, api, plan := scheduleFixture(t)
	const attemptPath = "/actions/runs/500"
	api.attempts[attemptPath] = fixer.WorkflowRun{ID: 500, RunAttempt: 1, HeadRepository: fixer.Repository{FullName: c.Repository}, HeadBranch: "main", Event: "schedule", Path: scheduleWorkflow, Status: "completed", Conclusion: "cancelled"}
	for _, tc := range []struct {
		name   string
		runner int64
		steps  []any
		want   string
	}{
		{name: "cancelled in queue", steps: []any{}},
		{name: "incomplete record for assigned runner", runner: 42, steps: []any{}, want: "basis-already-attempted"},
		{name: "missing steps", want: "basis-already-attempted"},
		{name: "cancelled during model work", runner: 42, steps: []any{map[string]string{"name": "Run documentation work", "status": "completed", "conclusion": "cancelled"}}, want: "basis-already-attempted"},
	} {
		t.Run(tc.name, func(t *testing.T) {
			api.jobs[attemptPath] = []any{map[string]any{"name": "Work on documentation issue #1", "status": "completed", "conclusion": "cancelled", "runner_id": tc.runner, "steps": tc.steps}}
			got, err := previousScheduleWork(t.Context(), c.API, c.Repository, plan.IssueNumber, ScheduledAttempt{RunID: 500, Attempt: 1})
			if err != nil || got != tc.want {
				t.Fatalf("prior work = %q, %v; want %q", got, err, tc.want)
			}
		})
	}
}

func TestScheduledClaimRevalidatesIssueBeforeWriting(t *testing.T) {
	c, a, plan := scheduleFixture(t)
	a.project = "DONE"
	claimed, hold, err := ClaimSchedule(t.Context(), c, c.API, plan, scheduleBasis(plan), "alice", ScheduledAttempt{RunID: 500, Attempt: 1})
	if err != nil || claimed || (hold == nil || hold.Reason != "outside-doc-review") || a.commentCreates != 0 {
		t.Fatal(claimed, hold, err, a.commentCreates)
	}
}

func TestScheduleUsesOrganizationPublisherInSplitMode(t *testing.T) {
	c, api, plan := scheduleFixture(t)
	api.orgBotLogin = ""
	ctx := t.Context()
	basis := scheduleBasis(plan)
	attempt := ScheduledAttempt{RunID: 500, Attempt: 1}
	if _, err := Discover(ctx, c, c.API, 12, 1); err == nil || !strings.Contains(err.Error(), "AGENT_ORG_BOT_LOGIN") {
		t.Fatalf("discovery with an empty organization login: %v", err)
	}
	if _, _, err := ClaimSchedule(ctx, c, c.API, plan, basis, "alice", attempt); err == nil || !strings.Contains(err.Error(), "AGENT_ORG_BOT_LOGIN") || api.commentCreates != 0 {
		t.Fatalf("claim with an empty organization login: %v, comments=%d", err, api.commentCreates)
	}
	api.orgBotLogin = "org-bot"
	if _, _, err := ClaimSchedule(ctx, c, c.API, plan, basis, "alice", attempt); err == nil || !strings.Contains(err.Error(), "authenticated publisher does not match AGENT_ORG_BOT_LOGIN") || api.commentCreates != 0 {
		t.Fatalf("claim with legacy publisher token: %v, comments=%d", err, api.commentCreates)
	}
	api.viewerLogin = "org-bot"
	report, err := Discover(ctx, c, c.API, 12, 1)
	if err != nil || !reflect.DeepEqual(report.Eligible, []ScheduleCandidate{{Issue: 1, Basis: basis}}) {
		t.Fatalf("discovery with the organization login: %+v, %v", report, err)
	}
	claimed, hold, err := ClaimSchedule(ctx, c, c.API, plan, basis, "alice", attempt)
	if err != nil || !claimed || hold != nil || api.commentCreates != 1 || api.comments[0].User.Login != "org-bot" {
		t.Fatalf("organization claim: claimed=%v, reason=%q, comments=%d, error=%v", claimed, hold, api.commentCreates, err)
	}
}

func TestScheduleAllowsANewAssessmentAfterSupersedingStalePublication(t *testing.T) {
	c, api, oldPlan := scheduleFixture(t)
	old := &publisher{client: c, plan: oldPlan}
	if err := old.saveState(t.Context(), Publication{Decision: "no_change", Status: "publishing", InitialIssueState: "closed"}); err != nil {
		t.Fatal(err)
	}
	api.head = strings.Repeat("d", 40)
	if result, err := Reconcile(t.Context(), c, oldPlan, PublishOptions{Actor: "alice", Apply: true}); err != nil || result.Status != "superseded" {
		t.Fatalf("retirement: state=%+v, err=%v", result, err)
	}
	newPlan := oldPlan
	newPlan.BaseSHA, newPlan.ID = api.head, ""
	newPlan.ID = Digest(newPlan)
	basis := scheduleBasis(newPlan)
	report, err := Discover(t.Context(), c, c.API, 12, newPlan.IssueNumber)
	if err != nil || !reflect.DeepEqual(report.Eligible, []ScheduleCandidate{{Issue: newPlan.IssueNumber, Basis: basis}}) || api.commentCreates != 1 {
		t.Fatalf("new assessment eligibility: report=%+v, comments=%d, err=%v", report, api.commentCreates, err)
	}
	claimed, hold, err := ClaimSchedule(t.Context(), c, c.API, newPlan, basis, "alice", ScheduledAttempt{RunID: 500, Attempt: 1})
	if err != nil || !claimed || hold != nil || api.commentCreates != 2 {
		t.Fatalf("new assessment claim: claimed=%v, reason=%q, comments=%d, err=%v", claimed, hold, api.commentCreates, err)
	}
}

func TestCommandDiscoveryAndClaimUseTheSameChecks(t *testing.T) {
	c, a, plan := scheduleFixture(t)
	a.project = "DONE"
	report, err := Discover(t.Context(), c, c.API, 12, 1)
	if err != nil || len(report.Eligible) != 0 ||
		!reflect.DeepEqual(report.Skipped, []ScheduleSkip{{Issue: 1, Reason: "outside-doc-review"}}) {
		t.Fatal(report, err)
	}
	a.project = "REVIEW"
	report, err = Discover(t.Context(), c, c.API, 12, 1)
	if err != nil || len(report.Skipped) != 0 ||
		!reflect.DeepEqual(report.Eligible, []ScheduleCandidate{{Issue: 1, Basis: scheduleBasis(plan)}}) {
		t.Fatal(report, err)
	}
	attempt := ScheduledAttempt{RunID: 501, Attempt: 1}
	if _, _, err = ClaimSchedule(t.Context(), c, c.API, plan, scheduleBasis(plan), "bob", attempt); err == nil || a.commentCreates != 0 {
		t.Fatal("unauthorized command claimed the documentation basis")
	}
	claimed, hold, err := ClaimSchedule(t.Context(), c, c.API, plan, scheduleBasis(plan), "alice", attempt)
	if err != nil || !claimed || hold != nil || a.commentCreates != 1 {
		t.Fatal(claimed, hold, err, a.commentCreates)
	}
}

func TestCompletedDocumentationPRDoesNotBlockNewImplementation(t *testing.T) {
	c, _, plan := scheduleFixture(t)
	previous := plan
	previous.ImplementingPRs = []docpacket.PR{{Number: 8, MergeSHA: strings.Repeat("c", 40), Target: "main"}}
	previous.ID = ""
	previous.ID = Digest(previous)
	p := &publisher{client: c, plan: previous}
	if err := p.saveState(t.Context(), Publication{Decision: "needed", Status: "completed", PRNumber: 9}); err != nil {
		t.Fatal(err)
	}
	report, err := Discover(t.Context(), c, c.API, 12, 1)
	if err != nil || len(report.Eligible) != 1 || report.Eligible[0].Basis != scheduleBasis(plan) {
		t.Fatalf("new implementation after a completed documentation PR: %+v, %v", report, err)
	}
}

func TestManualReviewWaitsForUnfinishedPublication(t *testing.T) {
	c, _, plan := scheduleFixture(t)
	p := &publisher{client: c, plan: plan}
	if err := p.saveState(t.Context(), Publication{Decision: "no_change", Status: "publishing", InitialIssueState: "closed"}); err != nil {
		t.Fatal(err)
	}
	_, err := PrepareReview(t.Context(), c, plan.IssueNumber, plan.Project.Number)
	wantReviewHold(t, err, "publication-in-progress", nil, nil)
}

func TestClaimReportsDocumentationPROpenedAfterPrepare(t *testing.T) {
	c, api, plan := scheduleFixture(t)
	api.reference = &referencedPR{state: "OPEN", closes: plan.IssueNodeID, file: "help/docs/readme.md"}
	claimed, hold, err := ClaimSchedule(t.Context(), c, c.API, plan, scheduleBasis(plan), "alice", ScheduledAttempt{RunID: 500, Attempt: 1})
	want := &ReviewHold{Reason: "existing-docs-pr", PullRequests: []int{3}}
	if err != nil || claimed || !reflect.DeepEqual(hold, want) || api.commentCreates != 0 {
		t.Fatalf("claim = %t, %+v, %v; want a hold with PR #3 before writing a claim", claimed, hold, err)
	}
}

func TestClaimIdentifiesChildAddedAfterPrepare(t *testing.T) {
	c, api := relatedReviewFixture(t)
	prepared, err := Prepare(t.Context(), c, 1, 12)
	if err != nil {
		t.Fatal(err)
	}
	plan := prepared.Plan
	plan.PacketSHA256 = strings.Repeat("b", 64)
	plan = bindRelationshipPlan(plan)
	api.children = []int{10}
	api.relatedComments = []issueComment{}
	claimed, hold, err := ClaimSchedule(t.Context(), c, c.API, plan, scheduleBasis(plan), "alice", ScheduledAttempt{RunID: 500, Attempt: 1})
	want := &ReviewHold{Reason: "parent-awaiting-children", Issues: []int{10}}
	if err != nil || claimed || !reflect.DeepEqual(hold, want) || api.commentCreates != 0 {
		t.Fatalf("claim = %t, %+v, %v; want a hold with child #10 before writing a claim", claimed, hold, err)
	}
}

func TestScheduleHistoryCountsPublicationWithoutModelWork(t *testing.T) {
	c, api, plan := scheduleFixture(t)
	const path = "/actions/runs/500"
	api.attempts[path] = fixer.WorkflowRun{ID: 500, RunAttempt: 1, HeadRepository: fixer.Repository{FullName: c.Repository}, HeadBranch: "main", Event: "schedule", Path: scheduleWorkflow, Status: "completed"}
	for _, tc := range []struct{ job, conclusion, want string }{
		{"Process documentation issue #1 / publish", "failure", "basis-already-attempted"},
		{"Documentation command / Process documentation issue #1 / publish", "success", "basis-already-attempted"},
		{"Process documentation issue #11 / publish", "success", ""},
		{"Process documentation issue #1 / publish", "skipped", ""},
	} {
		api.jobs[path] = []any{
			map[string]any{"name": "Process documentation issue #1 / Work on documentation issue #1", "conclusion": "skipped", "steps": []any{}},
			map[string]any{"name": tc.job, "steps": []any{map[string]string{"name": "Publish the documentation result", "status": "completed", "conclusion": tc.conclusion}}},
		}
		got, err := previousScheduleWork(t.Context(), c.API, c.Repository, plan.IssueNumber, ScheduledAttempt{RunID: 500, Attempt: 1})
		if err != nil || got != tc.want {
			t.Errorf("%s (%s): got %q, %v; want %q", tc.job, tc.conclusion, got, err, tc.want)
		}
	}
}

func TestAgentOnlyReferenceRequiresTheWholeDiff(t *testing.T) {
	agentFile := map[string]string{"filename": ".cursor/rules/ci-fix.mdc"}
	config := map[string]string{"filename": "apm.lock.yaml"}
	for _, tc := range []struct {
		name, closes string
		files        []map[string]string
		total        int
		hold         bool
	}{
		{"weak tooling reference", "OTHER", []map[string]string{agentFile, config}, 2, false},
		{"incomplete listing", "OTHER", []map[string]string{agentFile}, 2, true},
		{"missing product path after agent markdown", "OTHER", []map[string]string{{"filename": "runtime-catalog/AGENTS.md"}}, 2, true},
		{"linked agent instructions", "ISSUE", []map[string]string{{"filename": ".apm/skills/review/SKILL.md"}}, 1, false},
		{"mixed with tests", "OTHER", []map[string]string{agentFile, {"filename": "e2e/specs/ui/foo.spec.ts"}}, 2, true},
		{"mixed with product", "OTHER", []map[string]string{agentFile, {"filename": "engine/main.go"}}, 2, true},
		{"moved product code", "OTHER", []map[string]string{{"filename": ".agents/skills/run.sh", "previous_filename": "scripts/run.sh", "status": "renamed"}}, 1, true},
		{"agent PR closes issue", "ISSUE", []map[string]string{agentFile, config}, 2, false},
	} {
		t.Run(tc.name, func(t *testing.T) {
			c, api, _ := scheduleFixture(t)
			api.reference = &referencedPR{"MERGED", tc.closes, ""}
			api.referenceFiles, api.referenceFileCount = tc.files, tc.total
			prepared, err := Prepare(t.Context(), c, 1, 12)
			if tc.hold {
				if !slices.Contains(prepared.Ambiguous, 3) {
					t.Fatalf("ambiguous PRs = %v, error = %v, want PR #3", prepared.Ambiguous, err)
				}
				return
			}
			if err != nil {
				t.Fatal(err)
			}
			if tc.closes == "ISSUE" {
				if len(prepared.Plan.ImplementingPRs) != 2 || prepared.Plan.ImplementingPRs[1].Number != 3 {
					t.Fatalf("implementing PRs = %v, want PRs #2 and #3", prepared.Plan.ImplementingPRs)
				}
			} else if !slices.Contains(prepared.Excluded, 3) {
				t.Fatalf("excluded PRs = %v, want PR #3", prepared.Excluded)
			}
		})
	}
}

func TestConfirmedImplementationAllowsSupplementaryReview(t *testing.T) {
	c, api, original := scheduleFixture(t)
	api.reference = &referencedPR{"MERGED", "OTHER_ISSUE", "ui/src/App.tsx"}
	api.referenceFileCount = 1
	api.referenceTitle = "Improve navigation"
	api.referenceBody = "Includes a regression test for #1."
	p, err := PrepareReview(t.Context(), c, 1, 12)
	if err != nil {
		t.Fatal(err)
	}
	if p.Complete || len(p.Plan.ImplementingPRs) != 1 || p.Plan.ImplementingPRs[0].Number != 2 || len(p.Limitations) == 0 || !strings.Contains(strings.Join(p.Limitations, " "), "regression test for #1") {
		t.Fatalf("unexpected primary or supplementary evidence: %+v", p)
	}
	report, err := Discover(t.Context(), c, c.API, 12, 1)
	if err != nil || len(report.Eligible) != 1 || report.Eligible[0].Basis != scheduleBasis(p.Plan) || scheduleBasis(original) == scheduleBasis(p.Plan) {
		t.Fatalf("discovery did not pin the supplemental PR: %+v, %v", report, err)
	}
	if _, err := Revalidate(t.Context(), c, p.Plan); err != nil {
		t.Fatal(err)
	}
	api.reference = nil
	if _, err := Revalidate(t.Context(), c, p.Plan); err == nil {
		t.Fatal("accepted a missing supplemental PR")
	}
}

func TestSupplementalPRDoesNotReplaceMissingEvidence(t *testing.T) {
	for _, tc := range []struct {
		name, primary, mention string
		files                  int
	}{
		{"no primary implementation", "help/docs/topic.md", "Follow-up to #1", 1},
		{"incomplete listing", "engine/main.go", "Follow-up to #1", 2},
		{"foreign issue number", "engine/main.go", "Follow-up to other/repo#1", 1},
	} {
		t.Run(tc.name, func(t *testing.T) {
			c, api, _ := scheduleFixture(t)
			api.implementationFile = tc.primary
			api.reference = &referencedPR{"MERGED", "OTHER_ISSUE", "ui/src/App.tsx"}
			api.referenceBody, api.referenceFileCount = tc.mention, tc.files
			_, err := PrepareReview(t.Context(), c, 1, 12)
			if hold := AsReviewHold(err); hold == nil || hold.Reason != "ambiguous-implementations" {
				t.Fatalf("expected a hold for %s, got %v", tc.name, err)
			}
		})
	}
}

func TestSupplementalPRIncludesCauseAndFixAroundMention(t *testing.T) {
	c, api, _ := scheduleFixture(t)
	api.reference = &referencedPR{"MERGED", "OTHER_ISSUE", "engine/main.go"}
	api.referenceFileCount = 1
	api.referenceBody = strings.Repeat("Unrelated introduction. ", 180) + "\nA restart skipped cleanup for issue #1.\n\nMicroDomainService.deploy writes configuration first to prevent another rollout.\n" + strings.Repeat("Unrelated appendix. ", 180)
	p, err := PrepareReview(t.Context(), c, 1, 12)
	if err != nil || len(p.Plan.SupplementalPRs) != 1 {
		t.Fatalf("supplemental review: %v, %v", p.Plan.SupplementalPRs, err)
	}
	text := p.Plan.SupplementalPRs[0].Excerpt
	if !strings.Contains(text, "issue #1") || !strings.Contains(text, "MicroDomainService.deploy") || len(text) >= len(api.referenceBody) {
		t.Errorf("missing context or unbounded excerpt: %q", text)
	}
}

func TestSupplementalPRPreservesMentionAtEndOfTitle(t *testing.T) {
	c, api, _ := scheduleFixture(t)
	api.reference = &referencedPR{"MERGED", "OTHER_ISSUE", "ui/src/App.tsx"}
	api.referenceFileCount = 1
	api.referenceTitle = strings.Repeat("Long description. ", 7) + "Fix navigation for #1"
	api.referenceBody = "The change affects the parent folder."
	p, err := PrepareReview(t.Context(), c, 1, 12)
	if err != nil || len(p.Plan.SupplementalPRs) != 1 {
		t.Fatalf("supplemental review: %v, %v", p.Plan.SupplementalPRs, err)
	}
	if excerpt := p.Plan.SupplementalPRs[0].Excerpt; !strings.Contains(excerpt, "Fix navigation for #1") {
		t.Fatalf("missing title reference in %q", excerpt)
	}
}

func TestSupplementalPRMustMatchUnresolvedNumber(t *testing.T) {
	e := relationshipEvidence{implementationLinks: implementationLinks{
		PRs: []docpacket.PR{{Number: 1}}, Ambiguous: []int{2}, Supplemental: []SupplementalPR{{Number: 3}},
	}}
	p := Plan{SupplementalPRs: e.Supplemental}
	if len(e.supplementalForReview()) != 0 || p.matchesSupplemental(e) {
		t.Fatal("PR #3 cannot resolve a reference to PR #2")
	}
}

func TestDiscoverMergedOnlyReviewsIssuesImplementedByThisPR(t *testing.T) {
	c, api, plan := scheduleFixture(t)
	head := strings.Repeat("a", 40)
	event := DocumentationMergeEvent{Action: "closed", Repository: fixer.Repository{FullName: c.Repository, DefaultBranch: "main"}}
	pr := &event.PullRequest
	pr.Number, pr.Merged = 2, true
	pr.Base.Repo.FullName, pr.Base.Ref, pr.Head.SHA = c.Repository, "main", head
	api.mergedPR = map[string]any{
		"number": 2, "merged": true, "baseRefName": "main", "headRefOid": head,
		"closingIssuesReferences": map[string]any{"nodes": []any{
			map[string]any{"number": 1, "repository": map[string]string{"nameWithOwner": c.Repository}},
			map[string]any{"number": 9, "repository": map[string]string{"nameWithOwner": "other/repo"}},
		}},
	}
	check := func(want string) {
		t.Helper()
		report, err := DiscoverMerged(t.Context(), c, c.API, 12, event)
		if err != nil || api.commentCreates != 0 {
			t.Fatal(report, err)
		}
		if want == "" {
			if len(report.Skipped) != 0 || !reflect.DeepEqual(report.Eligible, []ScheduleCandidate{{Issue: 1, Basis: scheduleBasis(plan)}}) {
				t.Fatal(report)
			}
		} else if len(report.Eligible) != 0 || len(report.Skipped) != 1 || report.Skipped[0].Reason != want {
			t.Fatal(report)
		}
	}
	check("")
	api.mergedPR["closingIssuesReferences"] = map[string]any{"nodes": []any{}}
	api.mergedPR["baseRefOid"] = strings.Repeat("b", 40)
	api.mergedPR["commits"] = map[string]any{"totalCount": 2, "nodes": []any{map[string]any{"commit": map[string]string{"message": "See #9"}}}}
	check("")
	api.mergedPR["commits"] = map[string]any{"totalCount": 1, "nodes": []any{map[string]any{"commit": map[string]string{"message": "Refs #1"}}}}
	check("")
	api.project = "DONE"
	check("outside-doc-review")
	api.project = "REVIEW"
	pr.Number, api.mergedPR["number"] = 3, 3
	check("missing-implementation")
	api.mergedPR["merged"] = false
	if _, err := DiscoverMerged(t.Context(), c, c.API, 12, event); err == nil {
		t.Fatal("accepted a merge that GitHub did not confirm")
	}
	api.mergedPR["merged"] = true
	pr.Head.Ref = "agent/docs/1/0123456789ab"
	if _, err := DiscoverMerged(t.Context(), c, c.API, 12, event); err == nil {
		t.Fatal("treated a documentation publication as an implementation")
	}
}

func TestDiscoverMergedReadsClosingReferenceFromSquashMessage(t *testing.T) {
	c, api, plan := scheduleFixture(t)
	event := DocumentationMergeEvent{Action: "closed", Repository: fixer.Repository{FullName: c.Repository, DefaultBranch: "main"}}
	pr := &event.PullRequest
	pr.Number, pr.Merged = 2, true
	pr.Base.Repo.FullName, pr.Base.Ref, pr.Head.SHA = c.Repository, "main", strings.Repeat("a", 40)
	api.mergedPR = map[string]any{
		"number": 2, "merged": true, "baseRefName": "main", "headRefOid": pr.Head.SHA,
		"commits":     map[string]any{"totalCount": 1, "nodes": []any{map[string]any{"commit": map[string]string{"message": "Update the form"}}}},
		"mergeCommit": map[string]string{"message": "Update the form (#2)\n\nFixes #1, fixes other/repo#9\nSee #8\n\nSigned-off-by: Example"},
	}
	report, err := DiscoverMerged(t.Context(), c, c.API, 12, event)
	want := []ScheduleCandidate{{Issue: 1, Basis: scheduleBasis(plan)}}
	if err != nil || !reflect.DeepEqual(report.Eligible, want) || len(report.Skipped) != 0 {
		t.Fatalf("DiscoverMerged() = %+v, %v, want only issue #1", report, err)
	}
}

func TestMergeIssuesKeepsEachLocalClosingReference(t *testing.T) {
	c, api, _ := scheduleFixture(t)
	hook := pullRequest{Number: 2}
	hook.Base.Ref, hook.Head.SHA = "main", strings.Repeat("a", 40)
	api.mergedPR = map[string]any{
		"number": 2, "merged": true, "baseRefName": "main", "headRefOid": hook.Head.SHA,
		"mergeCommit": map[string]string{"message": "Update the form (#2)\n\nFixes #1, resolves org/repo#4, CLOSES: other/repo#9\nCloses #1, #3\nRefs #6, fixes other/repo#8\nRefs #7, closes #5\nSee #8"},
	}
	got, err := c.mergeIssues(t.Context(), hook)
	if err != nil || !slices.Equal(got, []int{1, 3, 4, 5}) {
		t.Fatalf("mergeIssues() = %v, %v, want issues 1, 3, 4, and 5", got, err)
	}
}

func TestRefreshClaimKeepsOneCommentForTheSameBasis(t *testing.T) {
	c, api, plan := scheduleFixture(t)
	ctx := t.Context()
	attempt := ScheduledAttempt{RunID: 500, Attempt: 1}
	basis := scheduleBasis(plan)
	api.head = strings.Repeat("c", 40)
	if claimed, _, err := ClaimSchedule(ctx, c, c.API, plan, basis, "alice", attempt); !errors.Is(err, ErrRefreshBeforeWrite) || claimed || api.commentCreates != 0 {
		t.Fatalf("stale claim = %v, %v, comments %d", claimed, err, api.commentCreates)
	}
	for _, head := range []string{api.head, strings.Repeat("d", 40)} {
		api.head = head
		plan.BaseSHA, plan.ID = head, ""
		plan.ID = Digest(plan)
		if claimed, hold, err := ClaimSchedule(ctx, c, c.API, plan, basis, "alice", attempt); err != nil || !claimed || hold != nil || api.commentCreates != 1 {
			t.Fatalf("claim at %s = %v, %v, %v, comments %d", head, claimed, hold, err, api.commentCreates)
		}
	}
	plan.IssueTitle += " updated"
	plan.ID = ""
	plan.ID = Digest(plan)
	if claimed, hold, err := ClaimSchedule(ctx, c, c.API, plan, basis, "alice", attempt); err != nil || claimed || hold == nil || hold.Reason != "basis-changed" || api.commentCreates != 1 {
		t.Fatalf("changed issue = %v, %v, %v, comments %d", claimed, hold, err, api.commentCreates)
	}
}

func TestRefreshAfterRerunKeepsTheOriginalClaim(t *testing.T) {
	for _, outcome := range []string{"success", "skipped"} {
		t.Run(outcome, func(t *testing.T) {
			c, api, plan := scheduleFixture(t)
			ctx := t.Context()
			basis := scheduleBasis(plan)
			first := ScheduledAttempt{500, 1}
			plan.RequestID, plan.ID = "500:1", ""
			plan.ID = Digest(plan)
			if ok, hold, err := ClaimSchedule(ctx, c, c.API, plan, basis, "alice", first); !ok || hold != nil || err != nil {
				t.Fatalf("initial claim = %v, %v, %v", ok, hold, err)
			}
			const path = "/actions/runs/500"
			api.attempts[path] = fixer.WorkflowRun{ID: 500, RunAttempt: 1, HeadRepository: fixer.Repository{FullName: plan.Repository}, HeadBranch: "main", Event: "workflow_dispatch", Path: scheduleWorkflow, Status: "completed"}
			api.jobs[path] = []any{map[string]any{"name": "Documentation #1 / Process documentation issue #1 / Work on documentation issue #1", "steps": []any{map[string]string{"name": "Run documentation work", "status": "completed", "conclusion": outcome}}}}
			api.head = strings.Repeat("c", 40)
			next, err := PrepareReview(ctx, c, 1, 12)
			if err != nil {
				t.Fatal(err)
			}
			fresh := next.Plan
			fresh.RequestID, fresh.PacketSHA256, fresh.ID = plan.RequestID, plan.PacketSHA256, ""
			fresh.ID = Digest(fresh)
			ok, hold, err := ClaimSchedule(ctx, c, c.API, fresh, basis, "alice", ScheduledAttempt{500, 2})
			if !ok || hold != nil || err != nil || api.commentCreates != 1 {
				t.Fatalf("refresh claim = %v, %v, %v, comments = %d, want one reused comment", ok, hold, err, api.commentCreates)
			}
			for _, attempt := range []ScheduledAttempt{{501, 2}, {500, 2}} {
				if attempt.RunID == 500 {
					api.comments = nil
				}
				ok, hold, err = ClaimSchedule(ctx, c, c.API, fresh, basis, "alice", attempt)
				if attempt.RunID == 501 && outcome == "success" {
					if ok || err != nil || hold == nil || hold.Reason != "basis-already-attempted" || api.commentCreates != 1 {
						t.Errorf("other run after paid work = %v, %v, %v, comments = %d", ok, hold, err, api.commentCreates)
					}
				} else if ok || err == nil || api.commentCreates != 1 {
					t.Errorf("unowned refresh at %+v = %v, %v, comments = %d", attempt, ok, err, api.commentCreates)
				}
			}
		})
	}
}

func TestQueueSkipsWorkStartedOnALaterAttempt(t *testing.T) {
	c, api, plan := scheduleFixture(t)
	ctx := t.Context()
	plan.RequestID, plan.ID = "500:1", ""
	plan.ID = Digest(plan)
	basis := scheduleBasis(plan)
	if ok, hold, err := ClaimSchedule(ctx, c, c.API, plan, basis, "alice", ScheduledAttempt{500, 1}); !ok || err != nil {
		t.Fatalf("initial claim = %v, %v, %v, want a new claim", ok, hold, err)
	}
	const path = "/actions/runs/500"
	api.attempts[path] = fixer.WorkflowRun{
		ID: 500, RunAttempt: 2, HeadRepository: fixer.Repository{FullName: plan.Repository},
		HeadBranch: "main", Event: "workflow_dispatch", Path: scheduleWorkflow, Status: "completed",
	}
	job := func(attempt int, result string) any {
		return map[string]any{
			"run_attempt": attempt,
			"name":        "Documentation #1 / Recheck / Process documentation issue #1 / Work on documentation issue #1",
			"steps":       []any{map[string]string{"name": "Run documentation work", "status": "completed", "conclusion": result}},
		}
	}
	api.jobs[path] = []any{job(1, "skipped"), job(2, "failure")}
	api.head = strings.Repeat("c", 40)
	fresh, err := PrepareReview(ctx, c, 1, 12)
	if err != nil {
		t.Fatal(err)
	}
	next := fresh.Plan
	next.RequestID, next.PacketSHA256, next.ID = plan.RequestID, plan.PacketSHA256, ""
	next.ID = Digest(next)
	if ok, hold, err := ClaimSchedule(ctx, c, c.API, next, basis, "alice", ScheduledAttempt{500, 2}); !ok || err != nil || api.commentCreates != 1 {
		t.Fatalf("rerun claim = %v, %v, %v, comments = %d, want the original claim", ok, hold, err, api.commentCreates)
	}
	stop := ScheduleStop{Actor: "alice", Current: ScheduledAttempt{500, 2}, Basis: basis, Reason: "rejected"}
	if updated, err := RecordScheduleStop(ctx, c, next, stop); !updated || err != nil {
		t.Fatalf("stop after rejection = %v, %v, want an updated claim", updated, err)
	}
	result, err := Discover(ctx, c, c.API, 12, 1)
	if err != nil || len(result.Eligible) != 0 || len(result.Skipped) != 1 || result.Skipped[0].Reason != "basis-already-attempted" {
		t.Fatalf("discovery after paid rerun = %+v, %v, want basis-already-attempted", result, err)
	}
	if _, err := PrepareReview(ctx, c, 1, 12); err != nil {
		t.Fatalf("manual preparation after rejected work: %v", err)
	}
}
