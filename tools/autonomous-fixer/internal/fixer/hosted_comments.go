package fixer

import (
	"context"
	"encoding/json"
	"fmt"
	"regexp"
	"strings"
	"unicode/utf8"

	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/agentsignature"
)

// Keep headings, lists, bold labels and inline code in the author's report.
// Other markup, including HTML and controller markers, stays literal.
var reportPrefix = regexp.MustCompile(`^(#{1,6} |[-*] |[0-9]{1,9}\. )`)
var reportInline = regexp.MustCompile("`[^`<>\n]+`|\\*\\*[^*\n]+\\*\\*")

func formatHostedReport(text string) string {
	lines := strings.Split(text, "\n")
	for i, line := range lines {
		prefix := reportPrefix.FindString(line)
		line = strings.TrimPrefix(line, prefix)
		var out strings.Builder
		out.WriteString(prefix)
		start := 0
		for _, span := range reportInline.FindAllStringIndex(line, -1) {
			out.WriteString(escapeComment(line[start:span[0]]))
			token := line[span[0]:span[1]]
			if token[0] == '`' {
				out.WriteString(token)
			} else {
				out.WriteString("**" + escapeComment(token[2:len(token)-2]) + "**")
			}
			start = span[1]
		}
		out.WriteString(escapeComment(line[start:]))
		lines[i] = out.String()
	}
	return strings.Join(lines, "\n")
}

func operatorQuestion(report string) (question, details string) {
	lines := strings.Split(report, "\n")
	for i, line := range lines {
		for _, label := range []string{"Question: ", "**Question:** "} {
			if text, ok := strings.CutPrefix(line, label); ok && strings.TrimSpace(text) != "" {
				return text, strings.TrimSpace(strings.Join(append(lines[:i], lines[i+1:]...), "\n"))
			}
		}
	}
	return "", report
}

func (a *GitHubAdapter) hostedReportBody(effect Effect) (body, marker string, err error) {
	for i, decision := range a.state.Decisions {
		if decision.ID != effect.Payload.DecisionID || decision.HostedResult == nil {
			continue
		}
		report := decision.HostedResult
		marker = fmt.Sprintf("<!-- qip-agent-result:v1 %d %d %d -->", a.Task.IssueNumber, report.Run.RunID, report.Run.RunAttempt)
		answer := "Answer with `" + answerCommand(a.state, i) + "`. Your answer can start on the next line."
		lines := []string{"## Agent needs input", ""}
		question, details := operatorQuestion(decision.Question)
		if question != "" {
			lines = append(lines, formatHostedReport(question), "", answer)
			if details != "" {
				lines = append(lines, "", formatHostedReport(details))
			}
		} else {
			lines = append(lines, formatHostedReport(decision.Question), "", answer)
		}
		lines = append(lines, "", fmt.Sprintf("[Worker run %d, attempt %d](https://github.com/%s/actions/runs/%d/attempts/%d)", report.Run.RunID, report.Run.RunAttempt, a.Task.Repository, report.Run.RunID, report.Run.RunAttempt), "", marker)
		body = report.Signature.Append(strings.Join(lines, "\n"))
		if utf8.RuneCountInString(body) > 65536 {
			return "", "", fmt.Errorf("hosted result exceeds the GitHub comment limit")
		}
		return body, marker, nil
	}
	return "", "", fmt.Errorf("the hosted report has no recorded decision")
}

func (a *GitHubAdapter) findAgentComment(ctx context.Context, receipt *EffectResult, marker string) (*Comment, error) {
	items, err := a.Client.List(ctx, fmt.Sprintf("/issues/%d/comments", a.Task.IssueNumber), "")
	if err != nil {
		return nil, err
	}
	var found *Comment
	for _, item := range items {
		var comment Comment
		if err := json.Unmarshal(item, &comment); err != nil {
			return nil, err
		}
		if !a.Store.authors.Contains(comment.User) || !strings.Contains("\n"+comment.Body+"\n", "\n"+marker+"\n") {
			continue
		}
		if found != nil || comment.ID <= 0 || (receipt != nil && receipt.CommentID != comment.ID) {
			return nil, fmt.Errorf("agent comment identity is ambiguous")
		}
		found = &comment
	}
	return found, nil
}

func (a *GitHubAdapter) postHostedReport(ctx context.Context, effect Effect) error {
	body, marker, err := a.hostedReportBody(effect)
	if err != nil {
		return err
	}
	comment, err := a.findAgentComment(ctx, effect.Result, marker)
	if err != nil || comment != nil {
		return err
	}
	return a.Client.CreateIssueComment(ctx, a.Task.IssueNumber, a.Store.authors.Writer(), body, nil)
}

func (a *GitHubAdapter) observeHostedReport(ctx context.Context, effect Effect) (Observation, error) {
	unknown := Observation{Status: "unknown"}
	body, marker, err := a.hostedReportBody(effect)
	if err != nil {
		return unknown, err
	}
	comment, err := a.findAgentComment(ctx, effect.Result, marker)
	if err != nil || comment == nil {
		return unknown, err
	}
	footer := body[strings.LastIndexByte(body, '\n')+1:]
	signed := agentsignature.Strip(comment.Body) + "\n\n" + footer
	if comment.Body != signed {
		updateErr := a.Client.UpdateIssueComment(ctx, comment.ID, comment.User, signed)
		receipt := effect
		receipt.Result = &EffectResult{CommentID: comment.ID}
		comment, err = a.findAgentComment(ctx, receipt.Result, marker)
		if err != nil {
			return unknown, err
		}
		if comment == nil || comment.Body != signed {
			return unknown, updateErr
		}
	}
	return Observation{Status: "found", Result: &EffectResult{CommentID: comment.ID}}, nil
}

func (a *GitHubAdapter) repairHostedReport(ctx context.Context, run RunIdentity) error {
	for _, effect := range a.state.Effects {
		if effect.Kind != "report-hosted" || effect.Status != "confirmed" {
			continue
		}
		execution, err := a.execution(effect.ExecutionID)
		if err != nil {
			return err
		}
		if execution.Run != nil && *execution.Run == run {
			observed, err := a.observeHostedReport(ctx, effect)
			if err != nil {
				return err
			}
			if observed.Status != "found" {
				return fmt.Errorf("could not confirm the recorded hosted result comment")
			}
			return nil
		}
	}
	return nil
}

func (a *GitHubAdapter) replyToStatus(ctx context.Context, event Event, state *State) error {
	marker := fmt.Sprintf("<!-- qip-agent-status:v1 %d -->", event.Source.ID)
	existing, err := a.findAgentComment(ctx, nil, marker)
	if err != nil || existing != nil {
		return err
	}
	status := "The agent has not started work on this issue."
	if state != nil {
		status = fmt.Sprintf("The current phase is **%s**.", state.Phase)
		if n := len(state.Executions); n > 0 {
			if run := state.executionRun(state.Executions[n-1]); run != nil {
				status += fmt.Sprintf(" [View worker run](https://github.com/%s/actions/runs/%d/attempts/%d).", state.Repository, run.RunID, run.RunAttempt)
			}
		}
		if pr := state.HostedPublication; pr != nil {
			status += fmt.Sprintf(" Pull request #%d.", pr.Number)
		}
	}
	body := fmt.Sprintf("@%s, in reply to [your status request](#issuecomment-%d): %s\n\n%s", event.Actor, event.Source.ID, status, marker)
	return a.Client.CreateIssueComment(ctx, a.Task.IssueNumber, a.Store.authors.Writer(), body, nil)
}

func (a *GitHubAdapter) replyToAnswer(ctx context.Context, event Event, result Result) error {
	marker := fmt.Sprintf("<!-- qip-agent-answer:v1 %d -->", event.Source.ID)
	if existing, err := a.findAgentComment(ctx, nil, marker); err != nil || existing != nil {
		return err
	}
	message := answerReply(event, result)
	body := fmt.Sprintf("@%s, in reply to [your answer](#issuecomment-%d): %s\n\n%s", event.Actor, event.Source.ID, message, marker)
	return a.Client.CreateIssueComment(ctx, a.Task.IssueNumber, a.Store.authors.Writer(), body, nil)
}

func answerReply(event Event, result Result) string {
	for i, d := range result.State.Decisions {
		if d.Answer != nil && d.Answer.Source == EventKey(event) {
			return fmt.Sprintf("Answer recorded for question %d: %s", i+1, questionPreview(d))
		}
	}
	open := openQuestions(result.State)
	if len(open) == 0 {
		return "There are no open questions. Your answer did not start another run."
	}
	message := result.Reason
	if event.shortAnswer && event.Reason != "" {
		message = event.Reason
	} else if event.QuestionID == "" && len(open) > 1 {
		message = "Please choose which question to answer."
	}
	for _, i := range open {
		message += fmt.Sprintf("\n\nQuestion %d: %s\n\nReply with `%s`.", i+1, questionPreview(result.State.Decisions[i]), answerCommand(result.State, i))
	}
	return message
}
