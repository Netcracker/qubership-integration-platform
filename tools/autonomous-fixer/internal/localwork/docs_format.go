package localwork

import (
	"bytes"
	"context"
	"fmt"
	"os"
	"path/filepath"

	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/experimentruntime"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/workcycle"
)

func (d *Driver) repairDocumentationFormat(ctx context.Context, cfg Config, stageDir, evidence string, env []string, stdout string) (workcycle.Response, error) {
	stream, err := os.ReadFile(stdout)
	if err != nil {
		return workcycle.Response{}, err
	}
	id, err := agentSessionID(stream, "opencode")
	if err != nil {
		return workcycle.Response{}, err
	}
	if id == "" {
		return workcycle.Response{}, fmt.Errorf("documentation author returned no session ID for format repair")
	}
	available, err := openCodeSessionAvailable(ctx, cfg, env, id)
	if err != nil {
		return workcycle.Response{}, fmt.Errorf("check documentation author session: %w", err)
	}
	if !available {
		return workcycle.Response{}, fmt.Errorf("documentation author session unavailable for format repair")
	}
	const prompt = "Your previous response could not be decoded as a single JSON object. Return the final documentation result as one JSON object with no surrounding text. Preserve the decision, claims, evidence paths, check results, and publication drafts from your completed work. Do not use tools, edit files, or repeat checks."
	cmd, err := experimentruntime.BuildCommand(cfg.Profile, cfg.Workspace, prompt)
	if err != nil {
		return workcycle.Response{}, err
	}
	cmd.Program = cfg.RuntimeBinary
	cmd.Args = append(cmd.Args[:len(cmd.Args)-2], "--session", id, "--", prompt)
	dir := filepath.Join(stageDir, "format-repair")
	if err := os.Mkdir(dir, 0700); err != nil {
		return workcycle.Response{}, err
	}
	return d.withImmutableDeclarationInputs(ctx, evidence, func(workcycle.Snapshot, map[string]string) (workcycle.Response, map[string]string, error) {
		process, err := experimentruntime.RunWithProgress(ctx, cmd, dir, env, nil, nil, experimentruntime.ProgressOptions{Runtime: "opencode", Stage: "docs-format-repair", LatestPath: filepath.Join(cfg.OutputDirectory, "runtime-progress.json")})
		if err != nil {
			return workcycle.Response{}, nil, err
		}
		stream, err := os.ReadFile(process.StdoutPath)
		if err != nil {
			return workcycle.Response{}, nil, err
		}
		continued, err := agentSessionID(stream, "opencode")
		if err != nil || continued != id {
			return workcycle.Response{}, nil, fmt.Errorf("runtime did not confirm the original documentation author session")
		}
		events, err := experimentruntime.ParseEvents(bytes.NewReader(stream), "opencode")
		if err != nil || !events.CompletionValid {
			return workcycle.Response{}, nil, fmt.Errorf("incomplete documentation format repair")
		}
		text, err := experimentruntime.FinalText(bytes.NewReader(stream), "opencode")
		if err != nil {
			return workcycle.Response{}, nil, err
		}
		response, err := decodeDocumentationResponse(text)
		return response, nil, err
	})
}
