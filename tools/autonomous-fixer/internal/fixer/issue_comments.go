package fixer

import (
	"encoding/json"
	"sort"
	"strings"
	"time"
)

// Leave space in the GitHub state comment for the base64 encoding and later execution receipts.
const maxIssueCommentBytes = 16 * 1024

func issueCommentsFit(comments []IssueComment) bool {
	if len(comments) == 0 {
		return true
	}
	data, err := json.Marshal(comments)
	return err == nil && len(data) <= maxIssueCommentBytes
}

func selectIssueComments(items []json.RawMessage, trigger Event, actors string, authors EngineeringAuthors) ([]IssueComment, error) {
	var comments []IssueComment
	for _, item := range items {
		var comment Comment
		if err := json.Unmarshal(item, &comment); err != nil {
			return nil, err
		}
		if comment.ID <= 0 || !human(comment.User) || !Allowed(actors, comment.User.Login) || authors.Contains(comment.User) {
			continue
		}
		words := strings.Fields(comment.Body)
		if len(words) == 0 || strings.EqualFold(words[0], "/agent") || !commentPredatesAdmission(comment, trigger) {
			continue
		}
		comments = append(comments, IssueComment{
			CommentID: comment.ID, Actor: comment.User.Login, ActorID: comment.User.ID,
			CreatedAt: comment.CreatedAt, UpdatedAt: comment.UpdatedAt, Body: comment.Body,
		})
	}
	sort.Slice(comments, func(i, j int) bool { return comments[i].CommentID < comments[j].CommentID })
	return comments, nil
}

func commentPredatesAdmission(comment Comment, trigger Event) bool {
	created, createErr := time.Parse(time.RFC3339Nano, comment.CreatedAt)
	updated, updateErr := time.Parse(time.RFC3339Nano, comment.UpdatedAt)
	if createErr != nil || updateErr != nil || updated.Before(created) {
		return false
	}
	if updated.Before(trigger.admissionTime) {
		return true
	}
	// Only the fix command shares the issue comments' ID order at the same timestamp.
	return trigger.Type == "fix" && created.Equal(trigger.admissionTime) && updated.Equal(created) && comment.ID < trigger.Source.ID
}
