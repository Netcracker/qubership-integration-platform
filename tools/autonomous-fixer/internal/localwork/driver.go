package localwork

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"slices"
	"strings"

	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/agentsignature"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/doccycle"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/docpacket"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/experimentruntime"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/openrouterusage"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/workcontext"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/workcycle"
)

type workspaceRun struct {
	Config           Config
	Request          workcycle.Request
	base, evidence   string
	step, checkpoint int
}

type DocumentationRun struct {
	*workspaceRun
	Packet          workcontext.Packet
	artifacts       map[string]string
	priorArtifacts  map[string]string
	priorEvidence   string
	resume          *workcycle.Report
	triageProofHash string
}

func (d *DocumentationRun) Run(ctx context.Context, inv workcycle.Invocation) (response workcycle.Response, err error) {
	if err = d.checkArtifacts(); err != nil {
		return response, err
	}
	if err = workcontext.Verify(d.Config.Workspace, d.Config.TaskDirectory, d.Packet); err != nil {
		return response, err
	}
	if inv.Request.Context != d.Packet.Text {
		return response, fmt.Errorf("invocation context differs from the prepared packet")
	}
	dir, stepEvidence, err := d.newStep(string(inv.Stage))
	if err != nil {
		return response, err
	}
	home := filepath.Join(dir, "home")
	if err = os.Mkdir(home, 0700); err != nil {
		return response, err
	}
	prompt := documentationPrompt(inv, stepEvidence, d.base)
	if d.Config.Context.AttachmentsAsFiles && inv.Stage == doccycle.AuthorStage && d.Config.DocumentationTriage != nil {
		triage := d.Config.DocumentationTriage
		paths := fmt.Sprintf("The working directory is the source checkout. Use absolute paths in file tools. Read the issue packet at %q and the Jev report at %q.", d.taskPath(triage.PacketPath), d.taskPath(triage.ReportPath))
		if slices.Contains(d.Config.Context.Attachments, "plan.json") {
			paths += ` Read the plan at "$DOCS_TASK/plan.json".`
		}
		prompt = paths + ` In shell commands, use "$DOCS_TASK" for the attachment directory and "$DOCS_ROUTING" for the routing summary.` + "\n\n" + prompt
	} else if d.Config.Context.AttachmentsAsFiles {
		prompt += fmt.Sprintf("\nTask attachment directory: %q. Search the selected attachments here for relevant sections.\n", d.Config.TaskDirectory)
	}
	if err = os.WriteFile(filepath.Join(dir, "prompt.txt"), []byte(prompt), 0600); err != nil {
		return response, err
	}
	if err = writeJSON(filepath.Join(dir, "invocation.json"), inv); err != nil {
		return response, err
	}
	runtimeConfig := d.Config
	runtimeConfig.Profile = d.Config.ProfileForStage(inv.Stage)
	if err = writeJSON(filepath.Join(dir, "profile.json"), runtimeConfig.Profile); err != nil {
		return response, err
	}
	command, err := runtimeCommand(runtimeConfig, prompt, filepath.Join(dir, "prompt.txt"))
	if err != nil {
		return response, err
	}
	env, err := d.prepareRuntime(ctx, &command, runtimeConfig.Profile, dir, home)
	if err != nil {
		return response, err
	}
	if runtimeConfig.Profile.Runtime == "codex" {
		defer os.Remove(filepath.Join(home, ".codex", "auth.json"))
	}
	if inv.Stage == doccycle.AuthorStage {
		docsEnv, err := prepareDocumentationEnvironment(dir, d.Config.Workspace, stepEvidence)
		if err != nil {
			return response, err
		}
		env = append(env, docsEnv...)
		env = append(env, "DOCS_TASK="+d.Config.TaskDirectory)
		if d.Config.DocumentationTriage != nil {
			env = append(env, "DOCS_ROUTING="+filepath.Join(d.Config.OutputDirectory, "routing.json"))
		}
	}
	var stopRelay func()
	var providerUsage openrouterusage.Recorder
	if d.Config.Hosted {
		relayURL, stop, relayErr := startOpenRouterRelay(strings.TrimSpace(os.Getenv("OPENROUTER_API_KEY")), &providerUsage, runtimeConfig.Profile)
		if relayErr != nil {
			return response, relayErr
		}
		stopRelay = stop
		config, configErr := experimentruntime.HostedDocumentationOpenCodeConfig(runtimeConfig.Profile, d.Config.Workspace, relayURL)
		if configErr != nil {
			stopRelay()
			return response, configErr
		}
		env = append(env, "OPENCODE_CONFIG_CONTENT="+config)
		defer func() {
			stopRelay()
			trace := providerUsage.Trace()
			for _, r := range trace.Requests {
				if r.Outcome != "completed" {
					fmt.Fprintf(os.Stderr, "OpenRouter request %d: outcome=%s http_status=%d stream=%s provider_error_code=%d\n", r.Sequence, r.Outcome, r.HTTPStatus, r.StreamOutcome, r.ProviderErrorCode)
				}
			}
			observed, _ := agentsignature.ReadIdentity(dir, runtimeConfig.Profile.Runtime)
			err = errors.Join(err,
				writeJSON(filepath.Join(d.Config.OutputDirectory, openrouterusage.Filename), trace.Report()),
				writeJSON(filepath.Join(dir, openrouterusage.TraceFilename), trace),
				writeJSON(filepath.Join(dir, agentsignature.IdentityFilename), observed),
			)
		}()
	}
	process, runErr := experimentruntime.RunWithProgress(ctx, command, dir, env, nil, nil, experimentruntime.ProgressOptions{Runtime: runtimeConfig.Profile.Runtime, Stage: string(inv.Stage), LatestPath: filepath.Join(d.Config.OutputDirectory, "runtime-progress.json")})

	if err = writeJSON(filepath.Join(dir, "process.json"), process); err != nil {
		return response, err
	}
	if runErr != nil {
		return response, runErr
	}
	f, err := os.Open(process.StdoutPath)
	if err != nil {
		return response, err
	}
	events, parseErr := experimentruntime.ParseEvents(f, d.Config.Profile.Runtime)
	f.Close()
	if parseErr != nil {
		return response, parseErr
	}
	if err = writeJSON(filepath.Join(dir, "runtime-events.json"), events); err != nil {
		return response, err
	}
	if !events.CompletionValid {
		return response, fmt.Errorf("runtime did not produce a complete response")
	}
	f, err = os.Open(process.StdoutPath)
	if err != nil {
		return response, err
	}
	final, finalErr := experimentruntime.FinalText(f, d.Config.Profile.Runtime)
	f.Close()
	if finalErr != nil {

		return response, finalErr
	}
	canRepairDocumentation := inv.Stage == doccycle.AuthorStage && runtimeConfig.Profile.Runtime == "opencode"
	response, err = decodeDocumentationResponse(final)
	var typeErr *json.UnmarshalTypeError
	if err != nil && canRepairDocumentation && (!json.Valid([]byte(final)) || errors.As(err, &typeErr)) {
		canRepairDocumentation = false
		response, err = d.repairDocumentationFormat(ctx, runtimeConfig, dir, stepEvidence, env, process.StdoutPath, err)
	}
	if err != nil {
		decodeErr := fmt.Errorf("decode stage result: %w", err)
		return response, doccycle.Reject(doccycle.RejectedResultFormat, decodeErr)
	}
	if err = writeJSON(filepath.Join(dir, "response.json"), response); err != nil {
		return response, err
	}
	if inv.Stage == doccycle.AuthorStage {
		omitSilentCheckOutput(response.Checks, stepEvidence)
	}
	echo := response.CandidateID
	response = normalizeDocumentationResponse(response, inv.Candidate.ID)
	if err = writeJSON(filepath.Join(dir, "response-binding.json"), map[string]any{"candidate_id": inv.Candidate.ID, "model_echo": echo, "context_sha256": d.Packet.SHA256, "binding": "controller-owned synchronous invocation; source snapshot checked before and after", "evidence_binding": "references supplied by this invocation and checked against its evidence directory"}); err != nil {
		return response, err
	}
	if err = writeJSON(filepath.Join(dir, "response-bound.json"), response); err != nil {
		return response, err
	}

	err = d.verifyArtifacts(response, stepEvidence)
	if canRepairDocumentation && repairableDocumentationEvidence(err) {
		response, err = d.repairDocumentationEvidence(ctx, runtimeConfig, dir, stepEvidence, env, process.StdoutPath, response, err)
	}
	if err != nil {
		return response, err
	}
	if err = workcontext.Verify(d.Config.Workspace, d.Config.TaskDirectory, d.Packet); err != nil {
		return response, err
	}
	if err = writeJSON(filepath.Join(dir, "evidence-sha256.json"), d.artifacts); err != nil {
		return response, err
	}
	if inv.Stage == doccycle.AuthorStage && response.Question == nil && response.Documentation != nil && response.Documentation.Decision == "needed" {
		page, err := d.addedHelpPage(ctx)
		if err != nil {
			return response, err
		}
		if page != "" {
			response.Question = &workcycle.Question{
				Kind:     "needs-human",
				Text:     fmt.Sprintf("Where should the guidance proposed for %s go?", page),
				Needed:   "Name an existing help page in the issue description or create the new page before retrying.",
				Evidence: response.Evidence,
			}
		}
	}
	return response, nil
}

func (d *DocumentationRun) addedHelpPage(ctx context.Context) (string, error) {
	added, err := git(ctx, d.Config.Workspace, "diff", "--no-renames", "--name-only", "--diff-filter=A", "-z", d.base, "--", "help/docs")
	if err != nil {
		return "", err
	}
	untracked, err := git(ctx, d.Config.Workspace, "ls-files", "-z", "--others", "--exclude-standard", "--", "help/docs")
	if err != nil {
		return "", err
	}
	for _, name := range strings.Split(string(added)+string(untracked), "\x00") {
		if docpacket.IsHelpPage(name) {
			return name, nil
		}
	}
	return "", nil
}

func decodeDocumentationResponse(raw string) (workcycle.Response, error) {
	raw, _ = unwrapJSONFence(raw)
	raw = strings.TrimSpace(raw)
	if !strings.HasPrefix(raw, "{") {
		return workcycle.Response{}, errors.New("expected a documentation result object")
	}
	var wire struct {
		workcycle.Response
		RootComment json.RawMessage `json:"issue_comment"`
	}
	dec := json.NewDecoder(strings.NewReader(raw))
	dec.DisallowUnknownFields()
	if err := dec.Decode(&wire); err != nil {
		return workcycle.Response{}, err
	}
	if tail := strings.TrimSpace(raw[dec.InputOffset():]); tail != "" && tail != "}" && tail != raw[:dec.InputOffset()] {
		return workcycle.Response{}, errors.New("expected one JSON value")
	}
	if wire.RootComment == nil {
		return wire.Response, nil
	}
	doc := wire.Documentation
	if doc == nil || doc.Decision != "no_change" {
		return workcycle.Response{}, errors.New("top-level issue_comment requires a no_change documentation decision")
	}
	var comment string
	if err := json.Unmarshal(wire.RootComment, &comment); err != nil {
		return workcycle.Response{}, fmt.Errorf("decode top-level issue_comment: %w", err)
	}
	if strings.TrimSpace(comment) == "" {
		return workcycle.Response{}, errors.New("top-level issue_comment must contain a nonempty string")
	}
	if doc.IssueComment != "" && doc.IssueComment != comment {
		return workcycle.Response{}, errors.New("conflicting issue_comment values in documentation result")
	}
	doc.IssueComment = comment
	return wire.Response, nil
}

func normalizeDocumentationResponse(r workcycle.Response, candidate string) workcycle.Response {
	r.CandidateID = candidate
	refs := append([]string{}, r.Evidence...)
	if r.Documentation != nil {
		for _, claims := range [][]workcycle.DocClaim{r.Documentation.Claims, r.Documentation.SeparateFindings} {
			for _, c := range claims {
				refs = append(refs, c.SourceEvidence...)
				refs = append(refs, c.DocumentationEvidence...)
			}
		}
	}
	for _, c := range r.Checks {
		refs = append(refs, c.Evidence...)
	}
	for _, f := range r.Findings {
		refs = append(refs, f.Evidence...)
	}
	if r.Question != nil {
		refs = append(refs, r.Question.Evidence...)
	}
	r.Evidence = nil
	seen := map[string]bool{}
	for _, ref := range refs {
		if !seen[ref] {
			r.Evidence = append(r.Evidence, ref)
			seen[ref] = true
		}
	}
	return r
}

func (d *DocumentationRun) verifyArtifacts(response workcycle.Response, outputDir string) error {
	var refs []string
	for _, list := range evidenceLists(&response) {
		refs = append(refs, (*list)...)
	}
	if d.artifacts == nil {
		d.artifacts = map[string]string{}
	}
	for _, ref := range refs {
		path, err := resolveEvidenceFile(ref, outputDir)
		if err != nil {
			return err
		}
		data, err := os.ReadFile(path)
		if err != nil {
			return err
		}
		sum := sha256.Sum256(data)
		digest := hex.EncodeToString(sum[:])
		if previous, exists := d.artifacts[path]; exists && previous != digest {
			return fmt.Errorf("previously recorded evidence changed: %s", path)
		}
		d.artifacts[path] = digest
	}
	return d.checkArtifacts()
}

func resolveEvidenceFile(ref, outputDir string) (string, error) {
	if !filepath.IsAbs(ref) {
		return "", doccycle.Reject(doccycle.RejectedEvidenceRelative, fmt.Errorf("evidence path must be absolute: %s", ref))
	}
	path, err := filepath.EvalSymlinks(ref)
	if err != nil {
		if os.IsNotExist(err) {
			return "", doccycle.Reject(doccycle.RejectedEvidenceMissing, fmt.Errorf("evidence file is missing: %q: %w", ref, err))
		}
		return "", fmt.Errorf("resolve evidence path %q: %w", ref, err)
	}
	if !inside(outputDir, path) {
		return "", doccycle.Reject(doccycle.RejectedEvidenceScope, errors.New("result evidence must be produced by the current invocation"))
	}
	info, err := os.Stat(path)
	if err != nil {
		return "", fmt.Errorf("inspect evidence file %q: %w", ref, err)
	}
	if !info.Mode().IsRegular() {
		return "", doccycle.Reject(doccycle.RejectedEvidenceFileType, fmt.Errorf("evidence path is not a regular file: %q", ref))
	}
	if info.Size() == 0 {
		return "", doccycle.Reject(doccycle.RejectedEvidenceEmpty, fmt.Errorf("evidence file is empty: %q", ref))
	}
	return path, nil
}

func (d *DocumentationRun) checkArtifacts() error {
	for _, group := range []struct {
		root      string
		artifacts map[string]string
	}{{d.evidence, d.artifacts}, {d.priorEvidence, d.priorArtifacts}} {
		for path, expected := range group.artifacts {
			resolved, err := filepath.EvalSymlinks(path)
			if err != nil || !inside(group.root, resolved) {
				return fmt.Errorf("recorded evidence disappeared or escaped: %s", path)
			}
			sum, err := hashEvidence(resolved, io.Discard)
			if err != nil {
				return err
			}
			if sum != expected {
				return fmt.Errorf("recorded evidence changed: %s", path)
			}
		}
	}
	return nil
}

func bytesDigest(b []byte) string { h := sha256.Sum256(b); return hex.EncodeToString(h[:]) }

func hashEvidence(path string, dest io.Writer) (string, error) {
	file, err := os.Open(path)
	if err != nil {
		return "", err
	}
	defer file.Close()
	hash := sha256.New()
	if _, err = io.Copy(io.MultiWriter(hash, dest), file); err != nil {
		return "", err
	}
	return hex.EncodeToString(hash.Sum(nil)), nil
}

func (d *DocumentationRun) Save(ctx context.Context, report workcycle.Report) error {
	var validationErr error
	if report.Successful() {
		if err := d.checkArtifacts(); err != nil {
			validationErr = err
		}
		current, err := d.Snapshot(ctx)
		if err != nil {
			validationErr = err
		} else if current.ID != report.Candidate.ID {
			validationErr = fmt.Errorf("candidate changed before saving the final report")
			if report.Workflow == string(doccycle.AuthorStage) {
				validationErr = doccycle.Reject(doccycle.RejectedSnapshotMismatch, validationErr)
			}
		}
		if err := workcontext.Verify(d.Config.Workspace, d.Config.TaskDirectory, d.Packet); err != nil {
			validationErr = err
		}
	}
	if validationErr == nil && report.Successful() {
		validationErr = d.saveReceipt(ctx, report)
	}
	if validationErr != nil {
		report.Status = "rejected"
		report.Error = validationErr.Error()
		report.RejectionCode = doccycle.RejectionCodeOf(validationErr)
	}
	return errors.Join(validationErr, d.saveReport(report))
}

func (d *workspaceRun) saveReport(report workcycle.Report) error {
	d.checkpoint++
	path := filepath.Join(d.Config.OutputDirectory, fmt.Sprintf("checkpoint-%04d.json", d.checkpoint))
	if err := writeJSON(path, report); err != nil {
		return err
	}
	return writeJSON(filepath.Join(d.Config.OutputDirectory, "report.json"), report)
}

func (d *DocumentationRun) saveReceipt(ctx context.Context, report workcycle.Report) error {
	if report.Documentation != nil {
		if err := d.saveDocumentationDraft(ctx, report); err != nil {
			return err
		}
	}
	data, err := json.MarshalIndent(report, "", "  ")
	if err != nil {
		return err
	}
	sum := sha256.Sum256(append(data, '\n'))
	return writeJSON(filepath.Join(d.Config.OutputDirectory, "receipt.json"), struct {
		ContextSHA256 string            `json:"context_sha256"`
		ReportSHA256  string            `json:"report_sha256"`
		CandidateID   string            `json:"candidate_id"`
		Evidence      map[string]string `json:"evidence_sha256"`
		PriorEvidence map[string]string `json:"prior_evidence_sha256,omitempty"`
	}{d.Packet.SHA256, hex.EncodeToString(sum[:]), report.Candidate.ID, d.artifacts, d.priorArtifacts})
}

func (d *DocumentationRun) saveDocumentationDraft(ctx context.Context, report workcycle.Report) error {
	doc := report.Documentation
	draft := map[string]any{"mode": "local-draft", "task_id": report.Request.TaskID, "status": report.Status, "candidate_id": report.Candidate.ID, "decision": doc.Decision, "reason": doc.Reason, "separate_findings": doc.SeparateFindings, "issue_comment": doc.IssueComment, "github_effects_executed": false, "documentation_entry": report.Request.DocumentationEntry}
	if report.Status == "docs-no-change" {
		draft["proposed_actions"] = []string{"post evidence-backed issue comment", "close issue only if still open and decision remains current", "set project status Done after confirmed completion"}
	} else {
		draft["pr_title"] = doc.PRTitle
		draft["pr_body"] = doc.PRBody
		draft["proposed_actions"] = []string{"publish a documentation-only pull request", "wait for human merge", "revalidate source issue and documentation basis before completion"}
		patch, err := git(ctx, d.Config.Workspace, "diff", "--binary", "--no-ext-diff", "--no-textconv", d.base, "--")
		if err != nil {
			return err
		}
		if err := os.WriteFile(filepath.Join(d.Config.OutputDirectory, "candidate.patch"), patch, 0600); err != nil {
			return err
		}
		for _, name := range report.Candidate.ChangedPaths {
			source := filepath.Join(d.Config.Workspace, name)
			info, err := os.Lstat(source)
			if os.IsNotExist(err) {
				continue
			}
			if err != nil {
				return err
			}
			if !info.Mode().IsRegular() {
				return fmt.Errorf("documentation candidate contains a nonregular file: %s", name)
			}
			data, err := os.ReadFile(source)
			if err != nil {
				return err
			}
			dest := filepath.Join(d.Config.OutputDirectory, "candidate-files", name)
			if err := os.MkdirAll(filepath.Dir(dest), 0700); err != nil {
				return err
			}
			if err := os.WriteFile(dest, data, 0600); err != nil {
				return err
			}
		}
		draft["changed_paths"] = report.Candidate.ChangedPaths
	}
	return writeJSON(filepath.Join(d.Config.OutputDirectory, "delivery-draft.json"), draft)
}
