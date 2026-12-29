package localwork

import (
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"slices"
	"strings"
	"testing"
	"time"

	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/experimentruntime"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/fixer"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/hostedcandidate"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/openrouterusage"
)

const hostedFixtureSession = "ses_0123456789abAUTHOR12345678"

type hostedAuthorTurn struct {
	Session         string
	Text            string
	Exit            int
	Generations     []string
	ExtraEvent      string
	SessionLost     bool
	ReadOnly        bool
	ChangeCandidate bool
	EvidenceText    string
	EvidenceFiles   map[string]string
	RejectedFix     bool
	Submission      string
	ReviewHistory   string
}

func hostedContinuationFixture(t *testing.T, first, second hostedAuthorTurn) Config {
	t.Helper()
	cfg := hostedOpenCodeFixture(t)
	t.Setenv("OPENROUTER_API_KEY", "fixture-secret")
	turns, err := json.Marshal([]hostedAuthorTurn{first, second})
	if err != nil {
		t.Fatal(err)
	}
	binary, err := os.Executable()
	if err != nil {
		t.Fatal(err)
	}
	script := "#!/bin/sh\nif [ \"$1\" = '--version' ]; then echo 'fixture runtime'; exit; fi\nexec '" +
		strings.ReplaceAll(binary, "'", "'\\''") + "' -test.run=^TestHostedContinuationRuntime$ -- \"$@\"\n"
	if err = os.WriteFile(cfg.RuntimeBinary, []byte(script), 0700); err != nil {
		t.Fatal(err)
	}
	cfg.Environment["QIP_TEST_HOSTED_TURNS"] = string(turns)
	return cfg
}

func TestHostedContinuationRuntime(t *testing.T) {
	raw := os.Getenv("QIP_TEST_HOSTED_TURNS")
	if raw == "" {
		return
	}
	var turns []hostedAuthorTurn
	if err := json.Unmarshal([]byte(raw), &turns); err != nil {
		t.Fatal(err)
	}
	stage := 0
	marker := filepath.Join(os.Getenv("XDG_DATA_HOME"), "session-marker")
	args := os.Args[3:]
	if len(args) == 4 && args[0] == "session" && args[1] == "export" && args[2] == "--standalone" && args[3] == turns[0].Session {
		if data, _ := os.ReadFile(marker); string(data) == "resumed" {
			fmt.Print(turns[1].ReviewHistory)
		} else {
			fmt.Print(turns[0].ReviewHistory)
		}
		os.Exit(0)
	}
	if len(args) >= 2 && args[0] == "session" && args[1] == "list" {
		if _, err := os.Stat(marker); err != nil {
			t.Fatal(err)
		}
		sessions := []map[string]string{}
		if !turns[0].SessionLost {
			sessions = append(sessions, map[string]string{"id": turns[0].Session})
		}
		if err := json.NewEncoder(os.Stdout).Encode(sessions); err != nil {
			t.Fatal(err)
		}
		os.Exit(0)
	}
	for i, arg := range os.Args[:len(os.Args)-1] {
		if arg == "--session" {
			if id := os.Args[i+1]; id != turns[0].Session {
				t.Fatalf("OpenCode received --session %q, want %q", id, turns[0].Session)
			}
			stage = 1
			if err := os.WriteFile(marker, []byte("resumed"), 0600); err != nil {
				t.Fatal(err)
			}
		}
	}
	if stage == 0 {
		if err := os.MkdirAll(filepath.Dir(marker), 0700); err != nil {
			t.Fatal(err)
		}
		file, err := os.OpenFile(marker, os.O_WRONLY|os.O_CREATE|os.O_EXCL, 0600)
		if err != nil {
			t.Fatal(err)
		}
		if err := file.Close(); err != nil {
			t.Fatal(err)
		}
		if !turns[0].ReadOnly {
			if err := os.WriteFile("engine/code.txt", []byte("candidate"), 0600); err != nil {
				t.Fatal(err)
			}
		}
	} else {
		if _, err := os.Stat(marker); err != nil {
			t.Fatal(err)
		}
		if !turns[0].ReadOnly {
			if got, err := os.ReadFile("engine/code.txt"); err != nil || string(got) != "candidate" {
				t.Fatalf("continuation checkout has engine/code.txt = %q, %v, want the first turn's edit", got, err)
			}
		}
	}
	turn := turns[stage]
	step := filepath.Dir(os.Getenv("HOME"))
	evidence := filepath.Join(filepath.Dir(step), "evidence", filepath.Base(step))
	if turn.EvidenceText != "" {
		path := filepath.Join(evidence, "checks.txt")
		if stage == 0 {
			if err := os.Symlink("checks.txt", path+".link"); err != nil {
				t.Fatal(err)
			}
		}
		if err := os.WriteFile(path, []byte(turn.EvidenceText), 0600); err != nil {
			t.Fatal(err)
		}
	}
	for name, content := range turn.EvidenceFiles {
		path := filepath.Join(evidence, name)
		if err := os.MkdirAll(filepath.Dir(path), 0700); err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(path, []byte(content), 0600); err != nil {
			t.Fatal(err)
		}
	}
	if turn.ChangeCandidate {
		if err := os.WriteFile("engine/code.txt", []byte("unverified change"), 0600); err != nil {
			t.Fatal(err)
		}
	}
	if turn.Submission != "" {
		i := slices.Index(args, "--file")
		prompt, err := os.ReadFile(args[i+1])
		if err != nil {
			t.Fatal(err)
		}
		match := regexp.MustCompile(`--unix-socket '([^']+)' --data-binary @- http://localhost/ <<'RESULT'`).FindSubmatch(prompt)
		if len(match) != 2 {
			t.Fatal("missing submission command in author prompt")
		}
		if turn.RejectedFix {
			rejected := exec.Command("curl", "--fail-with-body", "--silent", "--noproxy", "*", "--unix-socket", string(match[1]), "--data-binary", `{"outcome":"fixed"}`, "http://localhost/")
			if output, err := rejected.CombinedOutput(); err == nil || !strings.Contains(string(output), "fixed requires a patch") {
				t.Fatalf("empty submission = %s, %v, want correction request", output, err)
			}
		}
		command := exec.Command("curl", "--fail-with-body", "--silent", "--noproxy", "*", "--unix-socket", string(match[1]), "--data-binary", "@-", "http://localhost/")
		command.Stdin = strings.NewReader(turn.Submission)
		if output, err := command.CombinedOutput(); err != nil {
			t.Fatalf("submit result: %v: %s", err, output)
		}
	}
	if len(turn.Generations) > 0 {
		emitHostedFixtureRequests(t, turn)
	}
	event := map[string]any{
		"type": "text", "sessionID": turn.Session,
		"part": map[string]any{"type": "text", "messageID": fmt.Sprintf("message-%d", stage), "text": turn.Text},
	}
	if err := json.NewEncoder(os.Stdout).Encode(event); err != nil {
		t.Fatal(err)
	}
	if turn.ExtraEvent != "" {
		fmt.Println(turn.ExtraEvent)
	}
	os.Exit(turn.Exit)
}

func TestHostedFixIssueContinuesAnArchivedPreliminaryResponse(t *testing.T) {
	preliminary, err := os.ReadFile("testdata/hosted-preliminary-author.txt")
	if err != nil {
		t.Fatal(err)
	}
	stubHostedFixtureProvider(t)
	const final = "The verification and review passed."
	cfg := hostedContinuationFixture(t,
		hostedAuthorTurn{Session: hostedFixtureSession, Text: string(preliminary), Generations: []string{"first-generation"}},
		hostedAuthorTurn{Session: hostedFixtureSession, Text: final, Submission: fixedWithDraft, Generations: []string{"first-generation", "second-generation"}},
	)
	cfg.AssignmentKind = "fix"
	report, err := Execute(t.Context(), cfg)
	if report.PullRequest == nil || report.PullRequest.What != "Keep explicit false." {
		t.Fatalf("resumed draft = %+v, want the submitted change", report.PullRequest)
	}
	if err != nil || report.Status != "author-reported-fixed" || report.Summary != final {
		t.Fatalf("Execute() = %q, %q, %v, want the resumed author outcome", report.Status, report.Summary, err)
	}
	if len(report.Observations) != 2 {
		t.Fatalf("observations = %d, want the initial and resumed attempts", len(report.Observations))
	}
	first, second := report.Observations[0], report.Observations[1]
	if first.Declaration.Narrative != string(preliminary) || second.Declaration.Narrative != final ||
		first.Before.ID == first.After.ID || first.After.ID != second.Before.ID || second.Before.ID != second.After.ID {
		t.Errorf("observations = %+v, want both responses linked by the edited candidate", report.Observations)
	}
	var firstCommand, command experimentruntime.Command
	readAgentJSON(t, filepath.Join(cfg.OutputDirectory, "step-0001-author", "command.json"), &firstCommand)
	readAgentJSON(t, filepath.Join(cfg.OutputDirectory, "step-0002-author", "command.json"), &command)
	checkContinuationInstruction(t, cfg, "Do not edit files, rerun checks, or request another review")
	if !strings.Contains(strings.Join(command.Args, " "), "--session "+hostedFixtureSession) || command.Workspace != firstCommand.Workspace {
		t.Errorf("resumed command = %+v, want the original OpenCode session in %s", command, firstCommand.Workspace)
	}
	for i, dir := range []string{"step-0001-author", "step-0002-author"} {
		var trace openrouterusage.Trace
		readAgentJSON(t, filepath.Join(cfg.OutputDirectory, dir, openrouterusage.TraceFilename), &trace)
		if len(trace.Requests) != i+1 || trace.Requests[0].Sequence != 1 {
			t.Errorf("%s has request trace %+v, want %d requests from that step", dir, trace, i+1)
		}
	}
	var usage openrouterusage.Report
	readAgentJSON(t, filepath.Join(cfg.OutputDirectory, openrouterusage.Filename), &usage)
	if usage.Attempts != 3 || usage.DuplicateResponses != 1 || len(usage.Generations) != 2 || usage.ReportedCostUSD == nil || *usage.ReportedCostUSD != .02 {
		t.Errorf("provider usage = %+v, want three attempts and two unique generations billed at $0.02", usage)
	}
}

func TestHostedSubmissionKeepsTheOperatorQuestion(t *testing.T) {
	stubHostedFixtureProvider(t)
	const question = "May the secured URL path appear in the generated HTTPRoute?"
	const narrative = "**Outcome:** needs-human\n\nSee the route comparison below."
	cfg := hostedContinuationFixture(t, hostedAuthorTurn{Session: hostedFixtureSession, Text: narrative, Submission: `{"outcome":"needs-human","question":"` + question + `"}`}, hostedAuthorTurn{Session: hostedFixtureSession, Text: "Unexpected continuation."})
	report, err := Execute(t.Context(), cfg)
	if err != nil || report.Status != "needs-human" || report.Summary != "Question: "+question+"\n\n"+narrative || len(report.Observations) != 1 {
		t.Fatalf("status=%s turns=%d summary=%q err=%v", report.Status, len(report.Observations), report.Summary, err)
	}
}

func TestHostedReportingTurnCannotPublishNewEdits(t *testing.T) {
	cfg := hostedContinuationFixture(t,
		hostedAuthorTurn{Session: hostedFixtureSession, Text: "Verification passed."},
		hostedAuthorTurn{Session: hostedFixtureSession, Text: "Done.", Submission: `{"outcome":"fixed"}`, ChangeCandidate: true},
	)
	report, err := Execute(t.Context(), cfg)
	if err != nil || report.Status != "blocked" || !strings.Contains(report.Summary, "verified candidate") {
		t.Fatalf("changed reporting candidate: status=%q summary=%q err=%v", report.Status, report.Summary, err)
	}
}

func TestHostedAcceptedDecisionWithoutNarrative(t *testing.T) {
	for _, tc := range []struct {
		payload, status, summary string
		exit                     int
	}{
		{`{"outcome":"needs-human","question":"Which target?"}`, "needs-human", "Question: Which target?", 0},
		{`{"outcome":"blocked","reason":"Preview is offline."}`, "blocked", "Preview is offline.", 0},
		{`{"outcome":"fixed"}`, "execution-failed", "", 0},
		{`{"outcome":"blocked","reason":"Preview is offline."}`, "execution-failed", "Preview is offline.", 1},
	} {
		cfg := hostedContinuationFixture(t, hostedAuthorTurn{Session: hostedFixtureSession, Submission: tc.payload, Exit: tc.exit}, hostedAuthorTurn{})
		r, err := Execute(t.Context(), cfg)
		if r.Status != tc.status || r.Summary != tc.summary || (err != nil) != (tc.status == "execution-failed") || len(r.Observations) != 1 {
			t.Errorf("submission %s exit %d: status=%q summary=%q err=%v", tc.payload, tc.exit, r.Status, r.Summary, err)
		}
	}
}

func TestHostedQuestionDoesNotMaskRuntimeErrors(t *testing.T) {
	for _, event := range []string{`{"type":"error"}`, `{"type":"unrecognized"}`, "invalid-json"} {
		cfg := hostedContinuationFixture(t, hostedAuthorTurn{Session: hostedFixtureSession, Submission: `{"outcome":"needs-human","question":"Which target?"}`, ExtraEvent: event}, hostedAuthorTurn{})
		r, err := Execute(t.Context(), cfg)
		if r.Status != "execution-failed" || err == nil {
			t.Fatalf("event %q produced status %q and error %v", event, r.Status, err)
		}
	}
}

func TestHostedEmptyTurnRequestsMissingSubmissionOnce(t *testing.T) {
	cfg := hostedContinuationFixture(t, hostedAuthorTurn{Session: hostedFixtureSession}, hostedAuthorTurn{Session: hostedFixtureSession, Submission: `{"outcome":"blocked","reason":"Preview is offline."}`})
	r, err := Execute(t.Context(), cfg)
	if err != nil || r.Status != "blocked" || r.Summary != "Preview is offline." || len(r.Observations) != 2 {
		t.Fatalf("status=%s summary=%q turns=%d err=%v", r.Status, r.Summary, len(r.Observations), err)
	}
}

func TestHostedIncompleteAuthorReportPreservesRecovery(t *testing.T) {
	for _, tc := range []struct {
		name, firstSession, reason string
		turns                      int
		sessionLost                bool
	}{
		{"no first session", "", "OpenCode returned no session ID", 1, false},
		{"first session absent from store", hostedFixtureSession, "could not confirm the original OpenCode session", 1, true},
		{"continuation exhausted", hostedFixtureSession, "resumed author response also lacked a valid final outcome", 2, false},
	} {
		t.Run(tc.name, func(t *testing.T) {
			cfg := hostedContinuationFixture(t,
				hostedAuthorTurn{Session: tc.firstSession, Text: "The baseline check is complete. Verification is in progress.", SessionLost: tc.sessionLost},
				hostedAuthorTurn{Session: hostedFixtureSession, Text: "Outcome: fixed"},
			)
			report, err := Execute(t.Context(), cfg)
			if err != nil || report.Status != "blocked" || !strings.Contains(report.Summary, tc.reason) || strings.Contains(report.Summary, "Outcome:") {
				t.Fatalf("Execute() = %q, %q, %v, want a worker blocker explaining %s", report.Status, report.Summary, err, tc.reason)
			}
			if len(report.Observations) != tc.turns {
				t.Errorf("the worker recorded %d author responses, want %d", len(report.Observations), tc.turns)
			}
			dirs, err := filepath.Glob(filepath.Join(cfg.OutputDirectory, "step-*-author"))
			if err != nil || len(dirs) != tc.turns {
				t.Errorf("author steps = %v, %v, want %d", dirs, err, tc.turns)
			}
			base, err := git(t.Context(), cfg.Workspace, "rev-parse", "HEAD")
			if err != nil {
				t.Fatal(err)
			}
			baseSHA := strings.TrimSpace(string(base))
			checkpoint := fixer.Checkpoint{SchemaVersion: fixer.SchemaVersion, Mode: "hosted", Contract: fixer.Contract{BaseSHA: baseSHA}}
			sealed, err := fixer.SealHostedResult(checkpoint, cfg.OutputDirectory)
			if err != nil || sealed.Outcome != "blocked" || sealed.CandidateSHA256 != "" {
				t.Errorf("SealHostedResult() = %+v, %v, want a blocked result without publication authorization", sealed, err)
			}
			patch, omitted, err := hostedcandidate.RecoveryPatch(t.Context(), cfg.Workspace, baseSHA, []string{"engine"})
			if err != nil || omitted != 0 || !strings.Contains(string(patch), "+candidate") {
				t.Errorf("RecoveryPatch() = %q, %d omitted, %v, want the author edit against the admitted base", patch, omitted, err)
			}
		})
	}
}

func TestHostedContinuationRequiresTheOriginalSessionInTheResponse(t *testing.T) {
	for _, id := range []string{"", "ses_0123456789abOTHERX12345678"} {
		cfg := hostedContinuationFixture(t,
			hostedAuthorTurn{Session: hostedFixtureSession, Text: "Verification is in progress."},
			hostedAuthorTurn{Session: id, Text: "Outcome: fixed"},
		)
		report, err := Execute(t.Context(), cfg)
		if err == nil || report.Status != "execution-failed" || len(report.Observations) != 2 {
			t.Errorf("resumed text with session %q returned status %q and %v, want execution failure and both responses", id, report.Status, err)
		}
	}
}

func TestHostedSubmissionOverridesReportFormatting(t *testing.T) {
	for _, status := range []string{"needs-human", "blocked"} {
		payload := `{"outcome":"blocked","reason":"Preview is offline."}`
		if status == "needs-human" {
			payload = `{"outcome":"needs-human","question":"Which target is supported?"}`
		}
		cfg := hostedContinuationFixture(t,
			hostedAuthorTurn{Session: hostedFixtureSession, Text: "Example only.\nOutcome: fixed", Submission: payload},
			hostedAuthorTurn{Session: hostedFixtureSession, Text: "Outcome: fixed"},
		)
		report, err := Execute(t.Context(), cfg)
		if err != nil || report.Status != status || len(report.Observations) != 1 {
			t.Errorf("Execute() = %q, %v, want %q after one turn, got %d turns", report.Status, err, status, len(report.Observations))
		}
	}
}

func emitHostedFixtureRequests(t *testing.T, turn hostedAuthorTurn) {
	t.Helper()
	var native struct {
		Providers map[string]struct {
			Settings struct{ BaseURL, APIKey string }
		}
	}
	if err := json.Unmarshal([]byte(os.Getenv("OPENCODE_CONFIG_CONTENT")), &native); err != nil {
		t.Fatal(err)
	}
	settings := native.Providers["openrouter"].Settings
	client := &http.Client{Timeout: 5 * time.Second}
	for _, generation := range turn.Generations {
		request, err := http.NewRequestWithContext(t.Context(), http.MethodPost, settings.BaseURL+"/chat/completions", strings.NewReader(`{"model":"openai/gpt-6-luna"}`))
		if err != nil {
			t.Fatal(err)
		}
		request.Header.Set("Authorization", "Bearer "+settings.APIKey)
		request.Header.Set("X-OpenCode-Session-Id", turn.Session)
		request.Header.Set("X-Fixture-Generation", generation)
		response, err := client.Do(request)
		if err != nil {
			t.Fatal(err)
		}
		body, err := io.ReadAll(response.Body)
		response.Body.Close()
		if err != nil || response.StatusCode != http.StatusOK {
			t.Fatalf("relay response = %d, %q, %v, want a successful provider response", response.StatusCode, body, err)
		}
	}
}

type hostedFixtureTransport func(*http.Request) (*http.Response, error)

func (f hostedFixtureTransport) RoundTrip(request *http.Request) (*http.Response, error) {
	return f(request)
}

func stubHostedFixtureProvider(t *testing.T) {
	t.Helper()
	previous := http.DefaultTransport
	t.Cleanup(func() { http.DefaultTransport = previous })
	http.DefaultTransport = hostedFixtureTransport(func(request *http.Request) (*http.Response, error) {
		id := request.Header.Get("X-Fixture-Generation")
		if request.URL.Host != "openrouter.ai" || (id != "first-generation" && id != "second-generation") {
			return nil, fmt.Errorf("unexpected provider fixture request")
		}
		payload := fmt.Sprintf(`{"id":%q,"model":"openai/gpt-6-luna","usage":{"prompt_tokens":12,"completion_tokens":3,"cost":0.01}}`, id)
		return &http.Response{StatusCode: http.StatusOK, Header: http.Header{"Content-Type": {"application/json"}}, Body: io.NopCloser(strings.NewReader(payload))}, nil
	})
}

func checkContinuationInstruction(t *testing.T, cfg Config, want string) {
	t.Helper()
	prompt, err := os.ReadFile(filepath.Join(cfg.OutputDirectory, "step-0002-author", "prompt.txt"))
	if err != nil {
		t.Fatal(err)
	}
	if !strings.Contains(string(prompt), want) {
		t.Errorf("continuation prompt = %q, want instruction %q", prompt, want)
	}
}

func hostedFormEvent(t *testing.T) string {
	t.Helper()
	var event json.RawMessage
	readAgentJSON(t, "testdata/opencode-form.json", &event)
	line, err := json.Marshal(event)
	if err != nil {
		t.Fatal(err)
	}
	return string(line)
}

func TestHostedFormRecoveryFinishesVerification(t *testing.T) {
	cfg := hostedContinuationFixture(t,
		hostedAuthorTurn{Session: hostedFixtureSession, Text: "Checking the deployment.", ExtraEvent: hostedFormEvent(t), Exit: 1},
		hostedAuthorTurn{Session: hostedFixtureSession, Text: "All checks passed.", Submission: `{"outcome":"fixed"}`},
	)
	r, err := Execute(t.Context(), cfg)
	checkContinuationInstruction(t, cfg, "Check the status of any pending verification")
	if err != nil || r.Status != "author-reported-fixed" || r.Summary != "All checks passed." || len(r.Observations) != 2 {
		t.Fatalf("status=%s summary=%q turns=%d err=%v, want a verified result after two turns", r.Status, r.Summary, len(r.Observations), err)
	}
}

func TestHostedFormRecoveryUsesTheResubmittedQuestion(t *testing.T) {
	cfg := hostedContinuationFixture(t,
		hostedAuthorTurn{Session: hostedFixtureSession, Submission: `{"outcome":"needs-human","question":"Which target?"}`, ExtraEvent: hostedFormEvent(t), Exit: 1},
		hostedAuthorTurn{Session: hostedFixtureSession, Submission: `{"outcome":"needs-human","question":"Which target should I deploy to?"}`},
	)
	r, err := Execute(t.Context(), cfg)
	checkContinuationInstruction(t, cfg, "resubmit the question with needs-human")
	if err != nil || r.Status != "needs-human" || r.Summary != "Question: Which target should I deploy to?" || len(r.Observations) != 2 {
		t.Fatalf("status=%s summary=%q turns=%d err=%v, want the question from the second turn", r.Status, r.Summary, len(r.Observations), err)
	}
}

func TestHostedFormRecoveryBlocksPublication(t *testing.T) {
	form := hostedFormEvent(t)
	first := hostedAuthorTurn{Session: hostedFixtureSession, ExtraEvent: form, Exit: 1}
	for _, tc := range []struct {
		name          string
		first, second hostedAuthorTurn
		turns         int
		reason        string
	}{
		{"second form", first, hostedAuthorTurn{Session: hostedFixtureSession, ExtraEvent: form, Exit: 1}, 2, "interactive input during the final turn"},
		{"session lost", hostedAuthorTurn{Session: hostedFixtureSession, ExtraEvent: form, Exit: 1, SessionLost: true}, hostedAuthorTurn{}, 1, "could not confirm the original OpenCode session"},
		{"no submission", first, hostedAuthorTurn{Session: hostedFixtureSession, Text: "Still checking."}, 2, "lacked a valid final outcome"},
		{"interrupted fix needs fresh submission", hostedAuthorTurn{Session: hostedFixtureSession, Submission: `{"outcome":"fixed"}`, ExtraEvent: form, Exit: 1}, hostedAuthorTurn{Session: hostedFixtureSession, Text: "Done."}, 2, "lacked a valid final outcome"},
		{"provider limit", first, hostedAuthorTurn{Session: hostedFixtureSession, ExtraEvent: `{"type":"error","error":{"type":"provider.rate-limit","status":429,"message":"private response"}}`, Exit: 1}, 2, "provider.rate-limit"},
		{"unknown failure", first, hostedAuthorTurn{Session: hostedFixtureSession, ExtraEvent: `{"type":"error","error":{"type":"private type","message":"private response"}}`, Exit: 1}, 2, "runtime-failure.json"},
	} {
		t.Run(tc.name, func(t *testing.T) {
			cfg := hostedContinuationFixture(t, tc.first, tc.second)
			r, err := Execute(t.Context(), cfg)
			if err != nil || r.Status != "blocked" || !strings.Contains(r.Summary, tc.reason) || !strings.Contains(r.Summary, "interactive input") || strings.Contains(r.Summary, "private") || len(r.Observations) != tc.turns {
				t.Fatalf("status=%s summary=%q turns=%d err=%v, want blocked with %q after %d turns", r.Status, r.Summary, len(r.Observations), err, tc.reason, tc.turns)
			}
			base, err := git(t.Context(), cfg.Workspace, "rev-parse", "HEAD")
			if err != nil {
				t.Fatal(err)
			}
			checkpoint := fixer.Checkpoint{SchemaVersion: fixer.SchemaVersion, Mode: "hosted", Contract: fixer.Contract{BaseSHA: strings.TrimSpace(string(base))}}
			sealed, err := fixer.SealHostedResult(checkpoint, cfg.OutputDirectory)
			if err != nil || sealed.Outcome != "blocked" || sealed.Summary != r.Summary || sealed.CandidateSHA256 != "" {
				t.Fatalf("sealed=%+v err=%v, want the blocker without a candidate", sealed, err)
			}
		})
	}
}

func TestHostedFormRecoveryRequiresAnIsolatedRuntimeError(t *testing.T) {
	form := hostedFormEvent(t)
	for _, tc := range []struct{ name, event string }{
		{"provider error", `{"type":"error","error":{"message":"provider failure"}}`},
		{"malformed event", "invalid-json\n" + form},
		{"earlier error", `{"type":"error"}` + "\n" + form},
		{"later error", form + "\n" + `{"type":"error"}`},
		{"later activity", form + "\n" + `{"type":"step_start"}`},
	} {
		t.Run(tc.name, func(t *testing.T) {
			cfg := hostedContinuationFixture(t, hostedAuthorTurn{Session: hostedFixtureSession, ExtraEvent: tc.event, Exit: 1}, hostedAuthorTurn{})
			r, err := Execute(t.Context(), cfg)
			if err == nil || r.Status != "execution-failed" || len(r.Observations) != 1 {
				t.Fatalf("status=%s turns=%d err=%v, want execution failure after one turn", r.Status, len(r.Observations), err)
			}
		})
	}
}

func TestHostedFixRequiresDeliveredReviews(t *testing.T) {
	const launch = `{"type":"tool_use","part":{"tool":"subagent","state":{"status":"completed"}}}`
	const first = `{"type":"assistant","content":[{"type":"tool","name":"subagent","state":{"status":"completed","metadata":{"sessionID":"one"}}}]}`
	const second = `{"type":"assistant","content":[{"type":"tool","name":"subagent","state":{"status":"completed","metadata":{"sessionID":"two"}}}]}`
	const done = `{"type":"synthetic","time":{"created":20},"metadata":{"source":"subagent","childID":"one","state":"completed"}}`
	const other = `{"type":"synthetic","time":{"created":21},"metadata":{"source":"subagent","childID":"two","state":"completed"}}`
	const again = `{"type":"synthetic","time":{"created":25},"metadata":{"source":"subagent","childID":"one","state":"completed"}}`
	const submit = `{"type":"assistant","time":{"created":30}}`
	const fixed = `{"outcome":"fixed"}`
	for _, tc := range []struct{ name, events, history, payload, status string }{
		{"both delivered", launch + "\n" + launch, first + "," + second + "," + other + "," + done + "," + submit, fixed, "author-reported-fixed"},
		{"only one delivered", launch + "\n" + launch, first + "," + second + "," + done + "," + submit, fixed, "blocked"},
		{"late result", launch, first + "," + submit + "," + strings.Replace(done, "20", "4102444800000", 1), fixed, "blocked"},
		{"missing session ID", launch, strings.Replace(first, "one", "", 1) + "," + submit, fixed, "blocked"},
		{"follow-up joins active review", launch + "\n" + launch, first + "," + first + "," + done + "," + submit, fixed, "author-reported-fixed"},
		{"missing launch in export", launch + "\n" + launch, first + "," + done + "," + submit, fixed, "blocked"},
		{"follow-up still running", launch + "\n" + launch, first + "," + done + "," + first + "," + submit, fixed, "blocked"},
		{"follow-up delivered", launch + "\n" + launch, first + "," + done + "," + first + "," + again + "," + submit, fixed, "author-reported-fixed"},
		{"no author turn after review", launch, first + "," + done, fixed, "blocked"},
		{"wrong child", launch, first + "," + other + "," + submit, fixed, "blocked"},
		{"missing history", launch, "", fixed, "blocked"},
		{"other blocker", launch, first + "," + done + "," + submit, `{"outcome":"blocked","reason":"The product check failed."}`, "blocked"},
		{"review error and maintainer question", launch, first + "," + strings.Replace(done, "completed", "error", 1) + "," + submit, `{"outcome":"needs-human","question":"Which setting?"}`, "needs-human"},
		{"review error and pending review", launch + "\n" + launch, first + "," + second + "," + strings.Replace(done, "completed", "error", 1) + "," + submit, `{"outcome":"blocked","reason":"Waiting for review."}`, "blocked"},
		{"owner question", launch, first, `{"outcome":"needs-human","question":"Which setting?"}`, "needs-human"},
	} {
		t.Run(tc.name, func(t *testing.T) {
			history := fmt.Sprintf(`{"info":{"id":%q},"messages":[%s]}`, hostedFixtureSession, tc.history)
			cfg := hostedContinuationFixture(t, hostedAuthorTurn{Session: hostedFixtureSession, Text: "Report.", Submission: tc.payload, ExtraEvent: tc.events, ReviewHistory: history}, hostedAuthorTurn{})
			report, err := Execute(t.Context(), cfg)
			if err != nil || report.Status != tc.status || len(report.Observations) != 1 {
				t.Fatalf("hosted status = %q after %d turns, err = %v, summary = %q, want %q in one turn", report.Status, len(report.Observations), err, report.Summary, tc.status)
			}
			var receipt struct{ Outcome string }
			readAgentJSON(t, filepath.Join(cfg.OutputDirectory, "step-0001-author", "submitted-result.json"), &receipt)
			if want := strings.TrimPrefix(tc.status, "author-reported-"); receipt.Outcome != want {
				t.Errorf("submitted outcome = %q, want %q", receipt.Outcome, want)
			}
		})
	}
}

func TestHostedReportingTurnBlocksFixWithPendingReview(t *testing.T) {
	cfg := hostedContinuationFixture(t,
		hostedAuthorTurn{Session: hostedFixtureSession, Text: "Waiting.", ExtraEvent: `{"type":"tool_use","part":{"tool":"subagent","state":{"status":"completed"}}}`},
		hostedAuthorTurn{Session: hostedFixtureSession, Text: "Done.", Submission: `{"outcome":"fixed"}`},
	)
	report, err := Execute(t.Context(), cfg)
	if err != nil || report.Status != "blocked" || len(report.Observations) != 2 {
		t.Fatalf("resumed status = %q, observations = %d, err = %v, want blocked after two turns", report.Status, len(report.Observations), err)
	}
}

func TestHostedReviewerRecoveryRequiresFreshDelivery(t *testing.T) {
	const event = `{"type":"tool_use","part":{"tool":"subagent","state":{"status":"completed"}}}`
	const failed = `{"type":"assistant","content":[{"type":"tool","name":"subagent","state":{"status":"error","error":"private reviewer error"}}]}`
	const launch = `{"type":"assistant","content":[{"type":"tool","name":"subagent","state":{"status":"completed","metadata":{"sessionID":"one"}}}]}`
	const done = `{"type":"synthetic","time":{"created":20},"metadata":{"source":"subagent","childID":"one","state":"completed"}}`
	const submit = `{"type":"assistant","time":{"created":30}}`
	const fixed = `{"outcome":"fixed"}`
	history := func(messages string) string {
		return fmt.Sprintf(`{"info":{"id":%q},"messages":[%s]}`, hostedFixtureSession, messages)
	}
	replacement := strings.ReplaceAll(launch+","+done, "one", "two")
	original := launch + "," + done + "," + failed + "," + submit
	launchFailure := event + "\n" + strings.Replace(event, "completed", "error", 1)
	for _, tc := range []struct{ name, first, events, submission, extra, status string }{
		{"second launch failed", original, launchFailure, fixed, replacement + "," + submit, "author-reported-fixed"},
		{"child returned an error", launch + "," + strings.Replace(done, "completed", "error", 1) + "," + submit, event, fixed, replacement + "," + submit, "author-reported-fixed"},
		{"author reports the failed reviewer", original, launchFailure, `{"outcome":"blocked","reason":"The reviewer failed."}`, replacement + "," + submit, "author-reported-fixed"},
		{"author stops before submission", original, launchFailure, "", replacement + "," + submit, "author-reported-fixed"},
		{"previous approval only", original, launchFailure, fixed, submit, "blocked"},
		{"same session", original, launchFailure, fixed, launch + "," + done + "," + submit, "blocked"},
		{"replacement failed", original, launchFailure, fixed, failed + "," + submit, "blocked"},
		{"replacement still running", original, launchFailure, fixed, strings.Replace(launch, "one", "two", 1) + "," + submit, "blocked"},
	} {
		t.Run(tc.name, func(t *testing.T) {
			secondEvent := event
			if tc.extra == submit {
				secondEvent = ""
			}
			cfg := hostedContinuationFixture(t, hostedAuthorTurn{Session: hostedFixtureSession, Text: "First report.", Submission: tc.submission, ExtraEvent: tc.events, ReviewHistory: history(tc.first)},
				hostedAuthorTurn{Session: hostedFixtureSession, Text: "Second report.", Submission: fixed, ExtraEvent: secondEvent, ReviewHistory: history(tc.first + "," + tc.extra)})
			report, err := Execute(t.Context(), cfg)
			if err != nil || len(report.Observations) != 2 || report.Status != tc.status {
				t.Fatalf("status %s after %d turns, error %v, want %s after recovery", report.Status, len(report.Observations), err, tc.status)
			}
			if len(report.Warnings) == 0 || strings.Contains(strings.Join(report.Warnings, " "), "private reviewer error") {
				t.Fatalf("review diagnostics = %v, want sanitized recovery reason", report.Warnings)
			}
			checkContinuationInstruction(t, cfg, "fresh qip-reviewer")
		})
	}
}

func TestHostedRevisionWithoutEdits(t *testing.T) {
	const payload = `{"outcome":"no-change","reason":"The PR head works.","verification":"The selected scenario passed.","repeat":"It passed twice on the PR head."}`
	for _, tc := range []struct {
		name                string
		clean               bool
		status, wantSummary string
	}{
		{"verified head", true, "no-change", "passed twice"},
		{"unpublished changes", false, "blocked", "clean PR checkout"},
	} {
		t.Run(tc.name, func(t *testing.T) {
			cfg := hostedContinuationFixture(t, hostedAuthorTurn{Session: hostedFixtureSession, ReadOnly: tc.clean, RejectedFix: tc.clean, Submission: payload, Text: "Checked both runs.",
				ExtraEvent:    `{"type":"tool_use","part":{"tool":"subagent","state":{"status":"completed"}}}`,
				ReviewHistory: fmt.Sprintf(`{"info":{"id":%q},"messages":[{"type":"assistant","content":[{"type":"tool","name":"subagent","state":{"status":"completed","metadata":{"sessionID":"one"}}}]},{"type":"synthetic","time":{"created":20},"metadata":{"source":"subagent","childID":"one","state":"completed"}},{"type":"assistant","time":{"created":30}}]}`, hostedFixtureSession)}, hostedAuthorTurn{})
			cfg.AssignmentKind = "ci-revision"
			r, err := Execute(t.Context(), cfg)
			if err != nil || r.Status != tc.status {
				t.Fatalf("status = %s, error = %v, want %s", r.Status, err, tc.status)
			}
			if !strings.Contains(r.Summary, tc.wantSummary) {
				t.Errorf("summary = %q, want %q", r.Summary, tc.wantSummary)
			}
		})
	}
}

func TestInitialFixWithoutAPatchReportsBlocked(t *testing.T) {
	cfg := hostedContinuationFixture(t, hostedAuthorTurn{Session: hostedFixtureSession, ReadOnly: true, Submission: fixedWithDraft, Text: "No patch."}, hostedAuthorTurn{})
	cfg.AssignmentKind = "fix"
	r, err := Execute(t.Context(), cfg)
	if err != nil || r.Status != "blocked" || !strings.Contains(r.Summary, "without a patch") {
		t.Fatalf("status = %s, error = %v, summary = %q", r.Status, err, r.Summary)
	}
}
