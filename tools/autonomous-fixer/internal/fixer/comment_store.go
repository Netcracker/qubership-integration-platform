package fixer

import (
	"context"
	"encoding/base64"
	"encoding/json"
	"fmt"
	"reflect"
	"regexp"
	"strings"
	"unicode/utf8"
)

const stateMarker = "<!-- qip-agent-state:"

func escapeComment(text string) string {
	var result strings.Builder
	for _, r := range text {
		switch r {
		case '&':
			result.WriteString("&amp;")
		case '<':
			result.WriteString("&lt;")
		case '>':
			result.WriteString("&gt;")
		case ':':
			result.WriteString("&#58;")
		default:
			if strings.ContainsRune("\\`*_{}[]()#+.!|~-", r) {
				result.WriteByte('\\')
			}
			result.WriteRune(r)
		}
	}
	return result.String()
}
func EncodeStateComment(state *State) (string, error) {
	if err := ValidateState(state); err != nil {
		return "", err
	}
	data, err := json.Marshal(state)
	if err != nil {
		return "", err
	}
	lines := []string{"## Agent task", "", "Phase: " + escapeComment(state.Phase), fmt.Sprintf("Revision: %d", state.Revision), "", "Commands: `/agent status`, `/agent stop`, `/agent resume`, `/agent retry`."}
	if candidate := state.HostedCandidate; candidate != nil && state.Phase == "awaiting-publication" {
		lines = append(lines, "", fmt.Sprintf("The author reported a fix. Review [worker run %d, attempt %d](https://github.com/%s/actions/runs/%d/attempts/%d) before publication.",
			candidate.Run.RunID, candidate.Run.RunAttempt, state.Repository, candidate.Run.RunID, candidate.Run.RunAttempt))
	} else if link := state.latestWorkerLink(); link != "" {
		lines = append(lines, "", strings.TrimSpace(link))
	}
	if publication := state.HostedPublication; publication != nil {
		lines = append(lines, "", fmt.Sprintf("Pull request #%d was published. It awaits checks and human review.", publication.Number))
	}
	for i, q := range state.Decisions {
		if q.Status != "open" {
			continue
		}
		question := escapeComment(q.Question)
		for _, effect := range state.Effects {
			if effect.Kind == "report-hosted" && effect.Payload.DecisionID == q.ID && effect.Result != nil {
				question = fmt.Sprintf("[Read the worker's request](#issuecomment-%d).", effect.Result.CommentID)
				break
			}
		}
		if q.workerBlocked() {
			lines = append(lines, "", "Worker blocked", question, "", retryWorker)
			continue
		}
		lines = append(lines, "", fmt.Sprintf("Question %d", i+1), question, "", "Resume condition: "+escapeComment(q.ResumeCondition), "", "Answer with `"+answerCommand(state, i)+"`.")
		if q.Kind == "no-change" {
			lines = append(lines, "Replace the answer placeholder with `confirm` to accept no change, or `continue` to request more work.")
		} else {
			lines = append(lines, "Replace the answer placeholder with your decision.")
		}
	}
	lines = append(lines, "", "<!-- qip-agent-state:v1 "+base64.StdEncoding.EncodeToString(data)+" -->")
	body := strings.Join(lines, "\n")
	if utf8.RuneCountInString(body) > 65536 {
		return "", fmt.Errorf("task state exceeds the GitHub comment limit")
	}
	return body, nil
}
func DecodeStateComment(body string) (*State, error) {
	matches := regexp.MustCompile(`<!-- qip-agent-state:v1 ([A-Za-z0-9+/]+={0,2}) -->`).FindAllStringSubmatch(body, -1)
	if len(matches) != 1 || strings.Count(body, stateMarker) != 1 {
		return nil, fmt.Errorf("invalid state marker")
	}
	encoded := matches[0][1]
	data, err := base64.StdEncoding.Strict().DecodeString(encoded)
	if err != nil || base64.StdEncoding.EncodeToString(data) != encoded || !utf8.Valid(data) {
		return nil, fmt.Errorf("invalid state encoding")
	}
	var state State
	if err = DecodeJSON(data, &state); err != nil {
		return nil, err
	}
	if err = ValidateState(&state); err != nil {
		return nil, err
	}
	return &state, nil
}

type taskBinding struct {
	repository string
	issue      int64
	taskID     string
}

type CommentStore struct {
	taskBinding
	client           *GitHubClient
	authors          EngineeringAuthors
	canonicalUpdated string
	canonicalID      int64
	canonicalAuthor  GitHubUser
	observed         *State
	read, unknown    bool
}

func NewEngineeringCommentStore(client *GitHubClient, repo string, issue int64, authors EngineeringAuthors, taskID string) *CommentStore {
	return &CommentStore{client: client, authors: authors, taskBinding: taskBinding{repo, issue, taskID}}
}
func (s taskBinding) matches(state *State) bool {
	return state != nil && state.Repository == s.repository && state.IssueNumber == s.issue && state.TaskID == s.taskID
}
func (s *CommentStore) inspect(ctx context.Context) (*State, error) {
	if s.client == nil || s.issue <= 0 || s.authors.Actions.ID <= 0 || s.taskID == "" {
		return nil, fmt.Errorf("invalid comment store identity")
	}
	items, err := s.client.List(ctx, fmt.Sprintf("/issues/%d/comments", s.issue), "")
	if err != nil {
		return nil, err
	}
	comments := make([]Comment, len(items))
	for i, item := range items {
		if err := json.Unmarshal(item, &comments[i]); err != nil {
			return nil, fmt.Errorf("invalid comment")
		}
	}
	comment, state, err := s.canonicalComment(comments, s.authors.Contains)
	if err != nil {
		return nil, err
	}
	if s.canonicalID != 0 && (comment.ID != s.canonicalID || comment.User != s.canonicalAuthor) {
		return nil, fmt.Errorf("canonical state comment changed")
	}
	s.canonicalUpdated, s.canonicalID, s.canonicalAuthor = comment.UpdatedAt, comment.ID, comment.User
	return state, nil
}

func (s taskBinding) canonicalComment(comments []Comment, trusted func(GitHubUser) bool) (Comment, *State, error) {
	var marked Comment
	for _, comment := range comments {
		if !trusted(comment.User) || !strings.Contains(comment.Body, stateMarker) {
			continue
		}
		if marked.ID != 0 {
			return Comment{}, nil, fmt.Errorf("duplicate state comments")
		}
		if comment.ID <= 0 {
			return Comment{}, nil, fmt.Errorf("invalid state comment identity")
		}
		marked = comment
	}
	if marked.ID == 0 {
		return Comment{}, nil, nil
	}
	state, err := DecodeStateComment(marked.Body)
	if err != nil {
		return Comment{}, nil, err
	}
	if !s.matches(state) {
		return Comment{}, nil, fmt.Errorf("state belongs to another task")
	}
	return marked, state, nil
}

func WorkerDeliveryWarning(repo string, issue int64, run RunIdentity, comments []Comment, publisher string) string {
	task := taskBinding{repo, issue, fmt.Sprintf("qip-%d", issue)}
	_, state, err := task.canonicalComment(comments, func(user GitHubUser) bool {
		return user.ID > 0 && user.Type == "Bot" && user.Login == ActionsBotLogin ||
			publisher != "" && matchesOrganizationBot(user, publisher)
	})
	if err != nil {
		return "Could not verify the worker result in the issue."
	}
	return state.deliveryWarning(run)
}

func (state *State) deliveryWarning(run RunIdentity) string {
	if state == nil || state.Phase != "working" && state.Phase != "queued" {
		return ""
	}
	for _, index := range active(state) {
		execution := state.Executions[index]
		if target := state.executionRun(execution); target == nil || *target != run {
			continue
		}
		if state.Desired == "running" && state.hasNewerRequirements(execution) {
			return "The worker finished before the controller applied the issue edit. Check the updated requirements before using /agent retry."
		}
		return "Worker finished but the issue still says " + state.Phase + ". Check the result with reconcile-run."
	}
	return ""
}

func (s *CommentStore) ReadState(ctx context.Context) (StateRead, error) {
	if s.unknown {
		return StateRead{Status: "unknown", Reason: "state-comment-invalid"}, nil
	}
	state, err := s.inspect(ctx)
	if err != nil {
		s.unknown = true
		return StateRead{Status: "unknown", Reason: "state-comment-unavailable"}, nil
	}
	s.read = true
	s.observed = cloneState(state)
	return StateRead{Status: "ok", State: state, updatedAt: s.canonicalUpdated}, nil
}
func (s *CommentStore) WriteState(ctx context.Context, state *State) error {
	if s.unknown || !s.read {
		return fmt.Errorf("read task state before writing")
	}
	if err := ValidateState(state); err != nil {
		return err
	}
	revision := 0
	if s.observed != nil {
		revision = s.observed.Revision
	}
	if !s.matches(state) || state.Revision != revision+1 {
		return fmt.Errorf("task state revision or identity changed")
	}
	body, err := EncodeStateComment(state)
	if err != nil {
		return err
	}
	live, err := s.inspect(ctx)
	if err != nil {
		return err
	}
	if !reflect.DeepEqual(live, s.observed) {
		return fmt.Errorf("task state changed before writing")
	}
	if s.canonicalID == 0 {
		var created Comment
		author := s.authors.Writer()
		err = s.client.CreateIssueComment(ctx, s.issue, author, body, &created)
		if err == nil && created.ID > 0 {
			s.canonicalID = created.ID
			s.canonicalAuthor = author
		}
		return err
	}
	return s.client.UpdateIssueComment(ctx, s.canonicalID, s.canonicalAuthor, body)
}
