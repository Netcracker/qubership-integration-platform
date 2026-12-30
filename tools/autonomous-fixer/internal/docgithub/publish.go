package docgithub

import (
	"context"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"slices"
	"strings"
	"time"

	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/agentsignature"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/fixer"
)

var errProjectAlreadyDone = errors.New("project already left documentation review without this completion")

type PublishOptions struct {
	ManualRefresh bool                               `json:"-"`
	PreviousUsage *agentsignature.DocumentationUsage `json:"-"`
	Actor         string                             `json:"actor"`
	Apply         bool                               `json:"apply"`
	SourcePath    string                             `json:"source_path,omitempty"`
	Attempt       ScheduledAttempt                   `json:"-"`
}
type Publication struct {
	MergedHeadSHA           string `json:"merged_head_sha,omitempty"`
	UpdatedAfterPublication bool   `json:"updated_after_publication"`
	Decision                string `json:"decision"`
	Plan                    *Plan  `json:"plan,omitempty"`
	InitialIssueState       string `json:"initial_issue_state,omitempty"`
	CloseAttempted          bool   `json:"close_attempted,omitempty"`
	ProjectDoneAttempted    bool   `json:"project_done_attempted,omitempty"`
	PlanID                  string `json:"plan_id"`
	CandidateDigest         string `json:"candidate_digest,omitempty"`
	Status                  string `json:"status"`
	Branch                  string `json:"branch,omitempty"`
	CommitSHA               string `json:"commit_sha,omitempty"`
	BranchWrite             string `json:"branch_write,omitempty"`
	PRAttempted             bool   `json:"pr_attempted,omitempty"`
	PRNumber                int    `json:"pr_number,omitempty"`
	PRURL                   string `json:"pr_url,omitempty"`
	CommentID               int64  `json:"comment_id,omitempty"`
	IssueComment            string `json:"issue_comment,omitempty"`
	SignedComment           bool   `json:"signed_comment,omitempty"`
	RunSignature            string `json:"run_signature,omitempty"`
	WorkflowAttempt         int    `json:"workflow_attempt,omitempty"`
	Applied                 bool   `json:"applied"`
}
type publisher struct {
	previousUsage   *agentsignature.DocumentationUsage
	reviewCandidate *Candidate
	reviewHead      string
	client          *Client
	plan            Plan
	state           Publication
	author          int64
	runDir          string
	attempt         ScheduledAttempt
	claim           issueComment
	stateComment    issueComment
}
type issueComment struct {
	ID   int64            `json:"id"`
	Body string           `json:"body"`
	User fixer.GitHubUser `json:"user"`
}

func AuthorizeActor(ctx context.Context, c *Client, actors ...string) error {
	if err := authorizeDocsEnabled(ctx, c); err != nil {
		return err
	}
	allowed, err := c.API.RepositoryVariable(ctx, "AGENT_ALLOWED_ACTORS")
	if err != nil {
		return err
	}
	if !fixer.Allowed(allowed, actors...) {
		return fmt.Errorf("documentation operator is outside AGENT_ALLOWED_ACTORS")
	}
	return nil
}

func authorizeDocsEnabled(ctx context.Context, c *Client) error {
	enabled, err := c.API.RepositoryVariable(ctx, "AGENT_DOCS_ENABLED")
	if err != nil {
		return err
	}
	if enabled != "true" {
		return fmt.Errorf("AGENT_DOCS_ENABLED must be true")
	}
	return nil
}

func Authorize(ctx context.Context, c *Client, actor string) error {
	if err := AuthorizeActor(ctx, c, actor); err != nil {
		return err
	}
	_, err := authorizePublisher(ctx, c)
	return err
}

func (c *Client) configuredPublisherLogin(ctx context.Context) (login, variable string, err error) {
	variable = "AGENT_DOCS_PUBLISHER_LOGIN"
	if c.useOrgBot {
		variable = "AGENT_ORG_BOT_LOGIN"
	}
	login, err = c.API.RepositoryVariable(ctx, variable)
	if err == nil && login == "" {
		err = fmt.Errorf("%s is required", variable)
	}
	return login, variable, err
}

func authorizePublisher(ctx context.Context, c *Client) (fixer.GitHubUser, error) {
	publisherLogin, variable, err := c.configuredPublisherLogin(ctx)
	if err != nil {
		return fixer.GitHubUser{}, err
	}
	identity, err := c.ActorIdentity(ctx)
	if err != nil {
		return fixer.GitHubUser{}, err
	}
	if !strings.EqualFold(identity.Login, publisherLogin) {
		return fixer.GitHubUser{}, fmt.Errorf("authenticated publisher does not match %s", variable)
	}
	return identity, nil
}

func marker(p Plan) string { return "<!-- qip-docs:" + p.ID + " -->" }

const (
	branchReady     = "ready"
	branchAttempted = "attempted"
	branchObserved  = "observed"
	legacyObserved  = "legacy-observed"
	staleAssessment = "The source revision or issue relationships changed after documentation review. Start a fresh assessment with **QIP documentation agent** for this issue, with `operation` set to `run` and `apply` enabled."
)

func (p *publisher) documentationBranch() string {
	return fmt.Sprintf("agent/docs/%d/%s", p.plan.IssueNumber, p.plan.ID[:12])
}

func (state Publication) terminal() bool {
	return state.Status == "completed" || state.Status == "superseded"
}

func stateFooter(state Publication) string {
	if (state.Decision == "no_change" || state.SignedComment) && state.RunSignature != "" {
		return "\n\n" + state.RunSignature
	}
	return ""
}

func decodePublicationState(body string) (Publication, error) {
	var state Publication
	const prefix = "<!-- qip-docs-state:"
	start := strings.LastIndex(body, prefix)
	if start < 0 {
		return state, fmt.Errorf("documentation state comment is missing its state marker")
	}
	encoded, tail, ended := strings.Cut(body[start+len(prefix):], "-->")
	if !ended {
		return state, fmt.Errorf("documentation state marker is incomplete")
	}
	data, err := base64.StdEncoding.DecodeString(strings.TrimSpace(encoded))
	if err != nil || json.Unmarshal(data, &state) != nil {
		return state, fmt.Errorf("invalid documentation state")
	}
	footer := strings.TrimRight(tail, " \t\r\n")
	if footer != stateFooter(state) {
		return state, fmt.Errorf("documentation state footer differs from the recorded signature")
	}
	return state, nil
}

func readPublicationRecord(body, repository string, issue int) (Publication, error) {
	state, err := decodePublicationState(body)
	if err != nil {
		return Publication{}, err
	}
	if state.Plan == nil {
		return Publication{}, fmt.Errorf("owned documentation state has no recoverable plan")
	}
	plan := *state.Plan
	if err := validatePublicationPlan(plan); err != nil {
		return Publication{}, err
	}
	if plan.Repository != repository || plan.IssueNumber != issue || state.PlanID != plan.ID || !strings.HasPrefix(body, marker(plan)+"\n") {
		return Publication{}, fmt.Errorf("owned documentation state has another identity")
	}
	return state, nil
}

func (p *publisher) readState(ctx context.Context) (bool, error) {
	var viewer struct {
		Viewer struct {
			DatabaseID int64  `json:"databaseId"`
			Login      string `json:"login"`
		} `json:"viewer"`
	}
	if e := p.client.GraphQL(ctx, "query { viewer { databaseId login } }", nil, &viewer); e != nil {
		return false, e
	}
	if viewer.Viewer.DatabaseID <= 0 {
		return false, fmt.Errorf("cannot identify publication account")
	}
	p.author = viewer.Viewer.DatabaseID
	comments, e := p.client.API.List(ctx, fmt.Sprintf("/issues/%d/comments", p.plan.IssueNumber), "")
	if e != nil {
		return false, e
	}
	found := false
	p.claim = issueComment{}
	p.stateComment = issueComment{}
	claim := ""
	if attempt, ok := p.plan.workflowAttempt(); ok {
		claim = scheduleReceipt(p.plan.ReviewBasis(), attempt) + "\n"
	}
	for _, raw := range comments {
		var comment issueComment
		if e = json.Unmarshal(raw, &comment); e != nil {
			return false, e
		}
		if claim != "" && comment.User.ID == p.author && strings.HasPrefix(comment.Body, claim) {
			if p.claim.ID != 0 {
				return false, fmt.Errorf("duplicate scheduled documentation claim")
			}
			p.claim = comment
			continue
		}
		if !strings.HasPrefix(comment.Body, marker(p.plan)+"\n") {
			continue
		}
		if comment.User.ID != p.author {
			return false, fmt.Errorf("foreign comment uses the documentation state marker")
		}
		if found {
			return false, fmt.Errorf("duplicate documentation state comments")
		}
		state, e := readPublicationRecord(comment.Body, p.plan.Repository, p.plan.IssueNumber)
		if e != nil {
			return false, e
		}
		if Digest(*state.Plan) != Digest(p.plan) {
			return false, fmt.Errorf("documentation state belongs to another plan")
		}
		state.CommentID = comment.ID
		p.state = state
		p.stateComment = comment
		found = true
	}
	return found, nil
}
func (p *publisher) journal(action, status string) error {
	if p.runDir == "" {
		return nil
	}
	f, e := os.OpenFile(filepath.Join(p.runDir, "publication-journal.jsonl"), os.O_CREATE|os.O_APPEND|os.O_WRONLY, 0600)
	if e != nil {
		return e
	}
	defer f.Close()
	return json.NewEncoder(f).Encode(map[string]string{"action": action, "status": status, "at": time.Now().UTC().Format(time.RFC3339Nano)})
}
func (p *publisher) begin(action string) error {
	if p.runDir != "" {
		b, e := os.ReadFile(filepath.Join(p.runDir, "publication-journal.jsonl"))
		if e != nil && !os.IsNotExist(e) {
			return e
		}
		pending := false
		for _, line := range strings.Split(string(b), "\n") {
			if line == "" {
				continue
			}
			var row map[string]string
			if json.Unmarshal([]byte(line), &row) != nil {
				return fmt.Errorf("invalid publication journal")
			}
			if row["action"] == action {
				pending = row["status"] == "pending"
			}
		}
		if pending {
			return fmt.Errorf("publication action %s has an uncertain prior result; recover by readback", action)
		}
	}
	return p.journal(action, "pending")
}
func (p *publisher) publicationBody(state Publication, current ScheduledAttempt) string {
	body := marker(p.plan) + "\n" + agentsignature.Strip(state.IssueComment)
	if state.Decision != "no_change" || state.Status != "completed" {
		body += "\n\nDocumentation status: **" + state.Status + "**."
	}
	if state.PRURL != "" {
		body += " [Documentation PR](" + state.PRURL + ")."
	}
	if attempt, ok := p.plan.workflowAttempt(); ok {
		attempt.Attempt = max(attempt.Attempt, state.WorkflowAttempt)
		if current.RunID == attempt.RunID {
			attempt.Attempt = max(attempt.Attempt, current.Attempt)
		}
		body += "\n\n[View workflow run](" + attempt.url(p.plan.Repository) + ")"
	}
	return body
}

const maxPublicationCommentBytes = 65536

func (p *publisher) bindPublicationState(state Publication) Publication {
	state.PlanID = p.plan.ID
	state.Plan = &p.plan
	state.Applied = true
	if first, ok := p.plan.workflowAttempt(); ok && p.attempt.RunID == first.RunID && p.attempt.Attempt > first.Attempt {
		state.WorkflowAttempt = max(state.WorkflowAttempt, p.attempt.Attempt)
	}
	return state
}

func (p *publisher) stateCommentBody(state Publication) string {
	encoded, _ := json.Marshal(state)
	body := p.publicationBody(state, ScheduledAttempt{})
	return body + "\n\n<!-- qip-docs-state:" + base64.StdEncoding.EncodeToString(encoded) + " -->" + stateFooter(state)
}

// CheckPublicationSize checks the initial receipt before author text or usage is known.
func (p Plan) CheckPublicationSize() *ReviewHold {
	if p.PacketSHA256 == "" {
		p.PacketSHA256 = strings.Repeat("0", 64)
	}
	state := Publication{
		Status: "publishing", Decision: "needed", InitialIssueState: p.IssueState,
		CandidateDigest: strings.Repeat("0", 64),
	}
	if p.Resolution != nil {
		state.Decision, state.IssueComment = "no_change", p.Resolution.comment(p.Repository)
	}
	publisher := publisher{plan: p}
	if len(publisher.stateCommentBody(publisher.bindPublicationState(state))) > maxPublicationCommentBytes {
		return &ReviewHold{Reason: "publication-plan-too-large"}
	}
	return nil
}

func (p *publisher) saveState(ctx context.Context, state Publication) error {
	state = p.bindPublicationState(state)
	body := p.stateCommentBody(state)
	if len(body) > maxPublicationCommentBytes {
		return fmt.Errorf("documentation state exceeds GitHub comment size")
	}
	method, path := "POST", fmt.Sprintf("/issues/%d/comments", p.plan.IssueNumber)
	action := "create-state-comment"
	commentID := p.state.CommentID
	if commentID == 0 {
		commentID = p.claim.ID
	}
	if commentID > 0 {
		method = "PATCH"
		path = fmt.Sprintf("/issues/comments/%d", commentID)
		action = fmt.Sprintf("update-state-%s-%s", state.Status, Digest(state))
	}
	if p.state.CommentID > 0 && samePublicationState(p.state, state) {
		return p.journal(action, "observed")
	}
	if e := p.begin(action); e != nil {
		return e
	}
	var response issueComment
	requestErr := p.client.Request(ctx, method, path, map[string]string{"body": body}, &response)
	found, e := p.readState(ctx)
	if e != nil {
		return e
	}
	if !found || !samePublicationState(p.state, state) {
		if requestErr != nil {
			return fmt.Errorf("state update result is uncertain: %w", requestErr)
		}
		return fmt.Errorf("documentation state readback differs")
	}
	return p.journal(action, "observed")
}

func samePublicationState(a, b Publication) bool {
	// readState validates the plan and takes the comment ID from GitHub.
	a.Plan, b.Plan = nil, nil
	a.CommentID, b.CommentID = 0, 0
	return a == b
}

func notFound(err error) bool { var h *fixer.HTTPError; return errors.As(err, &h) && h.Status == 404 }

func (p *publisher) checkProjectStatus(current Current) error {
	if current.ProjectStatus != p.plan.Project.DoneOptionID {
		return nil
	}
	if p.state.ProjectDoneAttempted || p.state.CloseAttempted && current.IssueState == "closed" {
		return nil
	}
	return errProjectAlreadyDone
}

func (p *publisher) usage() (agentsignature.DocumentationUsage, error) {
	current, err := agentsignature.ReadDocumentationUsage(p.runDir)
	if err != nil {
		return current, fmt.Errorf("read documentation run usage: %w", err)
	}
	return current.WithPrevious(p.previousUsage), nil
}

func Publish(ctx context.Context, c *Client, plan Plan, runDir string, options PublishOptions) (Publication, error) {
	p := &publisher{client: c, plan: plan, runDir: runDir, attempt: options.Attempt, previousUsage: options.PreviousUsage}
	p.state = Publication{PlanID: plan.ID, Status: "planned"}
	if c.Repository != plan.Repository {
		return p.state, fmt.Errorf("publication repository mismatch")
	}
	var candidate Candidate
	var e error
	if plan.Resolution != nil {
		if e = validatePublicationPlan(plan); e != nil {
			return p.state, publicationFailed(PublicationFailedCandidate, e)
		}
		p.state.CandidateDigest = plan.PacketSHA256
		p.state.Decision = "no_change"
		p.state.IssueComment = plan.Resolution.comment(plan.Repository)
	} else {
		candidate, e = ValidateCandidate(ctx, plan, runDir, options.SourcePath)
		if e != nil {
			return p.state, publicationFailed(PublicationFailedCandidate, e)
		}
		if candidate.canReviewAdvance(plan) {
			p.reviewCandidate = &candidate
		}
		p.state.CandidateDigest = candidate.Digest
		p.state.Decision = candidate.Report.Documentation.Decision
		p.state.IssueComment = agentsignature.Strip(candidate.Report.Documentation.IssueComment)
	}
	candidateDigest, decision := p.state.CandidateDigest, p.state.Decision
	if !options.Apply {
		current, e := p.publicationBase(ctx)
		if e == nil {
			e = p.checkProjectStatus(current)
		}
		if e == nil {
			e = p.checkOverlappingDocumentationPRs(ctx, current, candidate.Files)
		}
		return p.state, e
	}
	if e = Authorize(ctx, c, options.Actor); e != nil {
		return p.state, publicationFailed(PublicationFailedAccess, e)
	}
	found, e := p.readState(ctx)
	if e != nil {
		return p.state, publicationFailed(PublicationFailedReadState, e)
	}
	if found && (p.state.CandidateDigest != candidateDigest || p.state.Decision != decision) {
		return p.state, fmt.Errorf("publication state refers to a different candidate")
	}
	if p.state.Status == "superseded" {
		return p.state, errStaleBase
	}
	current, e := p.revalidate(ctx, "")
	if !found && (p.claim.ID != 0 || options.ManualRefresh) && current.ProjectStatus == plan.Project.ReviewOptionID && errors.Is(e, errStaleBase) {
		return p.state, ErrRefreshBeforeWrite
	}
	if found && staleDocumentationPlan(e) {
		return p.recoverStalePublication(ctx, e)
	}
	if e != nil {
		return p.state, e
	}
	if found && p.state.Status == "completed" {
		if current.ProjectStatus == plan.Project.DoneOptionID && current.IssueState == "closed" {
			return p.state, nil
		}
		return p.state, fmt.Errorf("completed documentation task was reopened or moved back; prepare a new plan")
	}
	if e = p.checkProjectStatus(current); e != nil {
		return p.state, e
	}
	if found && p.state.PRAttempted && p.state.PRNumber == 0 {
		return p.recoverInterruptedPR(ctx, true)
	}
	if e = p.checkCompetingDocumentationPR(ctx, p.state.PRNumber); e != nil {
		return p.state, e
	}
	if !p.state.PRAttempted && p.state.PRNumber == 0 {
		if e = p.checkOverlappingDocumentationPRs(ctx, current, candidate.Files); e != nil {
			var hold *ReviewHold
			if !found && errors.As(e, &hold) {
				if err := p.deferScheduledPublication(ctx, hold); err != nil {
					return p.state, publicationFailed(PublicationFailedSaveState, err)
				}
			}
			return p.state, e
		}
	}
	if !found {
		existing, err := RecoverPlan(ctx, c, plan.IssueNumber)
		if err != nil && !errors.Is(err, ErrNoPublication) {
			return p.state, err
		}
		if err == nil && existing.ID != plan.ID {
			other := &publisher{client: c, plan: existing}
			active, e := other.readState(ctx)
			if e != nil {
				return p.state, e
			}
			if active && !other.state.terminal() {
				if _, err := other.supersedeStale(ctx, ""); err != nil {
					return p.state, err
				}
				if !other.state.terminal() {
					return p.state, fmt.Errorf("another documentation plan is active; reconcile it first")
				}
			}
		}
		if plan.Resolution == nil {
			signature, err := p.usage()
			if err != nil {
				return p.state, err
			}
			p.state.RunSignature = signature.Line()
			p.state.SignedComment = p.state.RunSignature != ""
		}
		p.state.InitialIssueState = current.IssueState
		p.state.Status = "publishing"
		if e = p.saveState(ctx, p.state); e != nil {
			return p.state, publicationFailed(PublicationFailedSaveState, e)
		}
	}
	if decision == "no_change" {
		e = p.complete(ctx, "")
	} else {
		e = publicationFailed(PublicationFailedDraftPR, p.publishPR(ctx, candidate))
	}
	if staleDocumentationPlan(e) {
		return p.recoverStalePublication(ctx, e)
	}
	return p.state, e
}
func (p *publisher) publishPR(ctx context.Context, candidate Candidate) error {
	state := p.state
	state.Branch = p.documentationBranch()
	if state.CommitSHA == "" {
		var base struct {
			Tree struct {
				SHA string `json:"sha"`
			} `json:"tree"`
		}
		if e := p.client.Request(ctx, "GET", "/git/commits/"+p.plan.BaseSHA, nil, &base); e != nil {
			return e
		}
		if len(base.Tree.SHA) != 40 {
			return fmt.Errorf("GitHub returned no base tree identity")
		}
		entries := []map[string]any{}
		for _, file := range candidate.Files {
			entry := map[string]any{"path": file.Path, "mode": "100644", "type": "blob"}
			if file.Deleted {
				entry["sha"] = nil
			} else {
				var blob struct {
					SHA string `json:"sha"`
				}
				if e := p.client.Request(ctx, "POST", "/git/blobs", map[string]string{"content": base64.StdEncoding.EncodeToString(file.Content), "encoding": "base64"}, &blob); e != nil {
					return e
				}
				if blob.SHA == "" {
					return fmt.Errorf("GitHub returned no blob identity")
				}
				entry["sha"] = blob.SHA
			}
			entries = append(entries, entry)
		}
		var tree struct {
			SHA string `json:"sha"`
		}
		if e := p.client.Request(ctx, "POST", "/git/trees", map[string]any{"base_tree": base.Tree.SHA, "tree": entries}, &tree); e != nil {
			return e
		}
		if len(tree.SHA) != 40 {
			return fmt.Errorf("GitHub returned no tree identity")
		}
		var commit struct {
			SHA string `json:"sha"`
		}
		if e := p.client.Request(ctx, "POST", "/git/commits", map[string]any{"message": candidate.Report.Documentation.PRTitle, "tree": tree.SHA, "parents": []string{p.plan.BaseSHA}}, &commit); e != nil {
			return e
		}
		if commit.SHA == "" {
			return fmt.Errorf("GitHub returned no commit identity")
		}
		state.CommitSHA = commit.SHA
		state.BranchWrite = branchReady
		if e := p.saveState(ctx, state); e != nil {
			return e
		}
		state = p.state
	}
	head, err := p.client.head(ctx, state.Branch)
	if notFound(err) {
		if state.BranchWrite != branchReady || state.PRAttempted {
			return fmt.Errorf("documentation branch %s is missing after a prior write; inspect its GitHub history", state.Branch)
		}
		if head, err = p.createDocumentationBranch(ctx); err != nil {
			return err
		}
		state = p.state
	} else if err != nil {
		return err
	}
	if head != state.CommitSHA {
		return fmt.Errorf("existing documentation branch has an unexpected head")
	}
	if state.BranchWrite == branchReady || state.BranchWrite == branchAttempted {
		state.BranchWrite = branchObserved
		if e := p.saveState(ctx, state); e != nil {
			return e
		}
		state = p.state
	}
	prNumber, e := p.findDocumentationPR(ctx)
	if e != nil {
		return e
	}
	var pr pullRequest
	if prNumber == 0 {
		if state.PRAttempted || state.BranchWrite != branchObserved {
			return fmt.Errorf("documentation PR creation is unresolved for branch %s", state.Branch)
		}
		lines := parseDocumentationLinks(agentsignature.Strip(candidate.Report.Documentation.PRBody), p.plan).kept
		body := strings.TrimRight(strings.Join(lines, "\n"), " \t\r\n") + "\n\n" + documentationLink(p.plan)
		if state.RunSignature != "" {
			body += "\n\n" + state.RunSignature
		}
		if e = validateDocumentationPRBody(body, p.plan); e != nil {
			return e
		}
		prNumber, e = p.createDocumentationPR(ctx, candidate.Report.Documentation.PRTitle, body)
		if e != nil {
			return e
		}
		state = p.state
	}
	if e = p.client.Request(ctx, "GET", fmt.Sprintf("/pulls/%d", prNumber), nil, &pr); e != nil {
		return e
	}
	if pr.Number != prNumber || pr.Head.SHA != state.CommitSHA || pr.Head.Ref != state.Branch || pr.Base.Ref != p.plan.DefaultBranch ||
		pr.Head.Repo.FullName != p.plan.Repository || pr.Base.Repo.FullName != p.plan.Repository || !strings.Contains(pr.Body, marker(p.plan)) {
		return fmt.Errorf("existing PR does not match publication intent")
	}
	if e = validateDocumentationPRBody(pr.Body, p.plan); e != nil {
		return e
	}
	if pr.State != "open" {
		return fmt.Errorf("documentation PR is not open; reconcile its outcome")
	}
	return p.recordDocumentationPR(ctx, pr)
}

func (p *publisher) recordDocumentationPR(ctx context.Context, pr pullRequest) error {
	if pr.State == "open" && p.state.PRNumber == 0 {
		state := p.state
		state.PRNumber, state.PRURL = pr.Number, pr.HTMLURL
		if err := p.saveState(ctx, state); err != nil {
			return err
		}
	}
	if pr.State == "open" && p.state.Status == "publishing" {
		const label = "documentation"
		if !slices.ContainsFunc(pr.Labels, func(l fixer.Label) bool { return strings.EqualFold(l.Name, label) }) {
			path := fmt.Sprintf("/issues/%d/labels", pr.Number)
			if err := p.client.Request(ctx, "POST", path, map[string][]string{"labels": {label}}, nil); err != nil {
				return fmt.Errorf("add documentation label to PR #%d: %w", pr.Number, err)
			}
		}
		if err := p.requestDocsReview(ctx, pr); err != nil {
			return fmt.Errorf("request documentation review on PR #%d: %w", pr.Number, err)
		}
	}
	return p.saveState(ctx, awaitingMerge(p.state, pr))
}

func (p *publisher) requestDocsReview(ctx context.Context, pr pullRequest) error {
	login, err := p.client.API.RepositoryVariable(ctx, "AGENT_DOCS_REVIEWER")
	if notFound(err) {
		return nil
	}
	if err != nil {
		return err
	}
	login = strings.TrimSpace(login)
	if login == "" {
		return nil
	}
	for _, user := range pr.RequestedReviewers {
		if strings.EqualFold(user.Login, login) {
			return nil
		}
	}
	path := fmt.Sprintf("/pulls/%d", pr.Number)
	reviews, err := p.client.API.List(ctx, path+"/reviews", "")
	if err != nil {
		return err
	}
	for _, raw := range reviews {
		var review struct {
			User        fixer.GitHubUser
			SubmittedAt string `json:"submitted_at"`
		}
		if err := json.Unmarshal(raw, &review); err != nil {
			return err
		}
		if review.SubmittedAt != "" && strings.EqualFold(review.User.Login, login) {
			return nil
		}
	}
	return p.client.Request(ctx, "POST", path+"/requested_reviewers", map[string][]string{"reviewers": {login}}, nil)
}

const awaitingMergeComment = "A documentation update is ready for review. The documentation task will complete after the pull request is merged."

func (state Publication) completedComment() string {
	if state.Decision == "needed" && state.PRNumber > 0 && (state.IssueComment == awaitingMergeComment || state.IssueComment == "") {
		return fmt.Sprintf("Documentation PR #%d was merged.", state.PRNumber)
	}
	return state.IssueComment
}

func awaitingMerge(state Publication, pr pullRequest) Publication {
	state.PRNumber, state.PRURL, state.Status = pr.Number, pr.HTMLURL, "awaiting-merge"
	if state.IssueComment == "" {
		state.IssueComment = awaitingMergeComment
	}
	return state
}

func (p *publisher) findDocumentationPR(ctx context.Context) (int, error) {
	owner, _, _ := strings.Cut(p.plan.Repository, "/")
	items, err := p.client.API.List(ctx, "/pulls?state=all&head="+url.QueryEscape(owner+":"+p.documentationBranch()), "")
	if err != nil || len(items) == 0 {
		return 0, err
	}
	if len(items) != 1 {
		return 0, fmt.Errorf("duplicate documentation pull requests")
	}
	var pr pullRequest
	if json.Unmarshal(items[0], &pr) != nil || pr.Number <= 0 {
		return 0, fmt.Errorf("invalid documentation PR response")
	}
	return pr.Number, nil
}

func (p *publisher) createDocumentationBranch(ctx context.Context) (string, error) {
	const action = "create-docs-branch"
	if err := p.begin(action); err != nil {
		return "", err
	}
	state := p.state
	before := state.BranchWrite
	state.BranchWrite = branchAttempted
	if err := p.saveState(ctx, state); err != nil {
		return "", err
	}
	if err := p.revalidateBeforePublicationWrite(ctx); err != nil {
		state.BranchWrite = before
		return "", errors.Join(err, p.saveState(ctx, state), p.journal(action, "skipped"))
	}
	requestErr := p.client.Request(ctx, "POST", "/git/refs", map[string]string{"ref": "refs/heads/" + state.Branch, "sha": state.CommitSHA}, nil)
	head, err := p.client.head(ctx, state.Branch)
	if notFound(err) && fixer.GitHubWriteRejected(requestErr) {
		state.BranchWrite = before
		return "", errors.Join(fmt.Errorf("documentation branch creation was rejected: %w", requestErr), p.saveState(ctx, state), p.journal(action, "rejected"))
	}
	if err != nil {
		return "", fmt.Errorf("branch creation result is uncertain: %v; readback: %w", requestErr, err)
	}
	if head != state.CommitSHA {
		return "", fmt.Errorf("branch readback differs")
	}
	return head, p.journal(action, "observed")
}

func (p *publisher) createDocumentationPR(ctx context.Context, title, body string) (int, error) {
	const action = "create-docs-pr"
	if err := p.begin(action); err != nil {
		return 0, err
	}
	state := p.state
	state.PRAttempted = true
	if err := p.saveState(ctx, state); err != nil {
		return 0, err
	}
	if err := p.revalidateBeforePublicationWrite(ctx); err != nil {
		state.PRAttempted = false
		return 0, errors.Join(err, p.saveState(ctx, state), p.journal(action, "skipped"))
	}
	requestErr := p.client.Request(ctx, "POST", "/pulls", map[string]any{"title": title, "body": body, "head": state.Branch, "base": p.plan.DefaultBranch, "draft": false}, nil)
	number, err := p.findDocumentationPR(ctx)
	if err != nil {
		return 0, err
	}
	if number == 0 {
		if fixer.GitHubWriteRejected(requestErr) {
			state.PRAttempted = false
			return 0, errors.Join(fmt.Errorf("documentation PR creation was rejected: %w", requestErr), p.saveState(ctx, state), p.journal(action, "rejected"))
		}
		return 0, fmt.Errorf("PR creation result is uncertain: %v", requestErr)
	}
	return number, p.journal(action, "observed")
}

func (p *publisher) revalidateBeforePublicationWrite(ctx context.Context) error {
	current, err := p.publicationBase(ctx)
	if err != nil {
		return err
	}
	if current.ProjectStatus != p.plan.Project.ReviewOptionID || current.IssueState != p.state.InitialIssueState {
		return fmt.Errorf("issue or project status changed during documentation publication")
	}
	return p.checkCompetingDocumentationPR(ctx, p.state.PRNumber)
}

const closingPrefix = `(?i)\b(?:close[sd]?|fix(?:es|ed)?|resolve[sd]?)(?:\s*:\s*|\s+)`

var closingKeyword = regexp.MustCompile(closingPrefix + `(?:#[0-9]+|[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+#[0-9]+|https://github\.com/[^\s]+/issues/[0-9]+)`)

func documentationLink(plan Plan) string {
	return fmt.Sprintf("Closes #%d\n\n%s", plan.IssueNumber, marker(plan))
}

var standaloneRelated = regexp.MustCompile(`(?m)^Related #[0-9]+[ \t]*$`)

func validateDocumentationPRBody(body string, plan Plan) error {
	body = strings.ReplaceAll(body, "\r\n", "\n")
	links := parseDocumentationLinks(body, plan)
	rest := strings.Join(links.prose, "\n")
	if links.count == 0 {
		return fmt.Errorf("missing documentation link to issue #%d", plan.IssueNumber)
	}
	if match := closingKeyword.FindString(rest); match != "" {
		return fmt.Errorf("documentation PR contains an unexpected issue-closing keyword %q, keep only the generated Closes #%d line", match, plan.IssueNumber)
	}
	if standaloneRelated.MatchString(rest) {
		return fmt.Errorf("documentation PR references a different issue")
	}
	if links.closing && !links.canonical {
		return fmt.Errorf("the generated Closes #%d line must precede the publication marker", plan.IssueNumber)
	}
	return nil
}
