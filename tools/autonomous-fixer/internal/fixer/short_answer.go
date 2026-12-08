package fixer

import (
	"fmt"
	"regexp"
	"strconv"
	"strings"
	"time"
)

var shortAnswer = regexp.MustCompile(`(?s)^/agent answer([ \t]*\r?\n|[ \t]+)(.+)$`)
var numberedAnswer = regexp.MustCompile(`(?s)^([1-9][0-9]*)[ \t\r\n]+(.+)$`)

var taskQuestionID = regexp.MustCompile(`^qip-[1-9][0-9]*/`)

func versionedQuestionID(s *State, id string) bool {
	if strings.HasPrefix(id, s.TaskID+"/") || taskQuestionID.MatchString(id) {
		return true
	}
	for _, d := range s.Decisions {
		if d.ID == id {
			return true
		}
	}
	return false
}

func (d Decision) workerBlocked() bool {
	return strings.Contains(d.ID, "/checkpoint/") && (d.Reason == "verification-blocked" || d.Reason == "environment-blocked")
}

const retryWorker = "After resolving the blocker, use `/agent retry` to start another run."

func openAnswerableQuestions(state *State) []int {
	var answerable []int
	for _, i := range openQuestions(state) {
		if !state.Decisions[i].workerBlocked() {
			answerable = append(answerable, i)
		}
	}
	return answerable
}

func bindShortAnswer(event *Event, body string, state *State) *Event {
	match := shortAnswer.FindStringSubmatch(body)
	if state == nil || match == nil {
		return nil
	}
	text := strings.TrimSpace(match[2])
	if text == "" || strings.HasPrefix(text, state.TaskID+"/") {
		return nil
	}
	event.Type, event.Answer = "answer", text
	idx := -1
	if numbered := numberedAnswer.FindStringSubmatch(text); numbered != nil && !strings.Contains(match[1], "\n") {
		event.numberedAnswer = true
		n, err := strconv.Atoi(numbered[1])
		if err == nil && n <= len(state.Decisions) && !state.Decisions[n-1].workerBlocked() {
			idx = n - 1
		}
		event.Answer = strings.TrimSpace(numbered[2])
	} else if open := openAnswerableQuestions(state); len(open) == 1 {
		idx = open[0]
	}
	if idx >= 0 {
		d := state.Decisions[idx]
		event.QuestionID, event.QuestionVersion, event.ContractVersion = d.ID, d.Version, d.ContractVersion
	}
	event.shortAnswer = true
	return event
}

func answerCommand(state *State, index int) string {
	if len(openAnswerableQuestions(state)) > 1 {
		return fmt.Sprintf("/agent answer %d <answer>", index+1)
	}
	return "/agent answer <answer>"
}

func commentAfterState(comment, updated string) bool {
	answer, err := time.Parse(time.RFC3339Nano, comment)
	state, stateErr := time.Parse(time.RFC3339Nano, updated)
	return err == nil && stateErr == nil && answer.After(state)
}

func questionPreview(q Decision) string {
	text, _ := operatorQuestion(q.Question)
	if text == "" {
		text, _, _ = strings.Cut(q.Question, "\n")
	}
	r := []rune(text)
	if len(r) > 250 {
		text = string(r[:250]) + "…"
	}
	return formatHostedReport(text)
}
