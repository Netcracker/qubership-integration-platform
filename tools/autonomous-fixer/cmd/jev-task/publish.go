package main

import (
	"context"
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"strconv"
	"strings"

	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/agentsignature"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/fixer"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/tasktriage"
)

func publish(ctx context.Context, dir string) error {
	repo := os.Getenv("GITHUB_REPOSITORY")
	number, err := strconv.ParseInt(os.Getenv("ISSUE_NUMBER"), 10, 64)
	if err != nil || number <= 0 {
		return fmt.Errorf("invalid issue number")
	}
	client, err := fixer.EngineeringClientFromEnv(repo, os.Getenv("GITHUB_TOKEN"), "")
	if err != nil {
		return err
	}
	data, err := os.ReadFile(filepath.Join(dir, "jev", "report.json"))
	if err != nil {
		return err
	}
	var report tasktriage.Report
	if err := json.Unmarshal(data, &report); err != nil {
		return err
	}
	if report.Packet.TaskID != fmt.Sprintf("%s#%d", repo, number) || report.Packet.Phase != "pre-ready" || report.Error != "" || report.Response == nil {
		return fmt.Errorf("no completed pre-ready classification for issue %d", number)
	}
	signature := agentsignature.FromJev(*report.Response)
	if signature.Line() == "" {
		return fmt.Errorf("classification has no model signature")
	}
	recommendation, err := os.ReadFile(filepath.Join(dir, "comment.md"))
	if err != nil {
		return err
	}
	runURL := fmt.Sprintf("%s/%s/actions/runs/%s/attempts/%s", os.Getenv("GITHUB_SERVER_URL"), repo, os.Getenv("GITHUB_RUN_ID"), os.Getenv("GITHUB_RUN_ATTEMPT"))
	const marker = "<!-- qip-pre-ready:v1 -->"
	body := signature.Append(fmt.Sprintf("%s\n### Issue triage\n\n%s\n\n[View the triage run](%s)", marker, strings.TrimSpace(string(recommendation)), runURL))
	authors, err := client.EngineeringAuthors(ctx)
	if err != nil {
		return err
	}
	path := fmt.Sprintf("/issues/%d", number)
	comments, err := client.List(ctx, path+"/comments", "")
	if err != nil {
		return err
	}
	var existing *fixer.Comment
	for _, raw := range comments {
		var item fixer.Comment
		if err := json.Unmarshal(raw, &item); err != nil {
			return err
		}
		if authors.Contains(item.User) && strings.HasPrefix(item.Body, marker+"\n") {
			if existing != nil {
				return fmt.Errorf("multiple triage comments for issue %d", number)
			}
			existing = &item
		}
	}
	var issue fixer.Issue
	if err := client.Request(ctx, "GET", path, nil, &issue); err != nil {
		return err
	}
	if !currentIssue(issue, report.Packet.Task) {
		fmt.Println("Skipped publication because the issue changed.")
		return nil
	}
	if existing != nil {
		return client.UpdateIssueComment(ctx, existing.ID, existing.User, body)
	}
	return client.CreateIssueComment(ctx, number, authors.Writer(), body, nil)
}

func currentIssue(issue fixer.Issue, task string) bool {
	if issue.State != "open" || len(issue.PullRequest) > 0 {
		return false
	}
	for _, label := range issue.Labels {
		if label.Name == "ready-for-agent" {
			return false
		}
	}
	body := ""
	if issue.Body != nil {
		body = *issue.Body
	}
	return issue.Title+"\n\n"+body == task
}
