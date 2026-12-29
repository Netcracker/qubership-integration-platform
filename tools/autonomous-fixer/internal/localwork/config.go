package localwork

import (
	"context"
	"encoding/json"
	"fmt"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"strings"

	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/checkrunner"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/doccycle"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/doctriage"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/experimentruntime"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/tasktriage"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/workcontext"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/workcycle"
)

type EngineeringTriage struct {
	Candidates     []tasktriage.Candidate `json:"candidates,omitempty"`
	DisableRouting bool                   `json:"disable_routing,omitempty"`
	CoverageAudit  string                 `json:"coverage_audit,omitempty"`
}

type DocumentationTriage struct {
	PacketPath string                   `json:"packet_path"`
	ReportPath string                   `json:"report_path"`
	Policy     *doctriage.RoutingPolicy `json:"policy,omitempty"`
}

type Config struct {
	AssignmentKind        AssignmentKind                   `json:"assignment_kind,omitempty"`
	Workflow              string                           `json:"workflow,omitempty"`
	Hosted                bool                             `json:"hosted,omitempty"`
	ReviewParallelism     int                              `json:"review_parallelism,omitempty"`
	ProductCheckBinary    string                           `json:"product_check_binary,omitempty"`
	StaticChecks          []checkrunner.Recipe             `json:"static_checks,omitempty"`
	ReviewProfile         *experimentruntime.Profile       `json:"review_profile,omitempty"`
	AuthorHelperProfile   *experimentruntime.Profile       `json:"author_helper_profile,omitempty"`
	EngineeringTriage     *EngineeringTriage               `json:"engineering_triage,omitempty"`
	DocumentationTriage   *DocumentationTriage             `json:"documentation_triage,omitempty"`
	ResumeFrom            string                           `json:"resume_from,omitempty"`
	ResumeMode            string                           `json:"resume_mode,omitempty"`
	TaskKind              string                           `json:"task_kind,omitempty"`
	Workspace             string                           `json:"workspace"`
	TaskDirectory         string                           `json:"task_directory"`
	OutputDirectory       string                           `json:"output_directory"`
	RuntimeBinary         string                           `json:"runtime_binary"`
	RuntimeVersion        string                           `json:"runtime_version"`
	Profile               experimentruntime.Profile        `json:"profile"`
	ModelCatalog          string                           `json:"model_catalog,omitempty"`
	LoginFile             string                           `json:"login_file,omitempty"`
	Context               workcontext.Selection            `json:"context"`
	TaskID                string                           `json:"task_id"`
	RequiredCriteria      []string                         `json:"required_criteria"`
	RequiredChecks        []workcycle.Check                `json:"required_checks"`
	RequiredConsumers     []string                         `json:"required_consumers"`
	RequiredCoverage      []workcycle.Coverage             `json:"required_coverage"`
	VerificationScenarios []workcycle.VerificationScenario `json:"verification_scenarios,omitempty"`
	EnvironmentID         string                           `json:"environment_id"`
	Environment           map[string]string                `json:"environment,omitempty"`
}

func Decode(reader io.Reader, value any) error {
	d := json.NewDecoder(reader)
	d.DisallowUnknownFields()
	if err := d.Decode(value); err != nil {
		return err
	}
	var extra any
	if err := d.Decode(&extra); err != io.EOF {
		return fmt.Errorf("expected one JSON value")
	}
	return nil
}

func writeJSON(path string, value any) error {
	b, err := json.MarshalIndent(value, "", "  ")
	if err != nil {
		return err
	}
	return writeAtomic(path, append(b, '\n'))
}

func writeAtomic(path string, data []byte) error {
	f, err := os.CreateTemp(filepath.Dir(path), ".write-*")
	if err != nil {
		return err
	}
	defer os.Remove(f.Name())
	_, err = f.Write(data)
	closeErr := f.Close()
	if err != nil {
		return err
	}
	if closeErr != nil {
		return closeErr
	}
	return os.Rename(f.Name(), path)
}

func Execute(ctx context.Context, cfg Config) (workcycle.Report, error) {
	if cfg.TaskKind == "documentation" {
		return RunDocumentation(ctx, cfg)
	}
	d, err := prepareEngineering(ctx, cfg)
	if err != nil {
		return workcycle.Report{}, err
	}
	return d.runNative(ctx)
}

func prepareEngineering(ctx context.Context, cfg Config) (*engineeringRun, error) {
	cfg.EngineeringTriage = nil
	if cfg.Workflow == "" {
		cfg.Workflow = "fix-issue"
	}
	if cfg.Workflow != "fix-issue" {
		return nil, fmt.Errorf("unsupported engineering workflow %q: use fix-issue or check out the original revision to replay an archived run", cfg.Workflow)
	}
	if cfg.ResumeFrom != "" {
		return nil, fmt.Errorf("fix-issue does not support cross-run resumption")
	}
	if cfg.DocumentationTriage != nil {
		return nil, fmt.Errorf("documentation triage requires a documentation task")
	}
	if cfg.Hosted {
		switch cfg.AssignmentKind {
		case initialFix, prRevision, ciRevision:
		default:
			return nil, fmt.Errorf("hosted engineering requires a fix, revision or ci-revision assignment")
		}
		if cfg.ReviewProfile == nil {
			return nil, fmt.Errorf("hosted engineering requires a review_profile")
		}
		if err := experimentruntime.ValidateHostedOpenCodeProfile(*cfg.ReviewProfile); err != nil {
			return nil, err
		}
	}
	if !cfg.Hosted && cfg.Profile.Runtime != "codex" {
		return nil, fmt.Errorf("fix-issue workflow requires Codex")
	}
	cfg.AuthorHelperProfile = nil
	cfg.ReviewParallelism = 0
	cfg.ProductCheckBinary = ""
	if cfg.ReviewProfile == nil {
		cfg.ReviewProfile = &experimentruntime.Profile{Runtime: "codex", Model: "gpt-6-luna", Effort: "xhigh"}
	}
	if err := cfg.validateRuntime(); err != nil {
		return nil, err
	}
	guideInfo, err := os.Stat(filepath.Join(cfg.Workspace, workcontext.EngineeringGuide))
	if err != nil {
		return nil, fmt.Errorf("read the engineering guide: %w", err)
	}
	if !guideInfo.Mode().IsRegular() {
		return nil, fmt.Errorf("the engineering guide must be a file: %s", workcontext.EngineeringGuide)
	}
	w, err := prepareWorkspace(ctx, cfg)
	if err != nil {
		return nil, err
	}
	return &engineeringRun{workspaceRun: w}, nil
}

func RunDocumentation(ctx context.Context, cfg Config) (workcycle.Report, error) {
	d, err := PrepareDocumentation(ctx, cfg)
	if err != nil {
		return workcycle.Report{}, err
	}
	if cfg.Hosted {
		return doccycle.RunAuthor(ctx, d.Request, d)
	}
	if d.resume != nil {
		if cfg.ResumeMode == "assessment" {
			return doccycle.ReplayNoChangeAssessment(ctx, d.Request, d, *d.resume)
		}
		return doccycle.ResumeVerification(ctx, d.Request, d, *d.resume)
	}
	return doccycle.Run(ctx, d.Request, d)
}

func PrepareDocumentation(ctx context.Context, cfg Config) (*DocumentationRun, error) {
	cfg.TaskKind = "documentation"
	if cfg.EngineeringTriage != nil {
		return nil, fmt.Errorf("engineering triage cannot replace documentation triage")
	}
	if cfg.ProductCheckBinary != "" || cfg.ReviewParallelism != 0 || cfg.AuthorHelperProfile != nil {
		return nil, fmt.Errorf("documentation does not support product_check_binary, review_parallelism, or author_helper_profile")
	}
	switch cfg.Workflow {
	case "", "staged", string(doccycle.AuthorStage):
	default:
		return nil, fmt.Errorf("%s workflow applies to engineering tasks", cfg.Workflow)
	}
	if cfg.Hosted {
		if cfg.Workflow == "staged" || cfg.ResumeFrom != "" || cfg.ReviewProfile != nil {
			return nil, fmt.Errorf("hosted documentation runs one author session with a fresh candidate")
		}
		cfg.Workflow = string(doccycle.AuthorStage)
	} else if cfg.Workflow == string(doccycle.AuthorStage) {
		return nil, fmt.Errorf("docs-author workflow requires hosted execution")
	}
	seenChecks := map[string]bool{}
	for _, recipe := range cfg.StaticChecks {
		if e := checkrunner.Validate(recipe); e != nil {
			return nil, e
		}
		if seenChecks[recipe.ID] {
			return nil, fmt.Errorf("duplicate static check %s", recipe.ID)
		}
		seenChecks[recipe.ID] = true
		matched := false
		for _, check := range cfg.RequiredChecks {
			matched = matched || (check.ID == recipe.ID && check.Scope == recipe.Scope)
		}
		if !matched {
			return nil, fmt.Errorf("static check %s is not a configured required check", recipe.ID)
		}
	}

	withoutRuntime := cfg.RuntimeBinary == "" && !cfg.Hosted && cfg.DocumentationTriage != nil && cfg.ResumeFrom == ""
	if !withoutRuntime {
		if err := cfg.validateRuntime(); err != nil {
			return nil, err
		}
	}
	packet, err := workcontext.BuildForKind(cfg.Workspace, cfg.TaskDirectory, cfg.Context, cfg.TaskKind)
	if err != nil {
		return nil, err
	}
	w, err := prepareWorkspace(ctx, cfg)
	if err != nil {
		return nil, err
	}
	d := &DocumentationRun{workspaceRun: w, Packet: packet}
	d.Request.Context = packet.Text
	for _, recipe := range cfg.StaticChecks {
		d.Request.ManagedChecks = append(d.Request.ManagedChecks, workcycle.Check{ID: recipe.ID, Scope: recipe.Scope})
	}
	if err := d.prepareDocumentationTriage(); err != nil {
		return nil, err
	}
	if withoutRuntime && d.Request.DocumentationEntry.Route != "docs-no-change" {
		return nil, fmt.Errorf("route %s requires a runtime configuration", d.Request.DocumentationEntry.Route)
	}
	if cfg.ResumeFrom != "" {
		if err := d.loadResume(ctx); err != nil {
			return nil, err
		}
	}
	if err := writeJSON(filepath.Join(d.Config.OutputDirectory, "context.json"), packet); err != nil {
		return nil, err
	}
	return d, nil
}

func (cfg Config) validateRuntime() error {
	if !filepath.IsAbs(cfg.RuntimeBinary) {
		return fmt.Errorf("runtime path must be absolute")
	}
	if cfg.Hosted {
		if err := experimentruntime.ValidateHostedOpenCodeProfile(cfg.Profile); err != nil {
			return err
		}
		if strings.TrimSpace(os.Getenv("OPENROUTER_API_KEY")) == "" {
			return fmt.Errorf("hosted execution requires OPENROUTER_API_KEY in the controller environment")
		}
	}
	if cfg.RuntimeVersion == "" {
		return fmt.Errorf("runtime_version is required")
	}
	if _, err := experimentruntime.BuildCommand(cfg.Profile, cfg.Workspace, ""); err != nil {
		return err
	}
	if cfg.ReviewProfile != nil {
		if cfg.ReviewProfile.Runtime != cfg.Profile.Runtime {
			return fmt.Errorf("review profile must use the configured runtime")
		}
		if _, err := experimentruntime.BuildCommand(*cfg.ReviewProfile, cfg.Workspace, ""); err != nil {
			return err
		}
	}

	return nil
}

func prepareWorkspace(ctx context.Context, cfg Config) (*workspaceRun, error) {
	for _, path := range []string{cfg.Workspace, cfg.TaskDirectory, cfg.OutputDirectory} {
		if !filepath.IsAbs(path) {
			return nil, fmt.Errorf("workspace, task, and output paths must be absolute")
		}
	}
	workspace, err := filepath.EvalSymlinks(cfg.Workspace)
	if err != nil {
		return nil, err
	}
	cfg.Workspace = workspace
	parent, err := filepath.EvalSymlinks(filepath.Dir(cfg.OutputDirectory))
	if err != nil {
		return nil, err
	}
	cfg.OutputDirectory = filepath.Join(parent, filepath.Base(cfg.OutputDirectory))
	if inside(cfg.Workspace, cfg.OutputDirectory) || inside(cfg.OutputDirectory, cfg.Workspace) || inside(cfg.OutputDirectory, cfg.TaskDirectory) {
		return nil, fmt.Errorf("output must be separate from the source and task directories")
	}
	for key := range cfg.Environment {
		if key == "HOME" || key == "CODEX_HOME" || strings.HasPrefix(key, "OPENCODE_") || strings.HasPrefix(key, "XDG_") ||
			key == "GITHUB_TOKEN" || key == "GH_TOKEN" || key == "GH_ACCESS_TOKEN" || key == "AGENT_PROJECT_TOKEN" || (cfg.Hosted && key == "OPENROUTER_API_KEY") {
			return nil, fmt.Errorf("environment key %s is controlled by the worker", key)
		}
	}
	task, err := os.ReadFile(filepath.Join(cfg.TaskDirectory, "task.md"))
	if err != nil {
		return nil, err
	}
	if len(strings.TrimSpace(string(task))) == 0 {
		return nil, fmt.Errorf("task.md is empty")
	}
	base, err := git(ctx, cfg.Workspace, "rev-parse", "HEAD")
	if err != nil {
		return nil, err
	}
	status, err := git(ctx, cfg.Workspace, "status", "--porcelain")
	if err != nil {
		return nil, err
	}
	if len(status) != 0 && cfg.ResumeFrom == "" {
		return nil, fmt.Errorf("use a clean, dedicated worktree for a new work cycle")
	}
	d := &workspaceRun{Config: cfg, base: strings.TrimSpace(string(base)), evidence: filepath.Join(cfg.OutputDirectory, "evidence")}
	d.Request = workcycle.Request{Kind: cfg.TaskKind, TaskID: cfg.TaskID, Task: string(task), RequiredCriteria: cfg.RequiredCriteria, RequiredChecks: cfg.RequiredChecks, RequiredConsumers: cfg.RequiredConsumers, RequiredCoverage: cfg.RequiredCoverage, VerificationScenarios: cfg.VerificationScenarios, EnvironmentID: cfg.EnvironmentID}
	if err = os.Mkdir(cfg.OutputDirectory, 0700); err != nil {
		return nil, err
	}
	if err := os.Mkdir(d.evidence, 0700); err != nil {
		return nil, err
	}
	// Credentials and caller environment are deliberately absent from the public input record.
	public := cfg
	public.LoginFile = ""
	public.Environment = nil
	if err := writeJSON(filepath.Join(cfg.OutputDirectory, "config.json"), public); err != nil {
		return nil, err
	}

	return d, nil
}

func inside(root, path string) bool {
	rel, err := filepath.Rel(root, path)
	return err == nil && rel != ".." && !strings.HasPrefix(rel, ".."+string(filepath.Separator))
}

func git(ctx context.Context, dir string, args ...string) ([]byte, error) {
	c := exec.CommandContext(ctx, "git", append([]string{"-c", "core.hooksPath=/dev/null", "-c", "core.fsmonitor=false"}, args...)...)
	c.Dir = dir
	c.Env = []string{"PATH=" + os.Getenv("PATH"), "HOME=/nonexistent", "GIT_CONFIG_NOSYSTEM=1", "GIT_CONFIG_GLOBAL=/dev/null", "GIT_TERMINAL_PROMPT=0"}
	out, err := c.CombinedOutput()
	if err != nil {
		return nil, fmt.Errorf("git %s: %w: %s", args[0], err, out)
	}
	return out, nil
}

func (c Config) ProfileForStage(stage workcycle.Stage) experimentruntime.Profile {
	if stage == doccycle.ReviewStage && c.ReviewProfile != nil {
		return *c.ReviewProfile
	}
	return c.Profile
}
