package agentci

import (
	"net/http"
	"sync"
	"testing"

	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/agentpr"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/fixer"
)

type observerFixture struct {
	mu           sync.Mutex
	client       *fixer.GitHubClient
	repository   fixer.Repository
	pr           agentpr.PullRequest
	stateComment fixer.Comment
	opts         Options
	checkStatus  string
	checkReads   int
	prReads      int
	changeOnRead bool
	closeOnRead  bool
}

func observerTestFixture(t *testing.T) *observerFixture {
	t.Helper()
	repo := fixer.Repository{ID: 100, FullName: "org/repo", DefaultBranch: "main"}
	bot := fixer.GitHubUser{ID: 12, Login: "github-actions[bot]", Type: "Bot"}
	run := fixer.RunIdentity{RunID: 89, RunAttempt: 2}
	pr := agentpr.PullRequest{Number: 44, ID: 11, State: "open", Draft: true,
		Head: agentpr.Ref{Ref: "agent/fix/22/89-2", SHA: testHead, Repo: repo}, Base: agentpr.Ref{Ref: "main", SHA: testBase, Repo: repo}}
	state, err := fixer.NewState(fixer.Seed{TaskID: "qip-22", Repository: repo.FullName, IssueNumber: 22, BaseSHA: testBase, TrustedSHA: testBase,
		Requirements: "Fix the defect", ScopePaths: []string{"ui"}}, "someone")
	if err != nil {
		t.Fatal(err)
	}
	state.Mode = "hosted"
	state.Phase = "waiting-ci"
	state.Executions = []fixer.Execution{{ID: "original-worker", Mode: "hosted", AttemptID: state.Attempt.ID, Generation: state.Generation,
		ContractVersion: state.Contract.Version, TrustedSHA: testBase, Stage: "work", Status: "completed", Run: &run}}
	state.HostedPublication = &fixer.HostedPublication{Number: pr.Number, SHA: testPriorHead, Branch: pr.Head.Ref}
	body, err := fixer.EncodeStateComment(state)
	if err != nil {
		t.Fatal(err)
	}
	f := &observerFixture{repository: repo, pr: pr, stateComment: fixer.Comment{ID: 1000, User: bot, Body: body}, checkStatus: "pending",
		opts: Options{EventName: "workflow_dispatch", Repository: repo.FullName, Ref: "refs/heads/main", PullRequest: pr.Number,
			Event: Event{Repository: repo}, RequiredChecks: "build\nexpected"}}
	f.client = testClient(t, func(w http.ResponseWriter, r *http.Request) {
		f.mu.Lock()
		defer f.mu.Unlock()
		switch r.Method + " " + r.URL.Path {
		case "GET /repos/org/repo":
			fixture(w, f.repository)
		case "GET /repos/org/repo/pulls/44":
			pr := f.pr
			if r.Header.Get("X-GitHub-Api-Version") != "2022-11-28" {
				pr.MergeSHA = ""
			}
			f.prReads++
			if f.prReads >= 2 {
				if f.changeOnRead {
					pr.Head.SHA = testPriorHead
				}
				if f.closeOnRead {
					pr.State = "closed"
				}
			}
			fixture(w, pr)
		case "GET /repos/org/repo/pulls":
			fixture(w, []agentpr.PullRequest{f.pr})
		case "GET /users/github-actions[bot]":
			fixture(w, bot)
		case "GET /repos/org/repo/issues/22/comments":
			fixture(w, []fixer.Comment{f.stateComment})
		case "GET /repos/org/repo/rules/branches/main":
			fixture(w, []string{})
		case "GET /repos/org/repo/branches/main":
			fixture(w, map[string]bool{"protected": false})
		case "GET /repos/org/repo/commits/" + testHead + "/check-runs", "GET /repos/org/repo/commits/" + testMerge + "/check-runs":
			f.checkReads++
			fixture(w, map[string][]string{"check_runs": {}})
		case "GET /repos/org/repo/commits/" + testMerge:
			if r.Header.Get("X-GitHub-Api-Version") != "2026-03-10" {
				t.Error("merge commit verification changed the API version")
			}
			fixture(w, map[string]any{"sha": testMerge, "parents": []map[string]string{{"sha": testBase}, {"sha": testHead}}})
		case "GET /repos/org/repo/commits/" + testMerge + "/statuses":
			fixture(w, []string{})
		case "GET /repos/org/repo/commits/" + testHead + "/statuses":
			statuses := []map[string]string{{"context": "build", "state": "success"}}
			if f.checkStatus != "" {
				statuses = append(statuses, map[string]string{"context": "expected", "state": f.checkStatus})
			}
			fixture(w, statuses)
		default:
			t.Errorf("unexpected request %s %s", r.Method, r.URL)
			http.NotFound(w, r)
		}
	})
	return f
}

func TestObservationReturnsCIWithoutWritingComments(t *testing.T) {
	for _, tc := range []struct{ check, want string }{{"", "missing"}, {"pending", "pending"}, {"failure", "failed"}, {"success", "passed"}} {
		t.Run(tc.want, func(t *testing.T) {
			f := observerTestFixture(t)
			f.checkStatus = tc.check
			reports, err := Observe(t.Context(), f.client, f.opts)
			if err != nil || len(reports) != 1 || reports[0].Disposition != "observed" || reports[0].CI.Status != tc.want || reports[0].PullRequest != f.pr.Number {
				t.Fatalf("observed %+v, error %v", reports, err)
			}
		})
	}
}

func TestObservationRequiresCanonicalPublicationAndUnchangedPR(t *testing.T) {
	for _, name := range []string{"forged receipt", "moved head", "closed PR", "stale completion", "test merge completion"} {
		t.Run(name, func(t *testing.T) {
			f := observerTestFixture(t)
			want := ""
			switch name {
			case "forged receipt":
				f.stateComment.User = fixer.GitHubUser{ID: 999, Type: "User"}
			case "moved head":
				f.changeOnRead, want = true, "stale"
			case "closed PR":
				f.closeOnRead, want = true, "stale"
			case "stale completion", "test merge completion":
				f.pr.MergeSHA = testMerge
				f.opts.EventName, f.opts.Event.Action = "workflow_run", "completed"
				run := fixer.WorkflowRun{Event: "pull_request", Status: "completed", ID: 144, HeadRepository: f.repository, HeadBranch: "refs/pull/44/merge", HeadSHA: testPriorHead}
				if name == "test merge completion" {
					run.HeadSHA, want = testMerge, "observed"
				}
				f.opts.Event.WorkflowRun.WorkflowRun = run
			}
			reports, err := Observe(t.Context(), f.client, f.opts)
			if err != nil {
				t.Fatal(err)
			}
			if want == "" && len(reports) != 0 || want != "" && (len(reports) != 1 || reports[0].Disposition != want) {
				t.Fatalf("observation = %+v, want %q", reports, want)
			}
			if name == "test merge completion" && reports[0].CI.TestMergeSHA != testMerge {
				t.Fatal("observation did not verify the test merge SHA", reports[0].CI)
			}
			f.mu.Lock()
			defer f.mu.Unlock()
			if want == "" && f.checkReads != 0 {
				t.Fatal("observer queried or modified a pull request without current authorization")
			}
		})
	}
}
