package fixer

import (
	"strings"
	"testing"
)

func setCanonicalCommentTime(t *testing.T, api *testAPI, updated string) {
	t.Helper()
	for i, comment := range api.Comments {
		if strings.Contains(comment.Body, stateMarker) {
			api.Comments[i].UpdatedAt = updated
			return
		}
	}
	t.Fatal("canonical state comment is missing")
}

func TestNumberedAnswerRemainsCurrentAfterAnotherQuestionIsAnswered(t *testing.T) {
	api := testGitHubServer(t)
	cfg, checkpoint := actionStart(t, api)
	cfg = actionComplete(api, cfg, checkpoint)
	actionCall(t, "control", cfg)
	state := actionReadState(t, api)
	question(state, "behavior", "decision-required", "Which behavior should the worker keep?", "An allowed user answers.", "decision")
	body, err := EncodeStateComment(state)
	if err != nil {
		t.Fatal(err)
	}
	for i, comment := range api.Comments {
		if strings.Contains(comment.Body, stateMarker) {
			api.Comments[i].Body = body
		}
	}
	setCanonicalCommentTime(t, api, "2026-11-06T09:59:59Z")
	first := actionComment(api, cfg, 41, "alice", "/agent answer 1 Continue working.")
	second := actionComment(api, cfg, 42, "bob", "/agent answer 2 Keep the old behavior.")
	actionCall(t, "control", first)
	setCanonicalCommentTime(t, api, "2026-11-06T10:00:01Z")

	actionCall(t, "control", second)

	if got := actionReadState(t, api).Decisions[1].Answer; got == nil || got.Text != "Keep the old behavior." {
		t.Fatalf("question 2 answer = %+v, want Keep the old behavior.", got)
	}
}

func TestNumberedAnswerPostedBeforeQuestionCannotCloseIt(t *testing.T) {
	api := testGitHubServer(t)
	cfg, checkpoint := actionStart(t, api)
	answer := actionComment(api, cfg, 41, "alice", "/agent answer 1 Continue working.")
	actionCall(t, "control", actionComplete(api, cfg, checkpoint))
	setCanonicalCommentTime(t, api, "2026-11-06T10:00:01Z")

	actionCall(t, "control", answer)

	if got := actionReadState(t, api).Decisions[0].Status; got != "open" {
		t.Fatalf("question 1 status = %s, want open", got)
	}
}

func stopActionTask(t *testing.T, api *testAPI, cfg ActionConfig) ActionConfig {
	t.Helper()
	actionCall(t, "control", actionComment(api, cfg, 40, "alice", "/agent stop"))
	cfg.EventName = "workflow_run"
	cfg.Payload.WorkflowRun = api.Runs[0]
	actionCall(t, "control", cfg)
	return cfg
}

func TestRetryPostedWhileWorkingCannotRestartAStoppedTask(t *testing.T) {
	api := testGitHubServer(t)
	cfg, _ := actionStart(t, api)
	retry := actionComment(api, cfg, 41, "bob", "/agent retry")
	stopActionTask(t, api, cfg)
	setCanonicalCommentTime(t, api, "2026-11-06T10:00:01Z")

	got := actionCall(t, "control", retry).Result

	if got.Disposition != "ignored" || len(api.Runs) != 1 {
		t.Fatalf("retry posted before stop = %s, %d runs, want ignored and 1 run", got.Disposition, len(api.Runs))
	}
}

func TestRejectedRetryCannotStartWorkAfterRestoringReadyLabelWithoutAReply(t *testing.T) {
	api := testGitHubServer(t)
	cfg, _ := actionStart(t, api)
	cfg = stopActionTask(t, api, cfg)
	setCanonicalCommentTime(t, api, "2026-11-06T09:59:59Z")
	api.Issue.Labels = []Label{}
	retry := actionComment(api, cfg, 41, "bob", "/agent retry")
	got := actionCall(t, "control", retry).Result
	if got.Disposition != "ignored" {
		t.Fatalf("retry without label = %s, want ignored", got.Disposition)
	}
	for i, comment := range api.Comments {
		if strings.Contains(comment.Body, "<!-- qip-agent-retry:v1 41 -->") {
			api.Comments = append(api.Comments[:i], api.Comments[i+1:]...)
			break
		}
	}
	api.Issue.Labels = []Label{{Name: "ready-for-agent"}}

	got = actionCall(t, "control", retry).Result

	if got.Disposition != "ignored" || len(api.Runs) != 1 {
		t.Fatalf("redelivery after label restored = %s, %d runs, want ignored and 1 run", got.Disposition, len(api.Runs))
	}
}

func TestNewRetryStillAppliesToTheSameStoppedTaskAfterARejectedRetry(t *testing.T) {
	api := testGitHubServer(t)
	cfg, _ := actionStart(t, api)
	stale := actionComment(api, cfg, 41, "alice", "/agent retry")
	stale.Payload.Comment.CreatedAt = "2026-11-06T09:59:58Z"
	stale.Payload.Comment.UpdatedAt = stale.Payload.Comment.CreatedAt
	api.Comments[len(api.Comments)-1] = stale.Payload.Comment
	cfg = stopActionTask(t, api, cfg)
	setCanonicalCommentTime(t, api, "2026-11-06T09:59:59Z")
	retry := actionComment(api, cfg, 42, "bob", "/agent retry")
	actionCall(t, "control", stale)
	setCanonicalCommentTime(t, api, "2026-11-06T10:00:01Z")

	got := actionCall(t, "control", retry).Result

	if got.Disposition != "accepted" || len(api.Runs) != 2 {
		t.Fatalf("new retry after stale retry rejected = %s, %d runs, want accepted and 2 runs", got.Disposition, len(api.Runs))
	}
}

func TestRetryBeforeEditCannotReplaceFinishedWorker(t *testing.T) {
	api := testGitHubServer(t)
	edit, _ := editBeforeAdmission(t, api)
	retry := actionComment(api, edit, 11, "bob", "/agent retry")
	actionCall(t, "control", edit)
	setCanonicalCommentTime(t, api, "2026-11-06T10:01:01Z")

	got := actionCall(t, "control", retry).Result

	if got.Disposition != "ignored" || len(api.Runs) != 1 {
		t.Fatalf("retry before edit = %s, %d runs, want ignored and 1 run", got.Disposition, len(api.Runs))
	}
}
