package fixer

import (
	"strings"
	"testing"
)

func TestDecodeGitHubCommands(t *testing.T) {
	user := GitHubUser{ID: 12, Login: "human-user", Type: "User"}
	payload := GitHubPayload{Repository: Repository{FullName: "o/r"}, Issue: Issue{ID: 1, Number: 4, Labels: []Label{{Name: "ready-for-agent"}}}, Comment: Comment{ID: 5, User: user, Body: "/agent answer question/one 2 3 accepted"}, Sender: user, Action: "created"}
	event := DecodeGitHubEvent("issue_comment", payload, "o/r", nil, 0)
	if event == nil || event.QuestionVersion != 2 || event.ContractVersion != 3 || event.QuestionID != "question/one" {
		t.Fatalf("wrong event: %+v", event)
	}
	for _, body := range []string{"/agent fix\n/agent stop", "/agent fix later", " /agent fix", "/agent answer q 1 yes", "/agent answer q 1 2 ", "/agent answer q 1 2\r\n \n", "/agent answer q 1\n2 text"} {
		payload.Comment.Body = body
		if DecodeGitHubEvent("issue_comment", payload, "o/r", nil, 0) != nil {
			t.Errorf("accepted %q", body)
		}
	}
	for _, separator := range []string{" ", "\n", " \r\n"} {
		const answer = "Support both engines.\n\nKeep secured variables."
		payload.Comment.Body = "/agent answer question/one 2 3" + separator + answer
		got := DecodeGitHubEvent("issue_comment", payload, "o/r", nil, 0)
		if got == nil || got.Type != "answer" || got.Answer != answer {
			t.Errorf("answer after %q: got %+v", separator, got)
		}
	}
	for _, body := range []string{"/agent fix", "/agent fix\n", "/agent fix \r\n", "/agent fix\t"} {
		payload.Comment.Body = body
		if got := DecodeGitHubEvent("issue_comment", payload, "o/r", nil, 0); got == nil || got.Type != "fix" {
			t.Errorf("expected fix for %q, got %+v", body, got)
		}
	}
	payload.Comment.Body = "/agent fix"
	payload.Sender.ID++
	if DecodeGitHubEvent("issue_comment", payload, "o/r", nil, 0) != nil {
		t.Fatal("accepted mismatched sender")
	}
}
func TestAnswerTextWithNumbers(t *testing.T) {
	user := GitHubUser{ID: 8, Login: "alice", Type: "User"}
	s := &State{TaskID: "qip-42", Decisions: []Decision{{ID: "qip-42/execution/1/checkpoint/1", Status: "open", Version: 1, ContractVersion: 1}}}
	for _, tc := range []struct{ body, want string }{
		{"/agent answer Use 1 2 and 3", "Use 1 2 and 3"},
		{"/agent answer  \r\n2 engines should be supported.", "2 engines should be supported."},
		{"/agent answer 1\nUse both.", "Use both."},
		{"/agent answer qip-42/execution/1/checkpoint/1 1 1 Keep 2 engines.", "Keep 2 engines."},
	} {
		p := GitHubPayload{Action: "created", Repository: Repository{FullName: "o/r"}, Issue: Issue{Number: 42}, Sender: user, Comment: Comment{ID: 2, User: user, Body: tc.body}}
		e := DecodeGitHubEvent("issue_comment", p, "o/r", s, 0)
		if e == nil || e.QuestionID != s.Decisions[0].ID || e.Answer != tc.want {
			t.Errorf("%q: got %+v", tc.body, e)
		}
	}
}

func TestWorkerRunBinding(t *testing.T) {
	name := WorkRunName(3, "exec/one", 2, 4)
	identity, err := ParseWorkRunName(name)
	if err != nil || identity.IssueNumber != 3 || identity.Generation != 2 {
		t.Fatal(identity, err)
	}
	expected := WorkerRunExpected{Repository: "o/r", WorkflowID: 9, TrustedSHA: strings.Repeat("a", 40), DefaultBranch: "main", RunName: name}
	run := WorkflowRun{ID: 7, RunAttempt: 1, WorkflowID: 9, HeadRepository: Repository{FullName: "o/r"}, Event: "workflow_dispatch", Path: ".github/workflows/agent-work.yaml", HeadSHA: expected.TrustedSHA, HeadBranch: "main", DisplayTitle: name}
	if !MatchWorkerRun(run, expected) {
		t.Fatal("rejected matching run")
	}
	run.RunAttempt = 2
	if MatchWorkerRun(run, expected) {
		t.Fatal("accepted rerun")
	}
	if _, err := ParseWorkRunName(name + "\n"); err == nil {
		t.Fatal("accepted newline")
	}
}

func TestRevisionRunIdentityRequiresItsWorkflowPath(t *testing.T) {
	for _, tt := range []struct {
		name, path, title, event string
		want                     RevisionRunIdentity
	}{
		{"manual via control", "agent-control.yaml", "qip-agent-revise|4|13", "issue_comment", RevisionRunIdentity{PullNumber: 4, RequestID: 13}},
		{"legacy manual", "agent-work.yaml@main", "qip-agent-revise|4|13", "issue_comment", RevisionRunIdentity{PullNumber: 4, RequestID: 13}},
		{"automatic", "agent-work.yaml@refs/heads/main", "qip-agent-auto-revise|4|13", "workflow_dispatch", RevisionRunIdentity{PullNumber: 4, RequestID: 13, Automatic: true}},
		{"automatic via control", "agent-control.yaml", "qip-agent-auto-revise|4|13", "workflow_dispatch", RevisionRunIdentity{}},
		{"retargeted control", "agent-control.yaml@refs/heads/other", "qip-agent-revise|4|13", "issue_comment", RevisionRunIdentity{}},
		{"foreign workflow", "build.yaml", "qip-agent-revise|4|13", "issue_comment", RevisionRunIdentity{}},
	} {
		t.Run(tt.name, func(t *testing.T) {
			run := WorkflowRun{Path: ".github/workflows/" + tt.path, DisplayTitle: tt.title, Event: tt.event, HeadBranch: "main"}
			got, err := run.RevisionIdentity()
			if tt.want == (RevisionRunIdentity{}) {
				if err == nil {
					t.Fatalf("RevisionIdentity() accepted %q: %+v", run.Path, got)
				}
				return
			}
			if err != nil || got != tt.want {
				t.Fatalf("RevisionIdentity() = %+v, %v, want %+v", got, err, tt.want)
			}
		})
	}
}
