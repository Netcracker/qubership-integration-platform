package localwork

import (
	"bufio"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"io/fs"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"time"

	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/agentsignature"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/experimentruntime"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/openrouterusage"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/workcycle"
)

type engineeringRun struct {
	*workspaceRun
	authorSessionID      string
	authorSessionRuntime string
	authorProfile        experimentruntime.Profile
	authorArchive        string
	reviewRefreshSocket  string
	reviewCalls          int
	callsBeforeRecovery  int
	reviewFailure        failedReview
	providerTrace        openrouterusage.Trace
}

func (d *engineeringRun) author(ctx context.Context, input workcycle.AgentAuthorRequest, submission *hostedSubmission, continuation string) (workcycle.AgentAuthorResult, error) {
	var result workcycle.AgentAuthorResult
	if d.authorArchive != "" && d.authorSessionID == "" {
		return result, fmt.Errorf("author repair cannot continue: the prior runtime emitted no explicit session ID; preserved work is in %s", d.authorArchive)
	}
	dir, evidence, err := d.newStep("author")
	if err != nil {
		return result, err
	}
	home := filepath.Join(d.Config.OutputDirectory, "author-home")
	if err = os.MkdirAll(home, 0700); err != nil {
		return result, err
	}
	if d.authorSessionID != "" && (d.authorSessionRuntime != d.Config.Profile.Runtime || d.authorProfile != d.Config.Profile) {
		return result, fmt.Errorf("author continuation requires the original runtime and profile")
	}
	prompt := d.nativeAuthorPrompt(evidence)
	if d.Config.Hosted && d.authorSessionID != "" {
		prompt = continuation
	}
	if err = writeJSON(filepath.Join(dir, "invocation.json"), input); err != nil {
		return result, err
	}
	var stop func()
	var submittedAtMillis int64
	if submission != nil {
		socket, closeSocket, err := startAuthorHelper(ctx, func(ctx context.Context, _ int, payload string) (string, error) {
			reply, err := submission.accept(payload, d.Config.AssignmentKind)
			if err == nil && submission.Outcome == "fixed" && !d.Config.AssignmentKind.needsDraft() {
				status, readErr := git(ctx, d.Config.Workspace, "status", "--porcelain", "--untracked-files=normal")
				if readErr != nil || len(status) == 0 {
					*submission = hostedSubmission{}
					if readErr != nil {
						return "", fmt.Errorf("could not check the revision checkout")
					}
					return "", fmt.Errorf("fixed requires a patch. For a verified unchanged head, submit no-change with evidence. Otherwise submit blocked")
				}
			}
			if err == nil {
				submittedAtMillis = time.Now().UnixMilli()
			}
			return reply, err
		})
		if err != nil {
			return result, err
		}
		stop = closeSocket
		if d.authorSessionID == "" {
			prompt += hostedReviewInstructions(d.reviewRefreshSocket)
		}
		prompt += hostedSubmissionInstructions(socket, d.Config.AssignmentKind)
	}
	priorSession := d.authorSessionID
	priorArchive := d.authorArchive
	text, err := d.runAuthor(ctx, dir, home, prompt, priorSession)
	if stop != nil {
		stop()
		if err == experimentruntime.ErrNoAssistantText && submission.Outcome != "fixed" {
			err = nil
		}
		if err == nil {
			d.verifyReviewOutcome(ctx, home, submission, submittedAtMillis, priorSession == "")
		}
		if submission.Outcome != "" && err == nil {
			receipt := map[string]string{"outcome": submission.Outcome}
			if priorSession != "" && priorArchive != "" {
				receipt["evidence_step"] = filepath.Base(priorArchive)
			}
			saveErr := writeJSON(filepath.Join(dir, "submitted-result.json"), receipt)
			err = errors.Join(err, saveErr)
		}
	}
	result.Text = text
	if err != nil {
		return result, err
	}
	controllerEvidence, err := d.agentControllerEvidence(dir)
	if err != nil {
		return result, err
	}
	summary := filepath.Join(controllerEvidence, "summary.md")
	if err = os.WriteFile(summary, []byte(text), 0600); err != nil {
		return result, err
	}
	if err = writeJSON(filepath.Join(dir, "evidence-sha256.json"), map[string]string{summary: bytesDigest([]byte(text))}); err != nil {
		return result, err
	}
	result.Evidence = []string{summary, evidence}
	return result, nil
}

func (d *engineeringRun) agentControllerEvidence(dir string) (string, error) {
	path := filepath.Join(d.evidence, "controller-"+filepath.Base(dir))
	if err := os.Mkdir(path, 0700); err != nil {
		return "", err
	}
	return path, nil
}

type resumedOpenCodeFailure string

func (e resumedOpenCodeFailure) Error() string { return string(e) }

func (d *engineeringRun) runAuthor(ctx context.Context, dir, home, prompt, session string) (string, error) {
	profile := d.Config.Profile
	if err := os.WriteFile(filepath.Join(dir, "prompt.txt"), []byte(prompt), 0600); err != nil {
		return "", err
	}
	if err := writeJSON(filepath.Join(dir, "profile.json"), profile); err != nil {
		return "", err
	}
	command, err := agentRuntimeCommand(d.Config, profile, prompt, filepath.Join(dir, "prompt.txt"), session)
	if err != nil {
		return "", err
	}
	if profile.Runtime == "codex" {
		configureNativeReviewers(&command, *d.Config.ReviewProfile)
	}
	progressPath := filepath.Join(d.Config.OutputDirectory, "runtime-progress.json")
	env, err := d.prepareRuntime(ctx, &command, profile, dir, home)
	if err != nil {
		return "", err
	}
	if profile.Runtime == "codex" {
		defer os.Remove(filepath.Join(home, ".codex", "auth.json"))
	}
	var providerUsage *openrouterusage.Recorder
	var stopRelay func()
	if d.Config.Hosted {
		providerUsage = &openrouterusage.Recorder{}
		relayURL, stop, e := startOpenRouterRelay(strings.TrimSpace(os.Getenv("OPENROUTER_API_KEY")), providerUsage, profile, *d.Config.ReviewProfile)
		if e != nil {
			return "", e
		}
		stopRelay = stop
		defer stopRelay()
		config, e := experimentruntime.HostedOpenCodeConfig(profile, *d.Config.ReviewProfile, d.Config.Workspace, relayURL, d.hostedReviewDirectory())
		if e != nil {
			return "", e
		}
		env = append(env, "OPENCODE_CONFIG_CONTENT="+config)
	}
	if err = writeJSON(filepath.Join(dir, "command.json"), command); err != nil {
		return "", err
	}
	process, runErr := experimentruntime.RunWithProgress(ctx, command, dir, env, nil, nil, experimentruntime.ProgressOptions{Runtime: profile.Runtime, Stage: "author", LatestPath: progressPath})
	archiveErr := writeJSON(filepath.Join(dir, "process.json"), process)
	if providerUsage != nil {
		stopRelay()
		trace := providerUsage.Trace()
		d.providerTrace.Requests = append(d.providerTrace.Requests, trace.Requests...)
		archiveErr = errors.Join(archiveErr,
			writeJSON(filepath.Join(d.Config.OutputDirectory, openrouterusage.Filename), d.providerTrace.Report()),
			writeJSON(filepath.Join(dir, openrouterusage.TraceFilename), trace),
		)
	}
	archiveErr = errors.Join(archiveErr, snapshotAgentHome(home, filepath.Join(dir, "home")))
	stream, readErr := os.ReadFile(process.StdoutPath)
	if readErr != nil {
		return "", errors.Join(runErr, archiveErr, readErr)
	}
	id, sessionErr := agentSessionID(stream, profile.Runtime)
	if sessionErr == nil {
		switch {
		case d.Config.Hosted && session != "" && id == "":
			sessionErr = fmt.Errorf("OpenCode did not confirm the requested author session")
		case id != "" && session != "" && session != id:
			sessionErr = fmt.Errorf("runtime continued a different author session")
		case id != "":
			d.authorSessionID, d.authorSessionRuntime, d.authorProfile = id, profile.Runtime, profile
		}
	}
	metadata := map[string]any{"runtime": profile.Runtime, "session_id": id, "continuation": session != "", "previous_archive": d.authorArchive, "native_home": home, "history": "cumulative native history; deduplicate requests across author turns by session and usage record"}
	if id == "" {
		metadata["continuation_warning"] = "The runtime emitted no explicit session ID. Completed author work is preserved; a repair requires a resumable session."
	}
	d.authorArchive = dir
	if sessionErr == nil {
		archiveErr = errors.Join(archiveErr, writeJSON(filepath.Join(d.Config.OutputDirectory, "author-session.json"), map[string]any{"session_id": d.authorSessionID, "runtime": profile.Runtime, "profile": profile, "native_home": home, "archive": dir}))
	}
	archiveErr = errors.Join(archiveErr, writeJSON(filepath.Join(dir, "session.json"), metadata))
	if d.Config.Hosted {
		observed, _ := agentsignature.ReadIdentity(dir, profile.Runtime)
		archiveErr = errors.Join(archiveErr, writeJSON(filepath.Join(dir, agentsignature.IdentityFilename), observed))
	}
	events, parseErr := experimentruntime.ParseEvents(strings.NewReader(string(stream)), profile.Runtime)
	d.reviewCalls += events.SubagentCalls
	archiveErr = errors.Join(archiveErr, writeJSON(filepath.Join(dir, "runtime-events.json"), events))
	text, finalErr := experimentruntime.FinalText(strings.NewReader(string(stream)), profile.Runtime)
	if d.Config.Hosted {
		text = sanitizeDiagnostic(text)
	}
	archiveErr = errors.Join(archiveErr, os.WriteFile(filepath.Join(dir, "response-raw.txt"), []byte(text), 0600))
	if _, exited := runErr.(*exec.ExitError); exited && d.Config.Hosted &&
		archiveErr == nil && parseErr == nil && events.MalformedLines == 0 && len(events.UnknownTypes) == 0 &&
		(finalErr == nil || finalErr == experimentruntime.ErrNoAssistantText) {
		if process.ExitCode == 1 && events.IsolatedTerminalForm && sessionErr == nil {
			return text, errUnansweredForm
		}
		if session != "" {
			if events.ProviderErrorType != "" {
				return text, resumedOpenCodeFailure("The model provider reported " + events.ProviderErrorType + " on the resumed turn.")
			}
			return text, resumedOpenCodeFailure(fmt.Sprintf("OpenCode exited with status %d on the resumed turn.", process.ExitCode))
		}
	}
	if err := errors.Join(runErr, archiveErr, parseErr, sessionErr); err != nil {
		return text, errors.Join(err, finalErr)
	}
	if finalErr != nil {
		if events.HasError || events.MalformedLines != 0 || len(events.UnknownTypes) != 0 {
			return text, fmt.Errorf("invalid runtime event stream: %w", finalErr)
		}
		return text, finalErr
	}
	if !events.CompletionValid {
		return text, fmt.Errorf("runtime did not produce a complete response")
	}
	return text, nil
}

func (d *engineeringRun) hostedAuthorSessionAvailable(ctx context.Context) (bool, error) {
	home := filepath.Join(d.Config.OutputDirectory, "author-home")
	env, err := d.environmentFor(home, d.Config.Profile)
	if err != nil {
		return false, err
	}
	return openCodeSessionAvailable(ctx, d.Config, env, d.authorSessionID)
}

func openCodeSessionAvailable(ctx context.Context, cfg Config, env []string, id string) (bool, error) {
	// OpenCode can create a session when --session names an ID absent from its store.
	command := exec.CommandContext(ctx, cfg.RuntimeBinary, "session", "list", "--standalone", "--format", "json")
	command.Dir, command.Env = cfg.Workspace, env
	output, err := command.Output()
	if err != nil {
		return false, err
	}
	var sessions []struct{ ID string }
	if err := json.Unmarshal(output, &sessions); err != nil {
		return false, err
	}
	for _, session := range sessions {
		if session.ID == id {
			return true, nil
		}
	}
	return false, nil
}

func agentRuntimeCommand(cfg Config, profile experimentruntime.Profile, prompt, promptPath, session string) (experimentruntime.Command, error) {
	cfg.Profile = profile
	agent := ""
	if cfg.Hosted {
		agent = experimentruntime.HostedOpenCodeAuthor
	}
	command, err := buildPromptCommand(cfg, prompt, promptPath, "Complete the assignment in the attached prompt.txt.", agent, session)
	if err != nil || profile.Runtime == "opencode" || session == "" {
		return command, err
	}
	// exec resume has its own CLI options; --cd, --sandbox, and --color belong to exec.
	args := []string{"--no-daemon", "exec", "resume", "--dangerously-bypass-approvals-and-sandbox"}
	for i := 2; i < len(command.Args)-1; i++ {
		switch command.Args[i] {
		case "--cd", "--sandbox", "--color":
			i++
		default:
			args = append(args, command.Args[i])
		}
	}
	command.Args = append(args, session, "-")
	return command, nil
}

func agentSessionID(stream []byte, runtime string) (string, error) {
	reader := bufio.NewReader(strings.NewReader(string(stream)))
	id := ""
	for {
		line, err := reader.ReadBytes('\n')
		var event struct {
			Type      string `json:"type"`
			ThreadID  string `json:"thread_id"`
			SessionID string `json:"sessionID"`
		}
		if len(line) > 0 && json.Unmarshal(line, &event) == nil {
			next := ""
			if runtime == "codex" && event.Type == "thread.started" {
				next = event.ThreadID
			} else if runtime == "opencode" {
				next = event.SessionID
			}
			if next != "" {
				if id != "" && id != next {
					return id, fmt.Errorf("runtime emitted conflicting session IDs")
				}
				id = next
			}
		}
		if err != nil {
			if err != io.EOF {
				return id, err
			}
			return id, nil
		}
	}
}

func snapshotAgentHome(source, target string) error {
	for _, name := range []string{".codex", filepath.Join("data", "opencode")} {
		root := filepath.Join(source, name)
		if _, err := os.Stat(root); os.IsNotExist(err) {
			continue
		}
		if err := filepath.WalkDir(root, func(path string, entry fs.DirEntry, err error) error {
			if err != nil {
				return err
			}
			if entry.Name() == "auth.json" || entry.Type()&os.ModeSymlink != 0 {
				return nil
			}
			rel, err := filepath.Rel(source, path)
			if err != nil {
				return err
			}
			dest := filepath.Join(target, rel)
			if entry.IsDir() {
				return os.MkdirAll(dest, 0700)
			}
			info, err := entry.Info()
			if err != nil || !info.Mode().IsRegular() {
				return err
			}
			data, err := os.ReadFile(path)
			if err != nil {
				return err
			}
			return os.WriteFile(dest, data, 0600)
		}); err != nil {
			return err
		}
	}
	return nil
}
