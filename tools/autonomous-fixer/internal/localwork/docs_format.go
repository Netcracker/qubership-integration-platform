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

func (d *DocumentationRun) repairDocumentationFormat(ctx context.Context, cfg Config, stageDir, evidence string, env []string, stdout string, initialErr error) (workcycle.Response, error) {
	prompt := fmt.Sprintf("The controller could not decode your documentation result.\n%s\nReturn the final documentation result as one JSON object with no surrounding text. Use {\"documentation\":{...},\"checks\":[...]} for an edit or {\"documentation\":{...}} for no_change. Put decision, reason, claims, and publication drafts inside documentation. Keep checks at the top level. Preserve the decision, claims, evidence paths, check results, and publication drafts from your completed work. Do not use tools, edit files, or repeat checks.", initialErr)
	return d.withImmutableDeclarationInputs(ctx, evidence, func(workcycle.Snapshot, map[string]string) (workcycle.Response, map[string]string, error) {
		text, err := continueDocumentationAuthor(ctx, cfg, stageDir, env, stdout, "format-repair", prompt)
		if err != nil {
			return workcycle.Response{}, nil, err
		}
		response, err := decodeDocumentationResponse(text)
		return response, nil, err
	})
}

func continueDocumentationAuthor(ctx context.Context, cfg Config, stageDir string, env []string, stdout, repair, prompt string) (string, error) {
	stream, err := os.ReadFile(stdout)
	if err != nil {
		return "", err
	}
	id, err := agentSessionID(stream, "opencode")
	if err != nil {
		return "", err
	}
	if id == "" {
		return "", fmt.Errorf("documentation author returned no session ID for %s", repair)
	}
	available, err := openCodeSessionAvailable(ctx, cfg, env, id)
	if err != nil {
		return "", fmt.Errorf("check documentation author session: %w", err)
	}
	if !available {
		return "", fmt.Errorf("documentation author session unavailable for %s", repair)
	}
	dir := filepath.Join(stageDir, repair)
	if err := os.Mkdir(dir, 0700); err != nil {
		return "", err
	}
	promptPath := filepath.Join(dir, "prompt.txt")
	if err := os.WriteFile(promptPath, []byte(prompt), 0600); err != nil {
		return "", err
	}
	cmd, err := buildPromptCommand(cfg, "", promptPath, "Follow the attached correction instructions and return the requested JSON object.", "", id)
	if err != nil {
		return "", err
	}
	process, err := experimentruntime.RunWithProgress(ctx, cmd, dir, env, nil, nil, experimentruntime.ProgressOptions{Runtime: "opencode", Stage: "docs-" + repair, LatestPath: filepath.Join(cfg.OutputDirectory, "runtime-progress.json")})
	if err != nil {
		return "", err
	}
	stream, err = os.ReadFile(process.StdoutPath)
	if err != nil {
		return "", err
	}
	continued, err := agentSessionID(stream, "opencode")
	if err != nil || continued != id {
		return "", fmt.Errorf("runtime did not confirm the original documentation author session")
	}
	events, err := experimentruntime.ParseEvents(bytes.NewReader(stream), "opencode")
	if err != nil || !events.CompletionValid {
		return "", fmt.Errorf("incomplete documentation %s", repair)
	}
	return experimentruntime.FinalText(bytes.NewReader(stream), "opencode")
}
