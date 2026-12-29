package localwork

import (
	"context"
	"encoding/json"
	"io"
	"maps"
	"net/http"
	"net/http/httptest"
	"net/url"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"testing"

	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/experimentruntime"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/openrouterusage"
)

const fixedWithDraft = `{"outcome":"fixed","pull_request":{"title":"fix(schemas): Preserve boolean defaults","why":"Import dropped the default.","what":"Keep explicit false.","verification":"Command: npm test","end_to_end":"The module test exercises the importer.","reviewer":"fixture-secret"}}`

const submitFixedFixture = `while [ "$1" != '--file' ]; do shift; done
socket=$(sed -n "s/.*--unix-socket '\([^']*\)' --data-binary @- .*<<'RESULT'.*/\1/p" "$2")
curl --silent --fail --noproxy '*' --unix-socket "$socket" --data '{"outcome":"fixed"}' http://localhost/ >/dev/null
`

func hostedOpenCodeFixture(t *testing.T) Config {
	t.Helper()
	cfg := agentFixture(t)
	cfg.Workflow = "fix-issue"
	cfg.Hosted = true
	cfg.AssignmentKind = "revision"
	cfg.Profile = experimentruntime.Profile{Runtime: "opencode", Model: "openrouter/openai/gpt-6-luna", Effort: "high"}
	cfg.ReviewProfile = &experimentruntime.Profile{Runtime: "opencode", Model: "openrouter/openai/gpt-6-luna", Effort: "xhigh"}
	cfg.LoginFile, cfg.ModelCatalog = "", ""
	return cfg
}

func TestHostedFixIssueUsesOpenCodeAndDoesNotPassProviderKey(t *testing.T) {
	cfg := hostedOpenCodeFixture(t)
	cfg.AssignmentKind = "fix"
	t.Setenv("OPENROUTER_API_KEY", "fixture-secret")
	t.Setenv("GITHUB_TOKEN", "fixture-github-token")
	t.Setenv("GH_ACCESS_TOKEN", "fixture-access-token")
	t.Setenv("AGENT_PROJECT_TOKEN", "fixture-project-token")
	if err := os.WriteFile(filepath.Join(cfg.TaskDirectory, "task.md"), []byte("Check the fixture. Sensitive marker fixture-github-token."), 0600); err != nil {
		t.Fatal(err)
	}
	script := `#!/bin/sh
set -eu
test -z "${OPENROUTER_API_KEY+x}"
test -z "${GITHUB_TOKEN+x}"
test -z "${GH_ACCESS_TOKEN+x}"
test -z "${AGENT_PROJECT_TOKEN+x}"
if [ "$1" = '--version' ]; then echo 'fixture runtime'; exit; fi
case "$OPENCODE_CONFIG_CONTENT" in
	*fixture-secret*|*fixture-github-token*) exit 12 ;;
esac
mkdir -p "$XDG_DATA_HOME"
printf '%s' "$OPENCODE_CONFIG_CONTENT" > "$XDG_DATA_HOME/native-config.json"
printf 'verified change\n' > engine/code.txt
` + strings.Replace(submitFixedFixture, `{"outcome":"fixed"}`, fixedWithDraft, 1) + `printf '%s\n' '{"type":"text","sessionID":"fixture","part":{"type":"text","messageID":"message","text":"Checked the patch. Sensitive markers fixture-secret, fixture-access-token, and fixture-project-token."}}'
`
	if err := os.WriteFile(cfg.RuntimeBinary, []byte(script), 0700); err != nil {
		t.Fatal(err)
	}
	report, err := Execute(context.Background(), cfg)
	if err != nil || report.Workflow != "fix-issue" || report.Status != "author-reported-fixed" || report.Successful() {
		t.Fatal(report, err)
	}
	var command experimentruntime.Command
	dir := filepath.Join(cfg.OutputDirectory, "step-0001-author")
	readAgentJSON(t, filepath.Join(dir, "command.json"), &command)
	if !slices.Contains(command.Args, "--standalone") || !slices.Contains(command.Args, "--file") ||
		!slices.Contains(command.Args, "qip-author") || !slices.Contains(command.Args, cfg.Profile.Model+"#high") {
		t.Fatal(command.Args)
	}
	var native struct {
		DefaultAgent string                    `json:"default_agent"`
		Agents       map[string]map[string]any `json:"agents"`
		Providers    map[string]map[string]any `json:"providers"`
	}
	readAgentJSON(t, filepath.Join(cfg.OutputDirectory, "author-home", "data", "native-config.json"), &native)
	settings := native.Providers["openrouter"]["settings"].(map[string]any)
	if native.DefaultAgent != "qip-author" || native.Agents["qip-author"]["model"] != cfg.Profile.Model+"#high" ||
		native.Agents["qip-reviewer"]["model"] != cfg.ReviewProfile.Model+"#xhigh" ||
		!strings.HasPrefix(settings["baseURL"].(string), "http://127.0.0.1:") || settings["apiKey"] != experimentruntime.OpenRouterRelayKey {
		t.Fatal(native)
	}
	prompt, err := os.ReadFile(filepath.Join(dir, "prompt.txt"))
	if err != nil || !strings.Contains(string(prompt), "native OpenCode qip-reviewer subagent") ||
		strings.Contains(string(prompt), "Codex's native subagents") || !strings.Contains(string(prompt), "E2E_PROVISION=auto") ||
		!strings.Contains(string(prompt), "run the same inputs on the base revision and the candidate") ||
		!strings.Contains(string(prompt), "independently choose at least one supported input variant that the author's tests do not cover") ||
		!strings.Contains(string(prompt), `"pull_request"`) || !strings.Contains(string(prompt), `"end_to_end"`) {
		t.Fatal(string(prompt), err)
	}
	if d := report.PullRequest; d == nil || d.Verification != "Command: npm test" || d.EndToEnd != "The module test exercises the importer." || d.Reviewer != "<REDACTED>" {
		t.Fatalf("hosted draft = %+v, want the submitted checks and a redacted reviewer note", d)
	}
	for _, required := range []string{
		`"breaking_changes"`, `"user_visible_changes"`,
		"Refresh the candidate diff immediately before each review",
		"the base reproduction and a healthy control fail at the same environment prerequisite",
		"record both results as an environment failure",
		"Retry the live check only when there is evidence that the prerequisite has recovered",
		"another check that exercises the affected behavior",
		"report what the live run could not verify",
		"Submit blocked if the environment still prevents verification of a required criterion",
		"After review, run only checks tied to a finding, a change that invalidates earlier evidence, or an unverified acceptance criterion",
		"Complete the required final verification",
		"Finish when the evidence covers the current candidate",
	} {
		if !strings.Contains(string(prompt), required) {
			t.Errorf("hosted prompt omitted %q", required)
		}
	}
	for _, path := range []string{filepath.Join(dir, "response-raw.txt"), filepath.Join(cfg.OutputDirectory, "report.json")} {
		content, err := os.ReadFile(path)
		if err != nil || strings.Contains(string(content), "fixture-secret") || strings.Contains(string(content), "fixture-github-token") ||
			strings.Contains(string(content), "fixture-access-token") || strings.Contains(string(content), "fixture-project-token") ||
			!strings.Contains(string(content), "<REDACTED>") && !strings.Contains(string(content), "\\u003cREDACTED\\u003e") {
			t.Fatalf("hosted output did not redact the fixture credentials: %s, %v", path, err)
		}
	}
	var providerUsage openrouterusage.Report
	readAgentJSON(t, filepath.Join(cfg.OutputDirectory, openrouterusage.Filename), &providerUsage)
	if providerUsage.Attempts != 0 || providerUsage.ReportedCostUSD != nil {
		t.Fatal(providerUsage)
	}
}

func TestHostedReviewRefreshUsesTheFrozenTaskAndCurrentDiff(t *testing.T) {
	cfg := hostedOpenCodeFixture(t)
	t.Setenv("OPENROUTER_API_KEY", "fixture-secret")
	const task = "# Issue #1434\n\nPreserve the visible candidate value.\n\n## Maintainer clarification\n\nPreserve empty values as well.\n"
	cfg.Environment["QIP_TEST_TASK_PATH"] = filepath.Join(cfg.TaskDirectory, "task.md")
	if err := os.WriteFile(cfg.Environment["QIP_TEST_TASK_PATH"], []byte(task), 0600); err != nil {
		t.Fatal(err)
	}
	script := `#!/bin/sh
set -eu
if [ "$1" = '--version' ]; then echo 'fixture runtime'; exit; fi
while [ "$1" != '--file' ]; do shift; done
refresh=$(sed -n '/^curl --noproxy/p' "$2")
test -n "$refresh"
mkdir -p "$XDG_DATA_HOME"
printf '%s' "$OPENCODE_CONFIG_CONTENT" > "$XDG_DATA_HOME/native-config.json"
printf 'staged value\n' > engine/code.txt
git add -- engine/code.txt
printf 'first candidate value\n' > engine/code.txt
printf 'preliminary regression\n' > 'engine/old test.txt'
first=$(sh -c "$refresh")
task=$(printf '%s\n' "$first" | sed -n 's/^Original task: //p')
diff=$(printf '%s\n' "$first" | sed -n 's/^Candidate diff: //p')
cp "$diff" "$XDG_DATA_HOME/first.diff"
printf 'Edited issue text without the approved clarification.\n' > "$QIP_TEST_TASK_PATH"
rm 'engine/old test.txt'
printf 'repaired candidate value\n' > engine/code.txt
printf 'empty value regression\n' > 'engine/regression test.txt'
sh -c "$refresh" >/dev/null
cp "$task" "$XDG_DATA_HOME/reviewer-task.md"
cp "$diff" "$XDG_DATA_HOME/second.diff"
` + submitFixedFixture + `printf '%s\n' '{"type":"text","sessionID":"fixture","part":{"type":"text","messageID":"message","text":"Outcome: fixed"}}'
`
	if err := os.WriteFile(cfg.RuntimeBinary, []byte(script), 0700); err != nil {
		t.Fatal(err)
	}
	report, err := Execute(t.Context(), cfg)
	if err != nil || report.Status != "author-reported-fixed" {
		t.Fatalf("Execute() = %s, %v, want author-reported-fixed", report.Status, err)
	}
	read := func(name string) string {
		t.Helper()
		data, err := os.ReadFile(filepath.Join(cfg.OutputDirectory, "author-home", "data", name))
		if err != nil {
			t.Fatal(err)
		}
		return string(data)
	}
	if got := read("reviewer-task.md"); got != task {
		t.Errorf("reviewer task = %q, want %q", got, task)
	}
	base, err := git(t.Context(), cfg.Workspace, "rev-parse", "HEAD")
	if err != nil {
		t.Fatal(err)
	}
	for _, round := range []struct {
		name        string
		want        []string
		wantMissing string
	}{
		{"first.diff", []string{"-baseline", "+first candidate value", "+++ b/engine/old test.txt", "+preliminary regression"}, "+staged value"},
		{"second.diff", []string{"-baseline", "+repaired candidate value", "+++ b/engine/regression test.txt", "+empty value regression"}, "engine/old test.txt"},
	} {
		t.Run(round.name, func(t *testing.T) {
			diff := read(round.name)
			for _, want := range append(round.want, "Base-Commit: "+strings.TrimSpace(string(base))) {
				if !strings.Contains(diff, want) {
					t.Errorf("candidate diff lacks %q:\n%s", want, diff)
				}
			}
			if strings.Contains(diff, round.wantMissing) {
				t.Errorf("candidate diff contains %q:\n%s", round.wantMissing, diff)
			}
		})
	}
	var native struct {
		Agents map[string]struct {
			Prompt      string
			Permissions []map[string]string
		}
	}
	if err := json.Unmarshal([]byte(read("native-config.json")), &native); err != nil {
		t.Fatal(err)
	}
	reviewer := native.Agents[experimentruntime.HostedOpenCodeReviewer]
	reviewInputs := filepath.Join(cfg.OutputDirectory, ".review-input")
	for _, name := range []string{"task.md", "candidate.diff"} {
		if path := filepath.Join(reviewInputs, name); !strings.Contains(reviewer.Prompt, path) {
			t.Errorf("reviewer prompt = %q, want a reference to %s", reviewer.Prompt, path)
		}
	}
	wantPermissions := []map[string]string{
		{"action": "*", "resource": "*", "effect": "deny"},
		{"action": "read", "resource": "*", "effect": "allow"},
		{"action": "glob", "resource": "*", "effect": "allow"},
		{"action": "grep", "resource": "*", "effect": "allow"},
		{"action": "external_directory", "resource": filepath.Join(reviewInputs, "*"), "effect": "allow"},
	}
	if !slices.EqualFunc(reviewer.Permissions, wantPermissions, maps.Equal) {
		t.Errorf("reviewer permissions = %v, want %v", reviewer.Permissions, wantPermissions)
	}
	staged, err := git(t.Context(), cfg.Workspace, "show", ":engine/code.txt")
	if err != nil || string(staged) != "staged value\n" {
		t.Errorf("staged file = %q, %v, want the author's staged value", staged, err)
	}
	if paths := report.Candidate.ChangedPaths; !slices.Equal(paths, []string{"engine/code.txt", "engine/regression test.txt"}) {
		t.Errorf("candidate paths = %v, want the two edited source paths", paths)
	}
}

func TestHostedOpenCodeRequiresExplicitProviderProfiles(t *testing.T) {
	t.Setenv("OPENROUTER_API_KEY", "fixture-secret")
	for name, damage := range map[string]func(*Config){
		"local OpenCode default":  func(c *Config) { c.Hosted = false },
		"legacy workflow":         func(c *Config) { c.Workflow = "agent" },
		"reviewer absent":         func(c *Config) { c.ReviewProfile = nil },
		"another provider":        func(c *Config) { c.Profile.Model = "openai/test-author" },
		"credential for tools":    func(c *Config) { c.Environment["OPENROUTER_API_KEY"] = "other-key" },
		"bot token for tools":     func(c *Config) { c.Environment["GH_ACCESS_TOKEN"] = "access-token" },
		"project token for tools": func(c *Config) { c.Environment["AGENT_PROJECT_TOKEN"] = "project-token" },
	} {
		t.Run(name, func(t *testing.T) {
			cfg := hostedOpenCodeFixture(t)
			damage(&cfg)
			if _, err := prepareEngineering(context.Background(), cfg); err == nil {
				t.Fatal("invalid hosted configuration was accepted")
			}
		})
	}
}

func TestHostedFixIssueRejectsNonzeroExitAfterFixedOutcome(t *testing.T) {
	cfg := hostedOpenCodeFixture(t)
	t.Setenv("OPENROUTER_API_KEY", "fixture-secret")
	script := `#!/bin/sh
if [ "$1" = '--version' ]; then echo 'fixture runtime'; exit; fi
printf 'test edit\n' > engine/code.txt
` + submitFixedFixture + `printf '%s\n' '{"type":"text","sessionID":"fixture","part":{"type":"text","messageID":"message","text":"Outcome: fixed"}}'
printf '%s\n' '{"type":"error","sessionID":"fixture","error":{"type":"provider.rate-limit","status":429,"message":"private response"}}'
exit 1
`
	if err := os.WriteFile(cfg.RuntimeBinary, []byte(script), 0700); err != nil {
		t.Fatal(err)
	}
	report, err := Execute(context.Background(), cfg)
	if err == nil || report.Status != "execution-failed" || report.Successful() || report.Summary != "Outcome: fixed" ||
		report.Error != "exit status 1" {
		t.Fatal(report, err)
	}
	var process experimentruntime.Result
	dir := filepath.Join(cfg.OutputDirectory, "step-0001-author")
	readAgentJSON(t, filepath.Join(dir, "process.json"), &process)
	var trace openrouterusage.Trace
	readAgentJSON(t, filepath.Join(dir, openrouterusage.TraceFilename), &trace)
	if trace.Requests == nil || len(trace.Requests) != 0 {
		t.Errorf("provider request trace = %+v, want an empty list from the fake runtime", trace)
	}
	if process.ExitCode != 1 || process.Classification != "process_error" {
		t.Fatal(process)
	}
}

func TestOpenRouterRelayForwardsOnlyDeclaredModelsAndRoutes(t *testing.T) {
	cfg := hostedOpenCodeFixture(t)
	cfg.Profile.Model = "openrouter/openai/test-author"
	cfg.ReviewProfile.Model = "openrouter/openai/test-reviewer"
	pending := make(chan string, 8)
	upstream := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		var body struct {
			Model string `json:"model"`
			Usage struct {
				Include bool `json:"include"`
			} `json:"usage"`
			StreamOptions struct {
				Include bool   `json:"include_usage"`
				Custom  string `json:"custom"`
			} `json:"stream_options"`
		}
		if r.Header.Get("Authorization") != "Bearer fixture-secret" || r.Header.Get("Accept-Encoding") != "identity" ||
			json.NewDecoder(r.Body).Decode(&body) != nil || !body.Usage.Include || !body.StreamOptions.Include || body.StreamOptions.Custom != "retained" {
			http.Error(w, "invalid request", http.StatusBadRequest)
			return
		}
		pending <- body.Model
		w.Header().Set("Content-Type", "text/event-stream")
		_, _ = io.WriteString(w, "data: {\"id\":\"fixture-generation\",\"usage\":{\"cost\":0.01}}\n\n")
	}))
	t.Cleanup(upstream.Close)
	target, err := url.Parse(upstream.URL)
	if err != nil {
		t.Fatal(err)
	}
	var meter openrouterusage.Recorder
	relay := openRouterRelay(target, "fixture-secret", []experimentruntime.Profile{cfg.Profile, *cfg.ReviewProfile}, &meter)
	for _, tc := range []struct {
		method, path, body, key string
		want                    int
	}{
		{"POST", "/api/v1/chat/completions", `{"model":"openai/test-author","stream":true,"stream_options":{"include_usage":false,"custom":"retained"}}`, experimentruntime.OpenRouterRelayKey, 200},
		{"POST", "/api/v1/chat/completions", `{"model":"openai/test-reviewer","stream":true,"stream_options":{"custom":"retained"}}`, experimentruntime.OpenRouterRelayKey, 200},
		{"POST", "/api/v1/responses", `{"model":"openai/test-reviewer"}`, experimentruntime.OpenRouterRelayKey, 404},
		{"POST", "/api/v1/chat/completions", `{"model":"openai/other"}`, experimentruntime.OpenRouterRelayKey, 403},
		{"POST", "/api/v1/chat/completions", `{"model":"openai/test-author","models":["openai/other"]}`, experimentruntime.OpenRouterRelayKey, 403},
		{"POST", "/api/v1/chat/completions", `{"model":"openai/test-author"}`, "", 401},
		{"POST", "/api/v1/credits", `{"model":"openai/test-author"}`, experimentruntime.OpenRouterRelayKey, 404},
		{"GET", "/api/v1/chat/completions", "", experimentruntime.OpenRouterRelayKey, 404},
	} {
		r := httptest.NewRequest(tc.method, tc.path, strings.NewReader(tc.body))
		r.Header.Set("Authorization", "Bearer "+tc.key)
		w := httptest.NewRecorder()
		relay.ServeHTTP(w, r)
		if actual := w.Result(); actual.StatusCode != tc.want || strings.Contains(w.Body.String(), "fixture-secret") {
			t.Fatalf("%s %s: code=%d body=%q", tc.method, tc.path, actual.StatusCode, w.Body.String())
		}
	}
	if len(pending) != 2 || <-pending != "openai/test-author" || <-pending != "openai/test-reviewer" {
		t.Fatal("relay forwarded a disallowed request")
	}
	if report := meter.Report(); report.Attempts != 2 || len(report.Generations) != 1 || report.DuplicateResponses != 1 ||
		!report.Generations[0].Conflict || report.ReportedCostUSD != nil {
		t.Fatal(report)
	}
}
