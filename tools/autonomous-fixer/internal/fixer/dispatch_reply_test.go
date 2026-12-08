package fixer

import (
	"encoding/json"
	"fmt"
	"strconv"
	"strings"
	"testing"
)

func TestDispatchRepliesKeepTheirWorkerOnReplay(t *testing.T) {
	api := testGitHubServer(t)
	fix := actionComment(api, actionConfig(t, api), 10, "alice", "/agent fix")
	actionCall(t, "control", fix)
	first := checkDispatchReply(t, api, fix, "/actions/runs/500/attempts/1")

	activeRetry := actionComment(api, fix, 11, "bob", "/agent retry")
	actionCall(t, "control", activeRetry)
	active := checkDispatchReply(t, api, activeRetry, "already active", "/actions/runs/500/attempts/1")

	activeFix := actionComment(api, fix, 12, "alice", "/agent fix")
	actionCall(t, "control", activeFix)
	checkDispatchReply(t, api, activeFix, "already active", "/actions/runs/500/attempts/1")

	actionCall(t, "control", actionComment(api, fix, 13, "alice", "/agent stop"))
	completion := fix
	completion.EventName = "workflow_run"
	completion.Payload.WorkflowRun = api.Runs[0]
	actionCall(t, "control", completion)
	actionCall(t, "control", activeRetry)
	if got := checkDispatchReply(t, api, activeRetry, "/actions/runs/500/attempts/1"); got != active || len(api.Runs) != 1 {
		t.Fatalf("replayed active retry: reply = %+v, runs = %d, want unchanged reply %+v and one run", got, len(api.Runs), active)
	}

	setCanonicalCommentTime(t, api, "2026-11-06T09:59:59Z")
	retry := actionComment(api, fix, 14, "bob", "/agent retry")
	actionCall(t, "control", retry)
	second := checkDispatchReply(t, api, retry, "/actions/runs/501/attempts/1")
	actionCall(t, "control", retry)
	actionCall(t, "control", fix)
	if got := checkDispatchReply(t, api, fix, "/actions/runs/500/attempts/1"); got != first {
		t.Errorf("replayed fix reply = %+v, want %+v", got, first)
	}
	if got := checkDispatchReply(t, api, retry, "/actions/runs/501/attempts/1"); got != second || len(api.Runs) != 2 {
		t.Errorf("replayed retry: reply = %+v, runs = %d, want unchanged reply %+v and two runs", got, len(api.Runs), second)
	}
}

func TestAdmissionUpdatesLateDispatchReply(t *testing.T) {
	api := testGitHubServer(t)
	api.DispatchWithoutID, api.DispatchReadMisses = true, 20
	cfg := actionComment(api, actionConfig(t, api), 10, "alice", "/agent fix")
	actionCall(t, "control", cfg)
	pending := checkDispatchReply(t, api, cfg, "Waiting for GitHub")

	state := actionReadState(t, api)
	execution := state.Executions[0]
	api.DispatchReadMisses = 0
	admit := cfg
	admit.EventName, admit.RunID, admit.RunAttempt = "workflow_dispatch", 500, 1
	admit.Inputs = map[string]string{
		"issue": "1", "execution": execution.ID, "generation": strconv.Itoa(execution.Generation),
		"contract_version": strconv.Itoa(execution.ContractVersion), "trusted_sha": execution.TrustedSHA,
	}
	if got := actionCall(t, "admit", admit).Outputs["admitted"]; got != "true" {
		t.Fatalf("admit output = %q, want true", got)
	}
	if got := checkDispatchReply(t, api, cfg, "/actions/runs/500/attempts/1"); got.ID != pending.ID || len(api.Runs) != 1 {
		t.Errorf("late dispatch: reply ID = %d, runs = %d, want ID %d and one run", got.ID, len(api.Runs), pending.ID)
	}
}

func TestDispatchReplyExplainsRejectedCommands(t *testing.T) {
	for _, test := range []struct {
		name, command, want string
		changeIssue         func(*Issue)
	}{
		{"retry without task", "/agent retry", "Task has not started.", func(*Issue) {}},
		{"fix without label", "/agent fix", "ready-for-agent", func(issue *Issue) { issue.Labels = nil }},
		{"fix on a closed issue", "/agent fix", "must be open", func(issue *Issue) { issue.State = "closed" }},
	} {
		t.Run(test.name, func(t *testing.T) {
			api := testGitHubServer(t)
			test.changeIssue(&api.Issue)
			cfg := actionComment(api, actionConfig(t, api), 10, "alice", test.command)
			if got := actionCall(t, "route", cfg).Outputs["process"]; got != "true" {
				t.Errorf("route output = %q, want true", got)
			}
			actionCall(t, "control", cfg)
			first := checkDispatchReply(t, api, cfg, test.want)
			api.Issue.Labels = []Label{{Name: "ready-for-agent"}}
			api.Issue.State = "open"
			actionCall(t, "control", cfg)
			if got := checkDispatchReply(t, api, cfg, test.want); got != first || len(api.Runs) != 0 {
				t.Errorf("replayed rejection: reply = %+v, runs = %d, want unchanged reply %+v and zero runs", got, len(api.Runs), first)
			}
		})
	}
}

func TestDispatchReplyDoesNotAcknowledgeUnauthorizedCommands(t *testing.T) {
	api := testGitHubServer(t)
	for id, command := range []string{"/agent fix", "/agent retry"} {
		cfg := actionComment(api, actionConfig(t, api), int64(10+id), "mallory", command)
		actionCall(t, "control", cfg)
	}
	if len(api.Comments) != 2 || len(api.Runs) != 0 {
		t.Errorf("unauthorized commands: comments = %d, runs = %d, want two source comments and zero runs", len(api.Comments), len(api.Runs))
	}
}

func TestLabelAssignmentDoesNotPostCommandReply(t *testing.T) {
	api := testGitHubServer(t)
	cfg := actionConfig(t, api)
	cfg.EventName = "issues"
	cfg.Payload.Issue = api.Issue
	cfg.Payload.Action = "labeled"
	cfg.Payload.Label = Label{Name: "ready-for-agent"}
	cfg.Payload.Sender = api.Issue.User
	api.Events = []json.RawMessage{json.RawMessage(`{"id":50,"event":"labeled","actor":{"id":12},"label":{"name":"ready-for-agent"},"created_at":"2026-11-06T10:00:00Z"}`)}
	actionCall(t, "control", cfg)
	actionCall(t, "control", cfg)
	if len(api.Comments) != 1 || len(api.Runs) != 1 {
		t.Errorf("label assignment: comments = %d, runs = %d, want one state comment and one worker", len(api.Comments), len(api.Runs))
	}
}

func TestDispatchReplyLinksControlRunWhenWorkerRunIsUnavailable(t *testing.T) {
	for _, test := range []struct {
		name, reason string
		configure    func(*testAPI)
	}{
		{"GitHub rejects the dispatch", "GitHub rejected the worker dispatch", func(api *testAPI) { api.DispatchRejectStatus = 403 }},
		{"GitHub loses the response", "The controller could not confirm the worker dispatch", func(api *testAPI) {
			api.FailDispatchResponse, api.DispatchReadMisses = true, 20
		}},
	} {
		t.Run(test.name, func(t *testing.T) {
			api := testGitHubServer(t)
			test.configure(api)
			cfg := actionComment(api, actionConfig(t, api), 10, "alice", "/agent fix")
			cfg.RunID, cfg.RunAttempt = 900, 2
			actionCall(t, "control", cfg)
			reply := checkDispatchReply(t, api, cfg, test.reason, "/actions/runs/900/attempts/2")
			if strings.Contains(reply.Body, "private diagnostic body") || strings.Contains(reply.Body, "View worker run") {
				t.Errorf("dispatch reply = %q, want no private diagnostic or worker link", reply.Body)
			}
			actionCall(t, "control", cfg)
			if got := checkDispatchReply(t, api, cfg, test.reason); got != reply {
				t.Errorf("replayed dispatch reply = %+v, want %+v", got, reply)
			}
		})
	}
}

func checkDispatchReply(t *testing.T, api *testAPI, cfg ActionConfig, want ...string) Comment {
	t.Helper()
	source := cfg.Payload.Comment
	target := fmt.Sprintf("#issuecomment-%d", source.ID)
	var replies []Comment
	for _, comment := range api.Comments {
		if comment.User == api.Bot && strings.Contains(comment.Body, target) {
			replies = append(replies, comment)
		}
	}
	if len(replies) != 1 {
		t.Fatalf("replies to %s = %+v, want exactly one reply", target, replies)
	}
	for _, part := range append(want, "@"+source.User.Login) {
		if !strings.Contains(replies[0].Body, part) {
			t.Errorf("reply to %s = %q, want it to contain %q", target, replies[0].Body, part)
		}
	}
	return replies[0]
}
