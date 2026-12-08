package fixer

import (
	"strings"
	"testing"
)

func TestShortAnswersKeepQuestionNumbers(t *testing.T) {
	s := &State{TaskID: "qip-42", Decisions: []Decision{
		{ID: "old", Status: "answered"},
		{ID: "engines", Status: "open", Version: 2, ContractVersion: 3},
		{ID: "paths", Status: "open", Version: 1, ContractVersion: 3},
	}}
	for _, tc := range []struct{ body, id, answer string }{
		{"/agent answer both", "", "both"},
		{"/agent answer 2 both", "engines", "both"},
		{"/agent answer 3\nKeep paths private.", "paths", "Keep paths private."},
		{"/agent answer 1 too late", "old", "too late"},
		{"/agent answer 4 unknown", "", "unknown"},
	} {
		e := bindShortAnswer(&Event{}, tc.body, s)
		if e == nil || e.QuestionID != tc.id || e.Answer != tc.answer {
			t.Errorf("%q: got %+v", tc.body, e)
		}
	}
	s.Decisions[1].Status = "answered"
	e := bindShortAnswer(&Event{}, "/agent answer\n2 engines should support this.", s)
	if e.QuestionID != "paths" || e.QuestionVersion != 1 || e.ContractVersion != 3 || e.Answer != "2 engines should support this." {
		t.Fatalf("single open question: %+v", e)
	}
}

func TestShortAnswerMustFollowTheDisplayedState(t *testing.T) {
	const displayed = "2026-12-08T12:00:01Z"
	for _, tc := range []struct {
		posted   string
		accepted bool
	}{
		{"2026-12-08T12:00:00Z", false}, {displayed, false}, {"", false}, {"2026-12-08T12:00:02Z", true},
	} {
		if got := answerAfterState(tc.posted, displayed); got != tc.accepted {
			t.Errorf("posted %q against %q: accepted=%t", tc.posted, displayed, got)
		}
	}
}

func TestDelayedShortAnswerCannotCloseTheNextQuestion(t *testing.T) {
	api := testGitHubServer(t)
	cfg, checkpoint := actionStart(t, api)
	cfg = actionComplete(api, cfg, checkpoint)
	actionCall(t, "control", cfg)
	const shown = "2026-11-06T09:59:59Z"
	for i, c := range api.Comments {
		if c.User.ID == api.Bot.ID {
			api.Comments[i].UpdatedAt = shown
		}
	}
	first := actionComment(api, cfg, 41, "alice", "/agent answer\nSupport both engines.")
	late := actionComment(api, cfg, 42, "bob", "/agent answer Permit the old behavior.")
	actionCall(t, "control", first)
	s := actionReadState(t, api)
	if s.Decisions[0].Answer == nil || s.Decisions[0].Answer.Text != "Support both engines." {
		t.Fatal("first answer was not recorded")
	}
	question(s, "security", "decision-required", "May the path be visible?", "A maintainer decides.", "decision")
	body, err := EncodeStateComment(s)
	if err != nil {
		t.Fatal(err)
	}
	for i, c := range api.Comments {
		if strings.Contains(c.Body, stateMarker) {
			api.Comments[i].Body = body
			api.Comments[i].UpdatedAt = "2026-11-06T10:00:01Z"
		}
	}
	actionCall(t, "control", late)
	actionCall(t, "control", late)
	state := actionReadState(t, api)
	if state.Decisions[1].Status != "open" || len(state.Executions) != len(s.Executions) {
		t.Fatal("old answer closed the new question or scheduled more work")
	}
	count := 0
	for _, c := range api.Comments {
		if strings.Contains(c.Body, "<!-- qip-agent-answer:v1 42 -->") && strings.Contains(c.Body, "May the path be visible") {
			count++
		}
	}
	if count != 1 {
		t.Fatalf("got %d replies showing the current question, want 1", count)
	}
}
