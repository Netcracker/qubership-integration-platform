package docgithub

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"net/http"

	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/docpacket"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/fixer"
)

type Client struct {
	API        *fixer.GitHubClient
	Repository string
	projectAPI *fixer.GitHubClient
	useOrgBot  bool
}

type ClientOptions struct {
	ProjectToken string
	UseOrgBot    bool
	HTTPClient   *http.Client
	BaseURL      string
}

func NewClient(repository, token string, options ClientOptions) (*Client, error) {
	api, err := fixer.NewGitHubClient(repository, token, options.HTTPClient, options.BaseURL)
	if err != nil {
		return nil, err
	}
	client := &Client{API: api, Repository: repository, useOrgBot: options.UseOrgBot}
	if !options.UseOrgBot {
		client.projectAPI = api
	} else if options.ProjectToken != "" {
		client.projectAPI, err = fixer.NewGitHubClient(repository, options.ProjectToken, options.HTTPClient, options.BaseURL)
		if err != nil {
			return nil, err
		}
	}
	return client, nil
}
func (c *Client) Request(ctx context.Context, method, path string, body, target any) error {
	return c.API.Request(ctx, method, path, body, target)
}
func (c *Client) GraphQL(ctx context.Context, query string, variables map[string]any, target any) error {
	return c.API.GraphQL(ctx, query, variables, target)
}
func (c *Client) projectGraphQL(ctx context.Context, query string, variables map[string]any, target any) error {
	if c.projectAPI == nil {
		return fmt.Errorf("organization bot mode requires AGENT_PROJECT_TOKEN")
	}
	return c.projectAPI.GraphQL(ctx, query, variables, target)
}

type Project struct {
	Number         int    `json:"number"`
	ID             string `json:"id"`
	ItemID         string `json:"item_id"`
	StatusFieldID  string `json:"status_field_id"`
	ReviewOptionID string `json:"review_option_id"`
	DoneOptionID   string `json:"done_option_id"`
	ReviewStatus   string `json:"review_status"`
	DoneStatus     string `json:"done_status"`
}
type SupplementalPR struct {
	Number   int    `json:"number"`
	MergeSHA string `json:"merge_sha"`
	Title    string `json:"title"`
	Excerpt  string `json:"excerpt,omitempty"`
}

type Plan struct {
	PacketSHA256         string                           `json:"packet_sha256,omitempty"`
	IssueState           string                           `json:"issue_state"`
	RequestID            string                           `json:"request_id,omitempty"`
	Version              string                           `json:"version"`
	ID                   string                           `json:"id"`
	Repository           string                           `json:"repository"`
	IssueNumber          int                              `json:"issue_number"`
	IssueNodeID          string                           `json:"issue_node_id"`
	IssueTitle           string                           `json:"issue_title"`
	IssueBodyHash        string                           `json:"issue_body_hash"`
	DefaultBranch        string                           `json:"default_branch"`
	BaseSHA              string                           `json:"base_sha"`
	Project              Project                          `json:"project"`
	SupplementalPRs      []SupplementalPR                 `json:"supplemental_prs,omitempty"`
	ImplementingPRs      []docpacket.PR                   `json:"implementing_prs"`
	Resolution           *IntakeResolution                `json:"resolution,omitempty"`
	RelatedDocumentation []docpacket.RelatedDocumentation `json:"related_documentation,omitempty"`
	RelationshipBasis    string                           `json:"relationship_basis,omitempty"`
}

func Digest(v any) string {
	b, _ := json.Marshal(v)
	h := sha256.Sum256(b)
	return hex.EncodeToString(h[:])
}
func (p Plan) Validate() error {
	id := p.ID
	p.ID = ""
	if p.Version != "docs-plan-v2" || (p.IssueState != "open" && p.IssueState != "closed") || p.Repository == "" || p.IssueNumber <= 0 || p.IssueNodeID == "" || p.IssueTitle == "" || p.IssueBodyHash == "" || len(p.BaseSHA) != 40 || p.DefaultBranch == "" || p.Project.ID == "" || p.Project.ItemID == "" || p.Project.StatusFieldID == "" || p.Project.ReviewOptionID == "" || p.Project.DoneOptionID == "" || id != Digest(p) {
		return fmt.Errorf("invalid documentation publication plan")
	}
	for _, pr := range p.SupplementalPRs {
		if len(p.ImplementingPRs) == 0 || p.hasChildReviews() || p.Resolution != nil || pr.Number <= 0 || !validCommitSHA.MatchString(pr.MergeSHA) {
			return fmt.Errorf("invalid supplemental PR #%d in documentation plan for issue #%d", pr.Number, p.IssueNumber)
		}
	}
	if p.RelationshipBasis != "" {
		basis, err := hex.DecodeString(p.RelationshipBasis)
		if err != nil || len(basis) != sha256.Size || len(p.RelatedDocumentation) != 0 ||
			(p.Resolution != nil && (p.Resolution.Kind != resolveDuplicate || Digest(p.Resolution) != Digest(compactResolution(p.Resolution)))) {
			return fmt.Errorf("invalid documentation relationship basis")
		}
	}
	if p.Resolution == nil {
		if len(p.ImplementingPRs) == 0 && !p.hasChildReviews() {
			return fmt.Errorf("documentation plan has no implementation or verified child reviews")
		}
		return nil
	}
	if p.IssueState != "closed" || len(p.ImplementingPRs) != 0 || len(p.RelatedDocumentation) != 0 {
		return fmt.Errorf("documentation intake resolution requires a closed issue")
	}
	switch p.Resolution.Kind {
	case resolveNotPlanned:
		if p.Resolution.Canonical == nil {
			return nil
		}
	case resolveDuplicate:
		canonical := p.Resolution.Canonical
		if canonical != nil && canonical.Issue > 0 && canonical.Issue != p.IssueNumber {
			if canonical.CommentID > 0 && canonical.PlanID != "" {
				return nil
			}
			if canonical.PullRequest > 0 && canonical.Decision == "needed" && validCommitSHA.MatchString(canonical.MergeSHA) {
				return nil
			}
		}
	}
	return fmt.Errorf("invalid documentation intake resolution")
}

type Current struct {
	IssueState    string `json:"issue_state"`
	ProjectStatus string `json:"project_status"`
	BaseSHA       string `json:"base_sha"`

	implementingPRs []docpacket.PR
}

func (c *Client) ActorIdentity(ctx context.Context) (fixer.GitHubUser, error) {
	var d struct {
		Viewer struct {
			Login      string
			DatabaseID int64 `json:"databaseId"`
		}
	}
	err := c.GraphQL(ctx, `query{viewer{login databaseId}}`, nil, &d)
	if err != nil {
		return fixer.GitHubUser{}, err
	}
	if d.Viewer.Login == "" || d.Viewer.DatabaseID <= 0 {
		return fixer.GitHubUser{}, fmt.Errorf("authenticated GitHub identity unavailable")
	}
	return fixer.GitHubUser{ID: d.Viewer.DatabaseID, Login: d.Viewer.Login}, nil
}
