package localwork

import (
	"context"
	"encoding/json"
	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"sort"
	"strings"

	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/experimentruntime"
)

func (d *workspaceRun) newStep(stage string) (string, string, error) {
	d.step++
	dir := filepath.Join(d.Config.OutputDirectory, fmt.Sprintf("step-%04d-%s", d.step, stage))
	if err := os.Mkdir(dir, 0700); err != nil {
		return "", "", err
	}
	evidence := filepath.Join(d.evidence, filepath.Base(dir))
	if err := os.Mkdir(evidence, 0700); err != nil {
		return "", "", err
	}
	return dir, evidence, nil
}

func (d *workspaceRun) prepareRuntime(ctx context.Context, command *experimentruntime.Command, profile experimentruntime.Profile, dir, home string) ([]string, error) {
	env, err := d.environmentFor(home, profile)
	if err != nil {
		return nil, err
	}
	version := exec.CommandContext(ctx, command.Program, "--version")
	version.Env = env
	output, err := version.Output()
	if err != nil {
		return nil, fmt.Errorf("read runtime version: %w", err)
	}
	if strings.TrimSpace(string(output)) != d.Config.RuntimeVersion {
		return nil, fmt.Errorf("runtime version differs from the configured version")
	}
	if profile.Runtime == "codex" {
		selection, e := experimentruntime.PinCatalog(command, profile, d.Config.ModelCatalog, home)
		if e != nil {
			return nil, e
		}
		if err = writeJSON(filepath.Join(dir, "model-catalog.json"), selection); err != nil {
			return nil, err
		}
		if err = copyLogin(d.Config.LoginFile, filepath.Join(home, ".codex", "auth.json")); err != nil {
			return nil, err
		}
	}
	return env, nil
}

func runtimeCommand(cfg Config, prompt, promptPath string) (experimentruntime.Command, error) {
	return buildPromptCommand(cfg, prompt, promptPath, "Execute the complete stage assignment in the attached prompt.txt. Return the requested JSON object.", "", "")
}

func buildPromptCommand(cfg Config, prompt, promptPath, message, agent, session string) (experimentruntime.Command, error) {
	command, err := experimentruntime.BuildCommand(cfg.Profile, cfg.Workspace, prompt)
	if err != nil {
		return command, err
	}
	command.Program = cfg.RuntimeBinary
	if cfg.Profile.Runtime == "opencode" {
		command.Args = command.Args[:len(command.Args)-2]
		if agent != "" {
			command.Args = append(command.Args, "--agent", agent)
		}
		if session != "" {
			command.Args = append(command.Args, "--session", session)
		}
		command.Args = append(command.Args, "--file", promptPath, "--", message)
	}
	return command, nil
}

func (d *workspaceRun) environment(home string) ([]string, error) {
	return d.environmentFor(home, d.Config.Profile)
}
func (d *workspaceRun) environmentFor(home string, profile experimentruntime.Profile) ([]string, error) {
	values := map[string]string{"HOME": home, "CODEX_HOME": filepath.Join(home, ".codex"), "PATH": os.Getenv("PATH"), "LANG": "C.UTF-8", "XDG_CONFIG_HOME": filepath.Join(home, "config"), "XDG_DATA_HOME": filepath.Join(home, "data"), "XDG_CACHE_HOME": filepath.Join(home, "cache"), "OPENCODE_CONFIG_PROJECT_DISABLE": "1", "OPENCODE_DISABLE_CLAUDE_CODE": "1", "OPENCODE_CONFIG_DIR": filepath.Join(home, "config", "opencode")}
	shared := filepath.Join(d.Config.OutputDirectory, "build-cache")
	values["MAVEN_ARGS"] = "-Dmaven.repo.local=" + filepath.Join(shared, "maven") + " -Dgpg.skip=true"
	values["npm_config_cache"] = filepath.Join(shared, "npm")
	values["GOCACHE"] = filepath.Join(shared, "go-build")
	values["GOMODCACHE"] = filepath.Join(shared, "go-mod")
	for _, name := range []string{"JAVA_HOME", "DOCKER_HOST", "KUBECONFIG", "PLAYWRIGHT_BROWSERS_PATH", "GOCACHE", "GOMODCACHE", "MAVEN_ARGS", "NODE_OPTIONS", "JAVA_TOOL_OPTIONS", "npm_config_cache"} {
		if value := os.Getenv(name); value != "" {
			values[name] = value
		}
	}
	for k, v := range d.Config.Environment {
		values[k] = v
	}
	if profile.Runtime == "opencode" && !d.Config.Hosted {
		config, err := experimentruntime.OpenCodeConfig(profile, d.Config.Workspace)
		if err != nil {
			return nil, err
		}
		values["OPENCODE_CONFIG_CONTENT"] = config
	}
	keys := make([]string, 0, len(values))
	for k := range values {
		keys = append(keys, k)
	}
	sort.Strings(keys)
	var env []string
	for _, k := range keys {
		env = append(env, k+"="+values[k])
	}
	return env, nil
}

func copyLogin(source, dest string) error {
	if source == "" {
		return fmt.Errorf("Codex requires an explicit subscription login file")
	}
	data, err := os.ReadFile(source)
	if err != nil {
		return fmt.Errorf("cannot read the selected login file")
	}
	var auth struct {
		Mode   string          `json:"auth_mode"`
		APIKey *string         `json:"OPENAI_API_KEY"`
		Tokens json.RawMessage `json:"tokens"`
	}
	if json.Unmarshal(data, &auth) != nil || auth.Mode != "chatgpt" || len(auth.Tokens) == 0 || string(auth.Tokens) == "null" || (auth.APIKey != nil && *auth.APIKey != "") {
		return fmt.Errorf("the selected file is not a subscription login")
	}
	// The credential is copied only into this invocation's private home and removed on return.
	if err := os.MkdirAll(filepath.Dir(dest), 0700); err != nil {
		return err
	}
	return os.WriteFile(dest, data, 0600)
}
