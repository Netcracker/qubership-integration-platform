package fixer

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestDocumentationWorkflowCredentialsStayInTrustedSteps(t *testing.T) {
	for _, workflow := range []struct {
		file         string
		projectSteps []string
	}{
		{
			file: "agent-docs-assess.yaml",
			projectSteps: []string{
				"Prepare trusted input",
				"Claim the scheduled documentation basis",
				"Publish the documentation result",
				"Reconcile publication",
				"Update the documentation claim",
			},
		},
		{file: "agent-docs-schedule.yaml", projectSteps: []string{"Discover issues in documentation review", "Complete the documentation issue"}},
	} {
		t.Run(workflow.file, func(t *testing.T) {
			data, err := os.ReadFile(filepath.Join("..", "..", "..", "..", ".github", "workflows", workflow.file))
			if err != nil {
				t.Fatal(err)
			}
			source := string(data)
			takeStep := func(name string) string {
				t.Helper()
				marker := "\n      - name: " + name + "\n"
				_, rest, ok := strings.Cut(source, marker)
				if !ok {
					t.Fatalf("missing step %q", name)
				}
				step, _, _ := strings.Cut(rest, "\n      - ")
				step, _, _ = strings.Cut(step, "\n\n  ")
				source = strings.Replace(source, marker+step, "", 1)
				for _, required := range []string{
					"AGENT_USE_ORG_BOT: ${{ vars.AGENT_USE_ORG_BOT == 'true' }}",
					"GITHUB_TOKEN: >-",
					"(vars.AGENT_USE_ORG_BOT == 'true' && secrets.GH_ACCESS_TOKEN)",
					"(vars.AGENT_USE_ORG_BOT != 'true' &&",
				} {
					if !strings.Contains(step, required) {
						t.Errorf("step %q is missing %q", name, required)
					}
				}
				return step
			}
			for _, name := range workflow.projectSteps {
				step := takeStep(name)
				if !strings.Contains(step, "AGENT_PROJECT_TOKEN: ${{ vars.AGENT_USE_ORG_BOT == 'true' && secrets.AGENT_DOCS_GITHUB_TOKEN || '' }}") {
					t.Errorf("step %q needs the split Project credential", name)
				}
			}
			switch workflow.file {
			case "agent-docs-assess.yaml":
				_, call, _ := strings.Cut(source, "\n  workflow_call:\n")
				call, _, _ = strings.Cut(call, "\npermissions:")
				for _, name := range []string{"GH_ACCESS_TOKEN", "AGENT_DOCS_GITHUB_TOKEN"} {
					if !strings.Contains(call, "\n      "+name+":\n        required: false") {
						t.Errorf("reusable workflow must accept optional secret %s", name)
					}
				}
			case "agent-docs-schedule.yaml":
				step := takeStep("Reply to the skipped documentation command")
				if !strings.Contains(step, "github.token") || strings.Contains(step, "AGENT_PROJECT_TOKEN") ||
					strings.Contains(step, "secrets.AGENT_DOCS_GITHUB_TOKEN") {
					t.Error("the command reply needs the repository credential for each mode")
				}
				_, process, _ := strings.Cut(source, "\n  process:\n")
				process, _, _ = strings.Cut(process, "\n  reply:\n")
				if !strings.Contains(process, "uses: ./.github/workflows/agent-docs.yaml") || !strings.Contains(process, "apply: true") {
					t.Error("the schedule must call the reusable documentation workflow")
				}
				for _, name := range []string{"GH_ACCESS_TOKEN", "AGENT_DOCS_GITHUB_TOKEN"} {
					passing := "\n      " + name + ": ${{ secrets." + name + " }}"
					if !strings.Contains(process, passing) {
						t.Errorf("the schedule must pass %s to the called workflow", name)
					}
					source = strings.Replace(source, passing, "", 1)
				}
			}
			for _, credential := range []string{"secrets.GH_ACCESS_TOKEN", "secrets.AGENT_DOCS_GITHUB_TOKEN", "AGENT_PROJECT_TOKEN"} {
				if strings.Contains(source, credential) {
					t.Errorf("credential %s is exposed outside the trusted steps", credential)
				}
			}
		})
	}
}

func TestDocumentationPullRequestGatesUseConfiguredPublisher(t *testing.T) {
	for file, required := range map[string][]string{
		"agent-docs-assess.yaml": {
			"AGENT_ORG_BOT_LOGIN: ${{ vars.AGENT_ORG_BOT_LOGIN }}",
			"if [[ \"$AGENT_USE_ORG_BOT\" == true && -z \"$AGENT_ORG_BOT_LOGIN\" ]]; then",
		},
		"agent-docs-schedule.yaml": {
			"vars.AGENT_USE_ORG_BOT == 'true' && vars.AGENT_ORG_BOT_LOGIN != '' && github.event.pull_request.user.login == vars.AGENT_ORG_BOT_LOGIN",
			"vars.AGENT_USE_ORG_BOT != 'true' && vars.AGENT_DOCS_PUBLISHER_LOGIN != '' && github.event.pull_request.user.login == vars.AGENT_DOCS_PUBLISHER_LOGIN",
			"(vars.AGENT_USE_ORG_BOT == 'true' && vars.AGENT_ORG_BOT_LOGIN) || (vars.AGENT_USE_ORG_BOT != 'true' && vars.AGENT_DOCS_PUBLISHER_LOGIN) || ''",
			"--publisher-login \"$PUBLISHER\"",
		},
		"pr-linked-issue.yaml": {
			"(vars.AGENT_USE_ORG_BOT == 'true' && vars.AGENT_ORG_BOT_LOGIN) || (vars.AGENT_USE_ORG_BOT != 'true' && vars.AGENT_DOCS_PUBLISHER_LOGIN) || ''",
			"if: vars.AGENT_USE_ORG_BOT == 'true' && env.DOCS_PUBLISHER == '' && startsWith(github.head_ref, 'agent/docs/')",
			"env.DOCS_PUBLISHER != '' && github.event.pull_request.user.login == env.DOCS_PUBLISHER",
			"--publisher-login \"$DOCS_PUBLISHER\"",
		},
	} {
		t.Run(file, func(t *testing.T) {
			data, err := os.ReadFile(filepath.Join("..", "..", "..", "..", ".github", "workflows", file))
			if err != nil {
				t.Fatal(err)
			}
			source := strings.Join(strings.Fields(string(data)), " ")
			for _, condition := range required {
				if !strings.Contains(source, condition) {
					t.Errorf("missing publisher check %q", condition)
				}
			}
		})
	}
}

func TestDocumentationWorkflowRetriesSavedPublication(t *testing.T) {
	data, err := os.ReadFile(filepath.Join("..", "..", "..", "..", ".github", "workflows", "agent-docs-assess.yaml"))
	if err != nil {
		t.Fatal(err)
	}
	_, step, _ := strings.Cut(string(data), "- name: Publish the documentation result")
	step, _, _ = strings.Cut(step, "\n      - name:")
	for _, command := range []string{
		`tee "$RUNNER_TEMP/publish.log"`,
		`jq -r 'select(.status == "held") | .message' "$RUNNER_TEMP/publish.log" >> "$GITHUB_STEP_SUMMARY"`,
		`if jq -e '.retry_publication == true' "$RUNNER_TEMP/publish.log" > /dev/null; then exit 1; fi`,
	} {
		if !strings.Contains(step, command) {
			t.Errorf("Missing publication command %q", command)
		}
	}
}

func TestDocsWorkSharesOneQueueAcrossIssues(t *testing.T) {
	data, err := os.ReadFile("../../../../.github/workflows/agent-docs-assess.yaml")
	if err != nil {
		t.Fatal(err)
	}
	_, work, _ := strings.Cut(string(data), "\n  work:\n")
	work, _, _ = strings.Cut(work, "\n  publish:\n")
	if !strings.Contains(work, "    concurrency:\n      group: qip-docs-work\n      queue: max\n      cancel-in-progress: false\n") {
		t.Fatal("documentation requests must queue across issues without canceling active work")
	}
}

func TestDocsQueueProcessesEligibleIssuesWhenCommandAuthorizationIsSkipped(t *testing.T) {
	data, err := os.ReadFile("../../../../.github/workflows/agent-docs-schedule.yaml")
	if err != nil {
		t.Fatal(err)
	}
	_, process, _ := strings.Cut(string(data), "\n  process:\n")
	process, _, _ = strings.Cut(process, "\n    strategy:")
	_, condition, _ := strings.Cut(process, "\n    if:")
	got := strings.TrimPrefix(strings.Join(strings.Fields(condition), " "), ">- ")
	want := "${{ !cancelled() && needs.discover.result == 'success' && needs.discover.outputs.apply == 'true' && needs.discover.outputs.has_issues == 'true' }}"
	if got != want {
		t.Errorf("process condition = %q, want %q", got, want)
	}
}

func TestManualAndQueuedDocumentationRefreshOnceWithTheOriginalBasis(t *testing.T) {
	data, err := os.ReadFile("../../../../.github/workflows/agent-docs.yaml")
	if err != nil {
		t.Fatal(err)
	}
	first, retry, ok := strings.Cut(string(data), "\n  refresh:\n")
	if !ok || !strings.Contains(first, "workflow_dispatch:") || !strings.Contains(first, "workflow_call:") {
		t.Fatal("manual and queued documentation must share the same two attempts")
	}
	_, first, ok = strings.Cut(first, "\n  assess:")
	if !ok || strings.Contains(first, "\n    if:") {
		t.Fatal("both entry points must start the initial assessment unconditionally")
	}
	if !strings.Contains(first, "allow_refresh: ${{ inputs.apply && inputs.operation == 'run' }}") || strings.Contains(retry, "allow_refresh:") {
		t.Fatal("only the first assessment may request a new plan")
	}
	_, condition, _ := strings.Cut(retry, "\n    if: ")
	condition, _, _ = strings.Cut(condition, "\n")
	if condition != "${{ !cancelled() && needs.assess.result == 'success' && needs.assess.outputs.refresh == 'true' }}" {
		t.Fatal("the queue must require a successful refresh request before it runs a second assessment")
	}
	for _, part := range []string{first, retry} {
		for _, field := range []string{
			"uses: ./.github/workflows/agent-docs-assess.yaml",
			"issue: ${{ inputs.issue }}",
			"operation: ${{ inputs.operation }}",
			"apply: ${{ inputs.apply }}",
			"scheduled_basis: ${{ inputs.scheduled_basis || '' }}",
			"binary_id: ${{ inputs.binary_id || '' }}",
		} {
			if !strings.Contains(part, field) {
				t.Errorf("documentation assessment missing %q", field)
			}
		}
	}
}

func TestDocumentationRevisionCheckPrecedesModelWork(t *testing.T) {
	data, err := os.ReadFile("../../../../.github/workflows/agent-docs-assess.yaml")
	if err != nil {
		t.Fatal(err)
	}
	_, work, _ := strings.Cut(string(data), "\n  work:\n")
	before, call, ok := strings.Cut(work, "- name: Run documentation work")
	_, check, found := strings.Cut(before, "- name: Check the documentation revision")
	if !ok || !found || strings.Contains(check, "\n      - ") || !strings.Contains(check, "if: inputs.apply\n") ||
		!strings.HasPrefix(strings.TrimSpace(call), "if: steps.base.outputs.refresh != 'true'") {
		t.Fatal("the applied run must check main immediately before model work and skip the call on refresh")
	}
}

func TestDocumentationRefreshPreservesClaimAndUsage(t *testing.T) {
	for filename, keys := range map[string][]string{
		"agent-docs-assess.yaml": {
			"basis: ${{ steps.prepare.outputs.basis }}",
			"value: ${{ jobs.prepare.outputs.basis }}",
			"REFRESH_BASIS: ${{ inputs.refresh_basis }}",
			"REFRESH_FROM_STATE: ${{ inputs.refresh_from_state }}",
			"issue_state: ${{ steps.prepare.outputs.issue_state }}",
			"value: ${{ jobs.prepare.outputs.issue_state }}",
			"inputs.claim_artifact", "inputs.claim_attempt", "inputs.previous_usage",
			"Record a stopped documentation refresh",
		},
		"agent-docs.yaml": {
			"refresh_basis: ${{ needs.assess.outputs.basis }}",
			"refresh_from_state: ${{ needs.assess.outputs.issue_state }}",
			"claim_artifact: ${{ needs.assess.outputs.claim_artifact }}",
			"claim_attempt: ${{ needs.assess.outputs.claim_attempt }}",
			"previous_usage: ${{ needs.assess.outputs.usage }}",
		},
	} {
		data, err := os.ReadFile("../../../../.github/workflows/" + filename)
		if err != nil {
			t.Fatal(err)
		}
		for _, key := range keys {
			if !strings.Contains(string(data), key) {
				t.Errorf("%s is missing %q", filename, key)
			}
		}
	}
}
