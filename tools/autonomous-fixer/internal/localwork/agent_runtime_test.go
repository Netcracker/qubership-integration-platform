package localwork

import (
	"context"
	"encoding/json"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/experimentruntime"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/workcycle"
)

func agentFixture(t *testing.T) Config {
	t.Helper()
	cfg := fixture(t)
	binary, err := os.Executable()
	if err != nil {
		t.Fatal(err)
	}
	script := "#!/bin/sh\nif [ \"$1\" = '--version' ]; then echo 'fixture runtime'; exit 0; fi\nexec '" + strings.ReplaceAll(binary, "'", "'\\''") + "' -test.run=TestAgentRuntimeHelper -- \"$@\"\n"
	if err = os.WriteFile(cfg.RuntimeBinary, []byte(script), 0700); err != nil {
		t.Fatal(err)
	}
	cfg.Environment["QIP_AGENT_HELPER"] = "1"
	return cfg
}

func TestAgentRuntimeHelper(t *testing.T) {
	if os.Getenv("QIP_AGENT_HELPER") != "1" {
		return
	}
	_, err := io.ReadAll(os.Stdin)
	if err != nil {
		os.Exit(3)
	}
	if path := os.Getenv("QIP_AGENT_SUMMARY_PATH"); path != "" {
		if os.WriteFile(path, []byte("Agent observations that the controller must preserve."), 0600) != nil {
			os.Exit(8)
		}
	}
	home := os.Getenv("HOME")
	id := "author-session-123"
	resumed := false
	for _, arg := range os.Args {
		resumed = resumed || arg == "resume"
	}
	value := "candidate"
	if resumed {
		value = "repaired"
	}
	if os.WriteFile("engine/code.txt", []byte(value), 0600) != nil {
		os.Exit(4)
	}
	journal := filepath.Join(home, ".codex", "sessions", "author.jsonl")
	if os.MkdirAll(filepath.Dir(journal), 0700) != nil {
		os.Exit(5)
	}
	f, err := os.OpenFile(journal, os.O_WRONLY|os.O_APPEND|os.O_CREATE, 0600)
	if err != nil {
		os.Exit(6)
	}
	_, _ = fmt.Fprintf(f, "session %s resumed=%t\n", id, resumed)
	_ = f.Close()
	if os.Getenv("QIP_AGENT_NO_SESSION") != "1" {
		_ = json.NewEncoder(os.Stdout).Encode(map[string]any{"type": "thread.started", "thread_id": id})
	}
	text := "Fixed the consumer. Original image: /original/issue.png. Preflight: /external/preflight.json. Evidence: https://example.test/report\nNo structured response is needed."
	if outcome := os.Getenv("QIP_AGENT_OUTCOME"); outcome != "" {
		text += "\nOutcome: " + outcome
	}
	_ = json.NewEncoder(os.Stdout).Encode(map[string]any{"type": "item.completed", "item": map[string]string{"type": "agent_message", "text": text}})
	if os.Getenv("QIP_AGENT_FAILED") == "1" {
		fmt.Println(`{"type":"turn.failed","error":{"message":"native failure"}}`)
		os.Exit(7)
	}
	if os.Getenv("QIP_AGENT_INCOMPLETE") != "1" {
		fmt.Println(`{"type":"turn.completed"}`)
	}
	os.Exit(0)
}

func TestAgentAuthorAcceptsNaturalProseAndExternalReferences(t *testing.T) {
	d, err := prepareEngineering(context.Background(), agentFixture(t))
	if err != nil {
		t.Fatal(err)
	}
	result, err := d.author(context.Background(), workcycle.AgentAuthorRequest{Request: d.Request}, nil, "")
	if err != nil {
		t.Fatal(err)
	}
	if !strings.Contains(result.Text, "/original/issue.png") || !strings.Contains(result.Text, "/external/preflight.json") || !strings.Contains(result.Text, "https://") {
		t.Fatal(result)
	}
	if len(result.Evidence) != 2 {
		t.Fatal(result)
	}
	for _, name := range []string{"response-schema.json", "assessment-schema.json", "declaration-resolution.json"} {
		if _, err = os.Stat(filepath.Join(d.Config.OutputDirectory, "step-0001-author", name)); !os.IsNotExist(err) {
			t.Fatalf("author created a declaration gate: %s", name)
		}
	}
	var command experimentruntime.Command
	readAgentJSON(t, filepath.Join(d.Config.OutputDirectory, "step-0001-author", "command.json"), &command)
	if strings.Contains(strings.Join(command.Args, " "), "--output-schema") {
		t.Fatal(command.Args)
	}
	value, _ := os.ReadFile(filepath.Join(d.Config.Workspace, "engine/code.txt"))
	if string(value) != "candidate" {
		t.Fatal("author could not edit source")
	}
}

func TestAgentAuthorPreservesAgentSummaryAndHashesControllerCopy(t *testing.T) {
	cfg := agentFixture(t)
	agentSummary := filepath.Join(cfg.OutputDirectory, "evidence", "step-0001-author", "summary.md")
	cfg.Environment["QIP_AGENT_SUMMARY_PATH"] = agentSummary
	d, err := prepareEngineering(context.Background(), cfg)
	if err != nil {
		t.Fatal(err)
	}
	result, err := d.author(context.Background(), workcycle.AgentAuthorRequest{Request: d.Request}, nil, "")
	if err != nil {
		t.Fatal(err)
	}
	agentData, err := os.ReadFile(agentSummary)
	if err != nil || string(agentData) != "Agent observations that the controller must preserve." {
		t.Fatal("controller overwrote the agent's summary", string(agentData), err)
	}
	controllerSummary := filepath.Join(d.evidence, "controller-step-0001-author", "summary.md")
	data, err := os.ReadFile(controllerSummary)
	var hashes map[string]string
	readAgentJSON(t, filepath.Join(d.Config.OutputDirectory, "step-0001-author", "evidence-sha256.json"), &hashes)
	if err != nil || string(data) != result.Text || hashes[controllerSummary] != bytesDigest(data) {
		t.Fatal("controller summary was not preserved and hashed", string(data), err)
	}
	if result.Evidence[0] != controllerSummary || result.Evidence[1] != filepath.Dir(agentSummary) {
		t.Fatal("author evidence lost the controller copy or agent observations", result.Evidence)
	}
	if _, tracked := hashes[agentSummary]; tracked {
		t.Fatal("controller claimed ownership of the agent's file")
	}
}

func TestAgentContinuationCommandUsesExplicitOpenCodeSession(t *testing.T) {
	cfg := agentFixture(t)
	profile := experimentruntime.Profile{Runtime: "opencode", Model: "provider/fixture", Effort: "high"}
	command, err := agentRuntimeCommand(cfg, profile, "prose", "/archive/prompt.txt", "session-42")
	if err != nil || !strings.Contains(strings.Join(command.Args, " "), "--session session-42") {
		t.Fatal(command, err)
	}
	id, err := agentSessionID([]byte(`{"type":"text","sessionID":"session-42"}`), "opencode")
	if err != nil || id != "session-42" {
		t.Fatal(id, err)
	}
}

func readAgentJSON(t *testing.T, path string, value any) {
	t.Helper()
	data, err := os.ReadFile(path)
	if err != nil {
		t.Fatal(err)
	}
	if err = json.Unmarshal(data, value); err != nil {
		t.Fatal(err)
	}
}
