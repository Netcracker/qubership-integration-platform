package fixer

import (
	"context"
	"encoding/json"
	"fmt"
	"os"
	"reflect"
	"strings"
	"testing"
)

func TestHostedReconcilesCompletedRunOnceWithHumanDispatch(t *testing.T) {
	api := testGitHubServer(t)
	cfg, checkpoint := actionStartHosted(t, api)
	sealed, _ := sealFixture(t, *checkpoint, "author-reported-fixed", "Fixed and tested the change.\nOutcome: fixed")
	callback := actionHostedComplete(api, cfg, sealed)
	cfg = callback
	cfg.EventName = "workflow_dispatch"
	cfg.Actor, cfg.TriggeringActor = "bob", "bob"
	cfg.Payload.WorkflowRun = WorkflowRun{}
	cfg.Inputs = map[string]string{"issue": "1", "operation": "reconcile-run", "worker_run": "500", "worker_attempt": "1"}
	if route := actionCall(t, "route", cfg); route.Outputs["download"] != "true" || route.Outputs["artifact_id"] != "800" {
		t.Fatal("manual reconciliation did not route the registered artifact", route)
	}
	result := actionCall(t, "control", cfg)
	if result.Result.State.Phase != "awaiting-publication" || result.Outputs["automatic_publish"] == "true" {
		t.Fatal("manual reconciliation must recover the candidate for manual publication", result)
	}
	actionCall(t, "control", callback)
	actionCall(t, "control", cfg)
	state := actionReadState(t, api)
	if state.Revision != result.Result.State.Revision || len(api.Runs) != 1 {
		t.Fatal("duplicate observer changed canonical state or restarted work", state)
	}
	manual := cfg
	manual.Inputs = map[string]string{"issue": "1", "candidate_run": "500", "candidate_attempt": "1"}
	if publish := actionCall(t, "publish", manual); publish.Outputs["process"] != "true" {
		t.Fatal("manual recovery did not allow publication", publish)
	}
}

func TestHostedReconciliationAuthenticatesWorkerAndOperator(t *testing.T) {
	api := testGitHubServer(t)
	cfg, checkpoint := actionStartHosted(t, api)
	sealed, _ := sealFixture(t, *checkpoint, "author-reported-fixed", "Fixed and tested the change.\nOutcome: fixed")
	cfg = actionHostedComplete(api, cfg, sealed)
	cfg.EventName = "workflow_dispatch"
	cfg.Payload.WorkflowRun = WorkflowRun{}
	cfg.Inputs = map[string]string{"issue": "1", "operation": "reconcile-run", "worker_run": "500", "worker_attempt": "1", "candidate_run": "500", "candidate_attempt": "1"}
	cfg.Actor, cfg.TriggeringActor = "mallory", "mallory"
	ctx := context.Background()
	if _, err := RunAction(ctx, "route", cfg); err == nil {
		t.Fatal("an unauthorized user could reconcile a worker")
	}
	cfg.Actor, cfg.TriggeringActor = api.Bot.Login, api.Bot.Login
	cfg.Payload.Sender = api.Bot
	cfg.Payload.Sender.ID++
	if _, err := RunAction(ctx, "route", cfg); err == nil {
		t.Fatal("an unverified bot could reconcile a worker")
	}
	cfg.Payload.Sender = api.Bot
	cfg.Inputs["worker_attempt"] = "2"
	if _, err := RunAction(ctx, "route", cfg); err == nil {
		t.Fatal("the notifier could reconcile a different run attempt")
	}
	cfg.Inputs["worker_attempt"] = "1"
	api.CompletionReadMisses = 1
	api.Variables["AGENT_AUTO_PUBLISH"] = "true"
	if result := actionCall(t, "control", cfg); result.Outputs["automatic_publish"] != "true" || result.Result.State.Phase != "awaiting-publication" {
		t.Fatal("the validated notification did not record the candidate", result)
	}
	if publish := actionCall(t, "publish", cfg); publish.Outputs["process"] != "true" {
		t.Fatal("trusted completion notification did not authorize publication", publish)
	}
	api.Variables["AGENT_ALLOWED_ACTORS"] = "bob"
	if _, err := RunAction(ctx, "publish", cfg); err == nil {
		t.Fatal("the bot replaced the revoked initiating actor")
	}
}

func editBeforeAdmission(t *testing.T, api *testAPI) (ActionConfig, ActionConfig) {
	t.Helper()
	api.Variables["AGENT_MODE"] = "hosted"
	cfg := actionComment(api, actionConfig(t, api), 10, "alice", "/agent fix")
	cfg.Mode = "hosted"
	actionCall(t, "control", cfg)
	updated := "Move the fields from Parameters to Access Control."
	api.Issue.Body, api.Issue.UpdatedAt = &updated, "2026-11-06T10:01:00Z"
	worker := cfg
	worker.EventName, worker.RunID, worker.RunAttempt = "workflow_dispatch", 500, 1
	worker.Inputs = map[string]string{"issue": "1", "execution": "qip-1/execution/1", "generation": "1", "contract_version": "1", "trusted_sha": api.CurrentSHA, "mode": "hosted"}
	if got := actionCall(t, "admit", worker).Outputs["admitted"]; got != "false" {
		t.Fatalf("admission after edit = %q, want false", got)
	}
	api.Runs[0].Status, api.Runs[0].Conclusion = "completed", "success"
	notify := worker
	notify.Actor, notify.TriggeringActor, notify.Payload.Sender = api.Bot.Login, api.Bot.Login, api.Bot
	notify.Inputs = map[string]string{"issue": "1", "operation": "reconcile-run", "worker_run": "500", "worker_attempt": "1"}
	cfg.EventName, cfg.Payload.Action = "issues", "edited"
	cfg.Payload.Issue, cfg.Payload.Sender = api.Issue, api.Issue.User
	cfg.Payload.Changes = map[string]json.RawMessage{"body": json.RawMessage(`{}`)}
	return cfg, notify
}

func commandAfterEdit(t *testing.T, api *testAPI, edit ActionConfig, id int64, command string) ActionConfig {
	t.Helper()
	setCanonicalCommentTime(t, api, "2026-11-06T10:01:01Z")
	cfg := actionComment(api, edit, id, "bob", command)
	cfg.Payload.Comment.CreatedAt = "2026-11-06T10:01:02Z"
	cfg.Payload.Comment.UpdatedAt = cfg.Payload.Comment.CreatedAt
	api.Comments[len(api.Comments)-1] = cfg.Payload.Comment
	return cfg
}

func TestEditBeforeAdmissionDispatchesTheUpdatedIssueOnce(t *testing.T) {
	for _, order := range []string{"edit first", "completion first", "retry before delayed completion"} {
		t.Run(order, func(t *testing.T) {
			api := testGitHubServer(t)
			edit, notify := editBeforeAdmission(t, api)
			if got := actionCall(t, "route", notify).Outputs["download"]; got != "false" {
				t.Fatalf("unadmitted worker download = %q, want false", got)
			}
			if order == "completion first" {
				actionCall(t, "control", notify)
			}
			actionCall(t, "control", edit)
			if order == "retry before delayed completion" {
				retry := commandAfterEdit(t, api, edit, 11, "/agent retry")
				actionCall(t, "control", retry)
				actionCall(t, "control", retry)
				checkDispatchReply(t, api, retry, "/actions/runs/501/attempts/1")
				if len(api.Runs) != 2 {
					t.Fatalf("runs after retry = %d, want 2 before notification", len(api.Runs))
				}
			}
			actionCall(t, "control", notify)
			actionCall(t, "control", notify)
			if len(api.Runs) != 2 {
				t.Fatalf("runs after duplicate completion = %d, want 2", len(api.Runs))
			}
			_, checkpoint := actionHostedWorker(t, api, edit)
			if checkpoint.ContractVersion != 2 || checkpoint.Contract.RequirementsSHA256 != requirementsSHA256(api.Issue.Requirements()) {
				t.Errorf("worker contract = %+v, want the edited issue at version 2", checkpoint.Contract)
			}
		})
	}
}

func TestStopAfterEditPreventsRestartOnLateCompletion(t *testing.T) {
	api := testGitHubServer(t)
	edit, notify := editBeforeAdmission(t, api)
	actionCall(t, "control", edit)
	actionCall(t, "control", commandAfterEdit(t, api, edit, 11, "/agent stop"))
	if got := actionReadState(t, api).Desired; got != "stopped" {
		t.Fatalf("desired state before completion = %q, want stopped", got)
	}

	actionCall(t, "control", notify)
	if got := actionReadState(t, api).Phase; got != "stopped" || len(api.Runs) != 1 {
		t.Errorf("late completion left phase %q and %d runs, want stopped and only the original run", got, len(api.Runs))
	}
}

func TestRetryPreservesTheCurrentWorkerResult(t *testing.T) {
	api := testGitHubServer(t)
	cfg, checkpoint := actionStartHosted(t, api)
	sealed, _ := sealFixture(t, *checkpoint, "author-reported-fixed", "Fixed and tested the change.\nOutcome: fixed")
	done := actionHostedComplete(api, cfg, sealed)
	for i, command := range []string{"/agent retry", "/agent fix"} {
		request := actionComment(api, cfg, int64(11+i), "bob", command)
		actionCall(t, "control", request)
		checkDispatchReply(t, api, request, "finished", "/actions/runs/500/attempts/1")
	}
	result := actionCall(t, "control", done)
	if result.Result.State.Phase != "awaiting-publication" || len(api.Runs) != 1 {
		t.Errorf("phase = %s, runs = %d, want awaiting-publication and one run", result.Result.State.Phase, len(api.Runs))
	}
}

func TestRetryDoesNotReplaceAnUnverifiedWorker(t *testing.T) {
	api := testGitHubServer(t)
	edit, _ := editBeforeAdmission(t, api)
	actionCall(t, "control", edit)
	api.Runs[0].DisplayTitle = "Another issue"
	retry := commandAfterEdit(t, api, edit, 11, "/agent retry")
	actionCall(t, "control", retry)
	checkDispatchReply(t, api, retry, "could not verify")
	if len(api.Runs) != 1 {
		t.Errorf("runs after mismatched identity = %d, want 1", len(api.Runs))
	}
}

func TestRetryWaitsForTheEditedIssueWorkerToFinish(t *testing.T) {
	api := testGitHubServer(t)
	edit, _ := editBeforeAdmission(t, api)
	actionCall(t, "control", edit)
	api.Runs[0].Status, api.Runs[0].Conclusion = "in_progress", ""
	retry := commandAfterEdit(t, api, edit, 11, "/agent retry")
	actionCall(t, "control", retry)
	checkDispatchReply(t, api, retry, "already active", "/actions/runs/500/attempts/1")
	api.Runs[0].Status, api.Runs[0].Conclusion = "completed", "cancelled"
	actionCall(t, "control", retry)
	if len(api.Runs) != 1 {
		t.Fatalf("runs after replaying the rejected retry = %d, want 1", len(api.Runs))
	}
	fresh := commandAfterEdit(t, api, edit, 12, "/agent retry")
	actionCall(t, "control", fresh)
	checkDispatchReply(t, api, fresh, "/actions/runs/501/attempts/1")
	if got := actionReadState(t, api).Executions[0].Status; got != "cancelled" {
		t.Errorf("previous execution status = %q, want cancelled", got)
	}
}

func TestRetryCannotStartWorkForARevokedInitiator(t *testing.T) {
	api := testGitHubServer(t)
	edit, _ := editBeforeAdmission(t, api)
	actionCall(t, "control", edit)
	api.Variables["AGENT_ALLOWED_ACTORS"] = "bob"
	retry := commandAfterEdit(t, api, edit, 11, "/agent retry")
	actionCall(t, "control", retry)
	checkDispatchReply(t, api, retry, "finished")
	if len(api.Runs) != 1 {
		t.Errorf("runs after revoking the initiator = %d, want 1", len(api.Runs))
	}
}

func TestWorkerCompletionPublishesOneConsistentTaskState(t *testing.T) {
	for _, outcome := range []string{"author-reported-fixed", "needs-human"} {
		t.Run(outcome, func(t *testing.T) {
			api := testGitHubServer(t)
			cfg, checkpoint := actionStartHosted(t, api)
			sealed, _ := sealFixture(t, *checkpoint, outcome, "Which option should we use?")
			done := actionHostedComplete(api, cfg, sealed)
			path := ""
			for _, comment := range api.Comments {
				if strings.Contains(comment.Body, stateMarker) {
					path = fmt.Sprintf("/repos/%s/issues/comments/%d", api.Repository, comment.ID)
				}
			}
			before := api.count("PATCH", path)
			actionCall(t, "control", done)
			actionCall(t, "control", done)
			if writes := api.count("PATCH", path) - before; writes != 1 {
				t.Fatalf("task state writes after completion and replay = %d, want 1", writes)
			}
			state := actionReadState(t, api)
			if len(active(state)) != 0 || (outcome == "needs-human" && len(openQuestions(state)) != 1) ||
				(outcome == "author-reported-fixed" && state.HostedCandidate == nil) {
				t.Fatalf("completion left phase %q with %d active executions and %d questions", state.Phase, len(active(state)), len(openQuestions(state)))
			}
		})
	}
}

func TestCompletionRetainsAPreviouslyRecordedCandidate(t *testing.T) {
	api := testGitHubServer(t)
	cfg, checkpoint := actionStartHosted(t, api)
	sealed, _ := sealFixture(t, *checkpoint, "author-reported-fixed", "Checked.")
	done := actionHostedComplete(api, cfg, sealed)
	// The two-step controller saved these comments after hosted-candidate and before run-finished.
	data, err := os.ReadFile("testdata/hosted-candidate-before-completion.json")
	if err != nil {
		t.Fatal(err)
	}
	if err := json.Unmarshal(data, &api.Comments); err != nil {
		t.Fatal(err)
	}
	prior := actionReadState(t, api)
	if prior.HostedCandidate == nil || len(active(prior)) != 1 {
		t.Fatalf("saved candidate = %+v, active = %d, want a candidate and one active worker", prior.HostedCandidate, len(active(prior)))
	}
	actionCall(t, "control", done)
	actionCall(t, "control", done)
	state := actionReadState(t, api)
	if !reflect.DeepEqual(state.HostedCandidate, prior.HostedCandidate) {
		t.Fatalf("candidate after replay = %+v, want %+v", state.HostedCandidate, prior.HostedCandidate)
	}
	if state.Phase != "awaiting-publication" || len(active(state)) != 0 || len(openQuestions(state)) != 0 || len(api.Runs) != 1 {
		t.Fatalf("phase = %q, active = %d, questions = %d, runs = %d, want awaiting-publication, 0, 0, 1", state.Phase, len(active(state)), len(openQuestions(state)), len(api.Runs))
	}
}

func TestDeliveryAdviceFollowsIssueEditsAndCompletion(t *testing.T) {
	api := testGitHubServer(t)
	edit, notify := editBeforeAdmission(t, api)
	worker := RunIdentity{RunID: 500, RunAttempt: 1}
	check := func(want string) {
		t.Helper()
		got := WorkerDeliveryWarning(api.Repository, 1, worker, api.Comments, "")
		if want == "" && got != "" || !strings.Contains(got, want) {
			t.Fatalf("delivery warning = %q, want %q", got, want)
		}
	}
	check("reconcile-run")
	actionCall(t, "control", edit)
	check("/agent retry")
	actionCall(t, "control", notify)
	check("")
}

func TestDeliveryAdviceOnlyUsesTheCanonicalWorker(t *testing.T) {
	api := testGitHubServer(t)
	actionStartHosted(t, api)
	worker := RunIdentity{RunID: 500, RunAttempt: 1}
	check := func(run RunIdentity, want string) {
		t.Helper()
		got := WorkerDeliveryWarning(api.Repository, 1, run, api.Comments, "")
		if want == "" && got != "" || !strings.Contains(got, want) {
			t.Fatalf("delivery warning for %+v = %q, want %q", run, got, want)
		}
	}
	check(worker, "reconcile-run")
	check(RunIdentity{500, 2}, "")
	for _, comment := range api.Comments {
		if strings.Contains(comment.Body, stateMarker) {
			copy := comment
			copy.ID++
			copy.User = api.Issue.User
			api.Comments = append(api.Comments, copy)
			check(worker, "reconcile-run")
			api.Comments = append(api.Comments, comment)
			check(worker, "Could not verify")
			return
		}
	}
	t.Fatal("missing controller state")
}
