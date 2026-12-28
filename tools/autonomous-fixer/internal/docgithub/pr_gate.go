package docgithub

import (
	"context"
	"encoding/json"
	"errors"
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

var errUnverifiedDocumentationPR = errors.New("unverified documentation PR")

var documentationBranch = regexp.MustCompile(`^agent/docs/([1-9][0-9]*)/([a-f0-9]{12})$`)

type documentationLinks struct {
	kept      []string
	prose     []string
	count     int
	closing   bool
	canonical bool
}

func parseDocumentationLinks(body string, plan Plan) documentationLinks {
	var links documentationLinks
	issue := plan.IssueNumber
	reference := fmt.Sprintf("Related #%d", issue)
	closing := fmt.Sprintf("Closes #%d", issue)
	lines := strings.Split(body, "\n")

	var fence string
	for i, line := range lines {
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
			links.count++
			if trimmed == closing {
				links.closing = true
				if i+2 < len(lines) && lines[i+1] == "" && lines[i+2] == marker(plan) {
					links.canonical = true
				}
			}
			continue
		}
		if fence == "" {
			links.prose = append(links.prose, line)
		}
		links.kept = append(links.kept, line)
	}
	return links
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
		return publication, fmt.Errorf("%w: PR is not a trusted documentation publication", errUnverifiedDocumentationPR)
	}
	issue, err := strconv.Atoi(m[1])
	if err != nil {
		return publication, fmt.Errorf("%w: documentation branch issue number is invalid", errUnverifiedDocumentationPR)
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
		references := parseDocumentationLinks(pr.Body, *p)
		if !strings.Contains(pr.Body, marker(*p)) || references.count == 0 {
			continue
		}
		if state.Branch != pr.Head.Ref || state.CandidateDigest == "" || p.DefaultBranch != pr.Base.Ref || (state.PRNumber != pr.Number && !(state.PRNumber == 0 && state.Status == "publishing")) {
			return publication, fmt.Errorf("%w: PR differs from its recorded documentation publication", errUnverifiedDocumentationPR)
		}
		if publication.Plan != nil {
			return publication, fmt.Errorf("%w: multiple matching documentation state comments", errUnverifiedDocumentationPR)
		}
		publication = state
	}
	if publication.Plan == nil {
		return publication, fmt.Errorf("%w: no matching authenticated documentation state", errUnverifiedDocumentationPR)
	}
	return publication, nil
}
