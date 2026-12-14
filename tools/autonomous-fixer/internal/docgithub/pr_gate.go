package docgithub

import (
	"context"
	"encoding/json"
	"fmt"
	"regexp"
	"strconv"
	"strings"
)

func VerifyDocumentationPR(ctx context.Context, c *Client, number int, publisherLogin string) error {
	pr, state, err := readDocumentationPR(ctx, c, number, publisherLogin)
	if err != nil {
		return err
	}
	return verifyDocumentationHead(ctx, c, pr, state)
}

var documentationBranch = regexp.MustCompile(`^agent/docs/([1-9][0-9]*)/([a-f0-9]{12})$`)

func relatedIssueLines(body string, issue int) ([]string, int) {
	reference := fmt.Sprintf("Related #%d", issue)
	closing := fmt.Sprintf("Closes #%d", issue)
	lines := strings.Split(body, "\n")
	kept := lines[:0]
	count := 0
	var fence string
	for _, line := range lines {
		left := strings.TrimLeft(line, " ")
		if len(line)-len(left) <= 3 && len(left) >= 3 && (left[0] == '`' || left[0] == '~') {
			char := left[:1]
			rest := strings.TrimLeft(left, char)
			run := left[:len(left)-len(rest)]
			switch {
			case fence == "" && len(run) >= 3 && (char == "~" || !strings.Contains(rest, "`")):
				fence = run
			case fence != "" && strings.HasPrefix(run, fence) && strings.TrimSpace(rest) == "":
				fence = ""
			}
		}
		trimmed := strings.TrimRight(line, " \t\r")
		if fence == "" && (trimmed == reference || trimmed == closing) {
			count++
			continue
		}
		kept = append(kept, line)
	}
	return kept, count
}

func readDocumentationPR(ctx context.Context, c *Client, number int, publisherLogin string) (pullRequest, Publication, error) {
	var pr pullRequest
	if number <= 0 || publisherLogin == "" {
		return pr, Publication{}, fmt.Errorf("PR and trusted publisher login are required")
	}
	if e := c.Request(ctx, "GET", fmt.Sprintf("/pulls/%d", number), nil, &pr); e != nil {
		return pr, Publication{}, e
	}
	if pr.Number != number {
		return pr, Publication{}, fmt.Errorf("PR differs from the requested pull request")
	}
	publication, err := readDocumentationPRState(ctx, c, pr, publisherLogin)
	return pr, publication, err
}

func readDocumentationPRState(ctx context.Context, c *Client, pr pullRequest, publisherLogin string) (Publication, error) {
	var publication Publication
	m := documentationBranch.FindStringSubmatch(pr.Head.Ref)
	if len(m) != 3 || !strings.EqualFold(pr.User.Login, publisherLogin) || pr.Head.Repo.FullName != c.Repository || pr.Base.Repo.FullName != c.Repository {
		return publication, fmt.Errorf("PR is not a trusted documentation publication")
	}
	issue, err := strconv.Atoi(m[1])
	if err != nil {
		return publication, fmt.Errorf("documentation branch issue number is invalid")
	}
	comments, e := c.API.List(ctx, fmt.Sprintf("/issues/%d/comments", issue), "")
	if e != nil {
		return publication, e
	}
	for _, raw := range comments {
		var comment issueComment
		if e = json.Unmarshal(raw, &comment); e != nil {
			return publication, e
		}
		if !strings.EqualFold(comment.User.Login, publisherLogin) || !strings.HasPrefix(comment.Body, "<!-- qip-docs:") {
			continue
		}
		state, err := readPublicationRecord(comment.Body, c.Repository, issue)
		if err != nil {
			continue
		}
		p := state.Plan
		if p.ID[:12] != m[2] {
			continue
		}
		_, references := relatedIssueLines(pr.Body, issue)
		if !strings.Contains(pr.Body, marker(*p)) || references == 0 {
			continue
		}
		if state.Branch != pr.Head.Ref || state.CandidateDigest == "" || p.DefaultBranch != pr.Base.Ref || (state.PRNumber != pr.Number && !(state.PRNumber == 0 && state.Status == "publishing")) {
			return publication, fmt.Errorf("PR differs from its recorded documentation publication")
		}
		if publication.Plan != nil {
			return publication, fmt.Errorf("multiple matching documentation state comments")
		}
		publication = state
	}
	if publication.Plan == nil {
		return publication, fmt.Errorf("no matching authenticated documentation state")
	}
	return publication, nil
}
