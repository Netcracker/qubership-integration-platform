package workcycle

import "context"

type Stage string

const AuthorStage Stage = "author"

type Coverage struct {
	CriterionID string `json:"criterion_id"`
	Consumer    string `json:"consumer"`
}

type Request struct {
	ManagedChecks         []Check                `json:"managed_checks,omitempty"`
	DocumentationEntry    *DocumentationEntry    `json:"documentation_entry,omitempty"`
	Kind                  string                 `json:"kind,omitempty"`
	RequiredCoverage      []Coverage             `json:"required_coverage"`
	VerificationScenarios []VerificationScenario `json:"verification_scenarios,omitempty"`
	TaskID                string                 `json:"task_id"`
	Task                  string                 `json:"task"`
	Context               string                 `json:"context"`
	RequiredCriteria      []string               `json:"required_criteria"`
	RequiredChecks        []Check                `json:"required_checks"`
	RequiredConsumers     []string               `json:"required_consumers"`
	EnvironmentID         string                 `json:"environment_id"`
}
type Snapshot struct {
	FileHashes   map[string]string `json:"file_hashes,omitempty"`
	ID           string            `json:"id"`
	ChangedPaths []string          `json:"changed_paths"`
}
type Scenario struct {
	ID          string `json:"id"`
	CriterionID string `json:"criterion_id"`
	Consumer    string `json:"consumer"`
	Behavior    string `json:"behavior"`
	Procedure   string `json:"procedure"`
	Baseline    string `json:"baseline"`
}
type Check struct {
	ID    string `json:"id"`
	Scope string `json:"scope"`
}
type Contract struct {
	Scenarios []Scenario `json:"scenarios"`
	Checks    []Check    `json:"checks"`
	Risks     []string   `json:"risks"`
}
type CompatibilityRegression struct {
	Scenario        Scenario `json:"scenario"`
	BaselineResult  Result   `json:"baseline_result"`
	CandidateResult Result   `json:"candidate_result"`
}

type Finding struct {
	Compatibility *CompatibilityRegression `json:"compatibility,omitempty"`
	Location      string                   `json:"location"`
	ScenarioID    string                   `json:"scenario_id"`
	ID            string                   `json:"id"`
	Description   string                   `json:"description"`
	Evidence      []string                 `json:"evidence"`
}
type Question struct {
	Kind     string   `json:"kind"`
	Text     string   `json:"text"`
	Evidence []string `json:"evidence"`
	Needed   string   `json:"needed"`
}
type Result struct {
	ObservationIDs []string `json:"observation_ids,omitempty"`
	ProductTests   []string `json:"product_tests,omitempty"`
	ID             string   `json:"id"`
	Outcome        string   `json:"outcome"`
	Evidence       []string `json:"evidence"`
}
type Response struct {
	Narrative     string                 `json:"narrative,omitempty"`
	Assessment    *AgentAssessment       `json:"assessment,omitempty"`
	Handoff       *Handoff               `json:"handoff,omitempty"`
	Documentation *DocumentationDecision `json:"documentation,omitempty"`
	CandidateID   string                 `json:"candidate_id"`
	Contract      *Contract              `json:"contract,omitempty"`
	Findings      []Finding              `json:"findings,omitempty"`
	Question      *Question              `json:"question,omitempty"`
	Scenarios     []Result               `json:"scenarios,omitempty"`
	Checks        []Result               `json:"checks,omitempty"`
	EnvironmentID string                 `json:"environment_id,omitempty"`
	DataID        string                 `json:"data_id,omitempty"`
	Evidence      []string               `json:"evidence,omitempty"`
}

// Invocation contains stage inputs and measured results from earlier author stages.
type Invocation struct {
	PriorVerificationDataIDs []string               `json:"prior_verification_data_ids,omitempty"`
	Handoff                  []StageHandoff         `json:"handoff,omitempty"`
	StaticChecks             []Result               `json:"static_checks,omitempty"`
	ReviewDelta              *ReviewDelta           `json:"review_delta,omitempty"`
	PendingQuestion          *Question              `json:"pending_question,omitempty"`
	Routing                  []RoutingAdvice        `json:"routing,omitempty"`
	Documentation            *DocumentationDecision `json:"documentation,omitempty"`
	Request                  Request                `json:"request"`
	Stage                    Stage                  `json:"stage"`
	Contract                 *Contract              `json:"contract,omitempty"`
	Candidate                Snapshot               `json:"candidate"`
	Lens                     string                 `json:"lens,omitempty"`
	Findings                 []Finding              `json:"findings,omitempty"`
	BaselineDataID           string                 `json:"baseline_data_id,omitempty"`
}
type Observation struct {
	Stage       Stage    `json:"stage"`
	Lens        string   `json:"lens,omitempty"`
	Before      Snapshot `json:"before"`
	After       Snapshot `json:"after"`
	Declaration Response `json:"declaration"`
}
type ContractAdjustment struct {
	Kind     string   `json:"kind"`
	ID       string   `json:"id"`
	Before   string   `json:"before"`
	After    string   `json:"after"`
	Evidence []string `json:"evidence,omitempty"`
}

type PullRequestDraft struct {
	BreakingChanges    string `json:"breaking_changes,omitempty"`
	UserVisibleChanges string `json:"user_visible_changes,omitempty"`
	Title              string `json:"title"`
	Why                string `json:"why"`
	What               string `json:"what"`
	Verification       string `json:"verification"`
	EndToEnd           string `json:"end_to_end"`
	Reviewer           string `json:"reviewer,omitempty"`
}

type Report struct {
	PullRequest         *PullRequestDraft      `json:"pull_request,omitempty"`
	Warnings            []string               `json:"warnings,omitempty"`
	Workflow            string                 `json:"workflow,omitempty"`
	Summary             string                 `json:"summary,omitempty"`
	StaticCheckRuns     []StaticCheckRun       `json:"static_check_runs,omitempty"`
	ReviewDecisions     []ReviewDecision       `json:"review_decisions,omitempty"`
	ContractAdjustments []ContractAdjustment   `json:"contract_adjustments,omitempty"`
	Routing             []RoutingAdvice        `json:"routing,omitempty"`
	Documentation       *DocumentationDecision `json:"documentation,omitempty"`
	Request             Request                `json:"request"`
	Status              string                 `json:"status"`
	Contract            *Contract              `json:"contract,omitempty"`
	Candidate           Snapshot               `json:"candidate"`
	Observations        []Observation          `json:"observations"`
	Question            *Question              `json:"question,omitempty"`
	Error               string                 `json:"error,omitempty"`
	RejectionCode       string                 `json:"rejection_code,omitempty"`
}

type CommandRecipe struct {
	Purpose          string   `json:"purpose"`
	Argv             []string `json:"argv"`
	WorkingDirectory string   `json:"working_directory"`
	EnvironmentKeys  []string `json:"environment_keys"`
}

type Handoff struct {
	Recipes    []CommandRecipe `json:"recipes,omitempty"`
	Summary    string          `json:"summary"`
	Commands   []string        `json:"commands"`
	Deployment string          `json:"deployment"`
	Evidence   []string        `json:"evidence"`
}

type StageHandoff struct {
	Stage         Stage    `json:"stage"`
	CandidateID   string   `json:"candidate_id"`
	EnvironmentID string   `json:"environment_id,omitempty"`
	DataID        string   `json:"data_id,omitempty"`
	Results       []Result `json:"results,omitempty"`
	Evidence      []string `json:"evidence,omitempty"`
	Details       *Handoff `json:"details,omitempty"`
}

type StaticCheckRun struct {
	CandidateID string   `json:"candidate_id"`
	Results     []Result `json:"results"`
	Reused      []string `json:"reused,omitempty"`
}

type ReviewDelta struct {
	PreviousCandidateID string    `json:"previous_candidate_id"`
	ChangedPaths        []string  `json:"changed_paths"`
	Findings            []Finding `json:"findings,omitempty"`
}

type ReviewDecision struct {
	CandidateID string `json:"candidate_id"`
	Lens        string `json:"lens"`
	ReusedFrom  string `json:"reused_from,omitempty"`
	Reason      string `json:"reason"`
}

// Driver validates artifact references before returning declarations from Run.
type Driver interface {
	Snapshot(context.Context) (Snapshot, error)
	Run(context.Context, Invocation) (Response, error)
	Save(context.Context, Report) error
}

type DocumentationDecision struct {
	Decision         string     `json:"decision"`
	Reason           string     `json:"reason"`
	Summary          string     `json:"summary"`
	Claims           []DocClaim `json:"claims"`
	SeparateFindings []DocClaim `json:"separate_findings,omitempty"`
	PRTitle          string     `json:"pr_title,omitempty"`
	PRBody           string     `json:"pr_body,omitempty"`
	IssueComment     string     `json:"issue_comment,omitempty"`
}

type DocumentationEntry struct {
	Route    string                 `json:"route"`
	Decision *DocumentationDecision `json:"decision,omitempty"`
	Evidence []string               `json:"evidence,omitempty"`
}

type DocClaim struct {
	ID                    string   `json:"id"`
	Behavior              string   `json:"behavior"`
	Attribution           string   `json:"attribution"`
	NeedsChange           bool     `json:"needs_change"`
	SourceEvidence        []string `json:"source_evidence"`
	DocumentationEvidence []string `json:"documentation_evidence"`
	Action                string   `json:"action"`
}

// Successful reports that the engineering or documentation task reached its intended outcome.
func (r Report) Successful() bool {
	return r.Status == "verified" || r.Status == "docs-ready-for-pr" || r.Status == "docs-no-change"
}

type RoutingAdvice struct {
	CoverageCandidates      []string `json:"coverage_candidates,omitempty"`
	QuestionAction          string   `json:"question_action,omitempty"`
	QuestionActionCandidate string   `json:"question_action_candidate,omitempty"`
	ModuleCandidates        []string `json:"module_candidates,omitempty"`
	ReviewCandidates        []string `json:"review_candidates,omitempty"`
	ReadinessCandidate      string   `json:"readiness_candidate,omitempty"`
	RouteCandidate          string   `json:"route_candidate,omitempty"`
	Skills                  []string `json:"skills,omitempty"`
	Phase                   string   `json:"phase"`
	CandidateID             string   `json:"candidate_id"`
	Readiness               string   `json:"readiness,omitempty"`
	Route                   string   `json:"route,omitempty"`
	Modules                 []string `json:"modules,omitempty"`
	ExtraReviews            []string `json:"extra_reviews,omitempty"`
	DuplicateCandidates     []string `json:"duplicate_candidates,omitempty"`
	FailureKind             string   `json:"failure_kind,omitempty"`
	Evidence                string   `json:"evidence"`
}

type AgentAuthorRequest struct {
	Request   Request  `json:"request"`
	Candidate Snapshot `json:"candidate"`
}

type AgentAuthorResult struct {
	Text     string   `json:"text"`
	Evidence []string `json:"evidence"`
}

// Assessment is the independent checker's disposition, not an author's work report.
type AgentAssessment struct {
	Reassessment      *AgentAssessment     `json:"reassessment,omitempty"`
	CoverageValidated bool                 `json:"coverage_validated,omitempty"`
	CoverageAudit     *CoverageAudit       `json:"coverage_audit,omitempty"`
	Decision          string               `json:"decision"`
	Summary           string               `json:"summary"`
	Findings          []string             `json:"findings"`
	Evidence          []string             `json:"evidence,omitempty"`
	Coverage          []VerificationResult `json:"coverage,omitempty"`
}

type CoverageAudit struct {
	Mode        string            `json:"mode"`
	Assessments map[string]string `json:"assessments,omitempty"`
	Evidence    string            `json:"evidence,omitempty"`
	Error       string            `json:"error,omitempty"`
	Recheck     *AgentAssessment  `json:"recheck,omitempty"`
}

type VerificationScenario struct {
	Coverage
	ID          string `json:"id"`
	Description string `json:"description"`
}

type VerificationResult struct {
	CaseID      string                            `json:"case_id"`
	Observed    string                            `json:"observed"`
	Evidence    []string                          `json:"evidence"`
	References  []string                          `json:"references,omitempty"`
	Corrections []VerificationReferenceCorrection `json:"reference_corrections,omitempty"`
}

type VerificationReferenceCorrection struct {
	Original string `json:"original"`
	Resolved string `json:"resolved"`
}
