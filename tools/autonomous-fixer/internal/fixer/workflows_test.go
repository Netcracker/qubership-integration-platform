package fixer

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestWorkflowsBuildGoBeforeTokenUse(t *testing.T) {
	for _, name := range []string{"control", "work", "publish"} {
		t.Run(name, func(t *testing.T) {
			data, err := os.ReadFile(filepath.Join("..", "..", "..", "..", ".github", "workflows", "agent-"+name+".yaml"))
			if err != nil {
				t.Fatal(err)
			}
			source := string(data)
			for _, required := range []string{"permissions: {}", "persist-credentials: false", "actions/setup-go@b7ad1dad31e06c5925ef5d2fc7ad053ef454303e", "go-version-file: tools/autonomous-fixer/go.mod", "cache: false", "GOTOOLCHAIN: local", "working-directory: tools/autonomous-fixer", "go build -trimpath -o \"$RUNNER_TEMP/qip-agent\" ./cmd/agent", "AGENT_MODE: ${{ vars.AGENT_MODE || 'fake' }}", "group: qip-agent-control", "queue: max", "cancel-in-progress: false"} {
				if !strings.Contains(source, required) {
					t.Errorf("missing %q", required)
				}
			}
			for _, forbidden := range []string{"node tools/", "npm ", "AGENT_MODE: live", "pull_request_target", "contents: write"} {
				if strings.Contains(source, forbidden) {
					t.Errorf("unexpected %q", forbidden)
				}
			}
			if strings.Index(source, "name: Build agent") > strings.Index(source, "GITHUB_TOKEN: ${{ github.token }}") {
				t.Fatal("token use precedes agent build")
			}
			if name == "work" || name == "publish" {
				command := map[string]string{"work": "admit", "publish": "confirm-publish"}[name]
				_, step, ok := strings.Cut(source, `run: '"$RUNNER_TEMP/qip-agent" `+command+`'`)
				step, _, _ = strings.Cut(step, "\n      - ")
				const credential = "AGENT_PROJECT_TOKEN: ${{ secrets.AGENT_DOCS_GITHUB_TOKEN }}"
				if !ok || !strings.Contains(step, credential) || strings.Count(source, credential) != 1 {
					t.Fatalf("project credential must be scoped to %s", command)
				}
			}
			if strings.Contains(source, "AGENT_VARIABLES_READ_TOKEN") {
				t.Fatal("workflow still requires a separate variables credential")
			}
			if name == "control" {
				for _, required := range []string{".github/workflows/agent-*.yaml", ".github/workflows/agent-*.yml", ".github/workflows/pr-linked-issue.yaml", ".github/workflows/pr-linked-issue.yml", "python3 -B -W error -m unittest discover", "gofmt -l .", "go vet ./...", "go test -race ./...", "qip-agent\" route", "qip-agent\" control"} {
					if !strings.Contains(source, required) {
						t.Errorf("missing %q", required)
					}
				}
			}
			if name == "work" {
				for _, required := range []string{"qip-agent\" admit", "qip-agent\" work", "needs.admit.outputs.admitted == 'true'", "INPUT_TRUSTED_SHA:", "if: inputs.mode == 'fake'", "if: inputs.mode == 'hosted'"} {
					if !strings.Contains(source, required) {
						t.Errorf("missing %q", required)
					}
				}
				workflow, jobs, _ := strings.Cut(source, "\njobs:")
				if !strings.Contains(workflow, "'qip-agent-work'") || !strings.Contains(workflow, "queue: max") || strings.Contains(jobs, "group: qip-agent-work") {
					t.Fatal("engineering work must queue before admission")
				}
				if strings.Count(source, "name: Build agent") != 2 {
					t.Fatal("each work job must build its binary")
				}
				for _, setup := range []string{"actions/setup-node@", "actions/setup-java@", "name: Run the author and reviewer"} {
					_, rest, found := strings.Cut(source, setup)
					step, _, _ := strings.Cut(rest, "\n      - ")
					if !found || !strings.Contains(step, "\n        if: inputs.mode == 'hosted'") {
						t.Errorf("product step %q must run only in hosted mode", setup)
					}
				}
				worker, publisher, _ := strings.Cut(source, "\n  publish-revision:")
				_, author, _ := strings.Cut(worker, "- name: Run the author and reviewer")
				author, _, _ = strings.Cut(author, "- name: Stage hosted evidence")
				if !strings.Contains(author, "if: inputs.mode == 'hosted'") || !strings.Contains(author, "OPENROUTER_API_KEY:") || strings.Contains(author, "github.token") {
					t.Fatal("hosted execution must receive only its model credential")
				}
				if !strings.Contains(publisher, "AGENT_PUBLICATION_TOKEN:") || strings.Contains(publisher, "OPENROUTER_API_KEY:") ||
					!strings.Contains(publisher, "needs: [admit-revision, work]") || !strings.Contains(publisher, "ref: ${{ github.sha }}") ||
					!strings.Contains(publisher, "agent-hosted-${{ github.run_id }}-1") ||
					!strings.Contains(worker, "needs.admit-revision.outputs.admitted == 'true' && github.run_attempt == 1") {
					t.Fatal("the revision publisher must use the admitted workflow and its own credentials")
				}
			}
			if name == "publish" && (!strings.Contains(source, "workflow_call:") || !strings.Contains(source, "steps.authorize.outputs.process == 'true'") || strings.Contains(source, "OPENROUTER_API_KEY")) {
				t.Fatal("publication requires the trusted authorization step and no model credentials")
			}
		})
	}
}

func TestRevisionPreparationUsesTheTrustedMavenCacheWithoutCredentials(t *testing.T) {
	workflows := filepath.Join("..", "..", "..", "..", ".github", "workflows")
	read := func(name string) string {
		t.Helper()
		data, err := os.ReadFile(filepath.Join(workflows, name))
		if err != nil {
			t.Fatal(err)
		}
		return string(data)
	}
	work := read("agent-work.yaml")
	_, prepare, _ := strings.Cut(work, "- name: Prepare the product environment")
	initial, revision, _ := strings.Cut(prepare, "- name: Prepare the revision environment")
	revision, _, _ = strings.Cut(revision, "- name: Run the author and reviewer")
	if !strings.Contains(initial, "needs.admit.outputs.admitted == 'true' && inputs.mode == 'hosted'") ||
		!strings.Contains(initial, "MAVEN_GITHUB_PASSWORD:") {
		t.Fatal("initial hosted preparation needs its Maven authentication")
	}
	cacheEnv := "        env:\n          REVISION_CACHE_HIT: ${{ steps.revision_cache.outputs.cache-hit }}\n        run:"
	if !strings.Contains(revision, "needs.admit-revision.outputs.admitted == 'true'") || !strings.Contains(revision, "hosted_prepare_revision.sh") ||
		strings.Contains(strings.Replace(revision, cacheEnv, "", 1), "env:") || strings.Contains(revision, "github.token") || strings.Contains(revision, "secrets.") {
		t.Fatal("revision preparation must run in its own step without credentials")
	}
	_, prewarm, found := strings.Cut(read("agent-control.yaml"), "\n  prewarm:")
	if !found {
		t.Fatal("missing manual revision cache job")
	}
	step := func(job, name string) string {
		t.Helper()
		_, body, found := strings.Cut(job, "- name: "+name+"\n")
		if !found {
			t.Fatalf("missing step %q", name)
		}
		body, _, _ = strings.Cut(body, "\n      - ")
		return body
	}
	lookup := step(work, "Look up the revision Maven cache")
	restore := step(work, "Restore the Maven repository for the revision")
	warm := step(prewarm, "Restore the Maven repository")
	for _, body := range []string{lookup, restore, warm} {
		for _, setting := range []string{
			"path: ${{ runner.temp }}/qip-revision-maven-repository",
			"key: maven-${{ runner.os }}-agent-revision-${{ hashFiles('trusted/**/pom.xml') }}",
		} {
			if !strings.Contains(body, setting) {
				t.Errorf("missing revision cache setting %q", setting)
			}
		}
	}
	if strings.Contains(restore, "restore-keys:") || strings.Contains(lookup, "restore-keys:") || !strings.Contains(lookup, "lookup-only: true") {
		t.Error("only the cache builder can use a prefix match")
	}
	check := step(prewarm, "Look up the saved Maven cache")
	if !strings.Contains(revision, "REVISION_CACHE_HIT: ${{ steps.revision_cache.outputs.cache-hit }}") || !strings.Contains(revision, `[[ "$REVISION_CACHE_HIT" != true ]]`) {
		t.Error("revision preparation must check the restored key")
	}
	if !strings.Contains(check, "lookup-only: true") || !strings.Contains(check, "key: ${{ steps.maven-cache.outputs.cache-primary-key }}") ||
		!strings.Contains(prewarm, "steps.saved.outputs.cache-hit != 'true'") {
		t.Error("cache recovery must confirm the saved key before reporting success")
	}
	for _, required := range []string{"github.event_name == 'workflow_dispatch' && inputs.operation == 'prewarm-revision-cache'", "github.event.repository.default_branch", "persist-credentials: false",
		`"$RUNNER_TEMP/qip-agent" authorize`, "working-directory: trusted", "packages: read", "ref: ${{ steps.revision.outputs.source_sha }}",
		"-pl runtime-catalog,engine,sessions-management,micro-engine -am clean install"} {
		if !strings.Contains(prewarm, required) {
			t.Errorf("the trusted prewarm needs %q", required)
		}
	}
}

func TestAutomaticRevisionUsesTheExistingRevisionWorkflow(t *testing.T) {
	source, err := os.ReadFile(filepath.Join("..", "..", "..", "..", ".github", "workflows", "agent-work.yaml"))
	if err != nil {
		t.Fatal(err)
	}
	workflow := string(source)
	for _, required := range []string{
		"format('qip-agent-auto-revise|{0}|{1}', inputs.auto_pr, inputs.auto_request)",
		"inputs.auto_pr == '' && inputs.auto_request == ''",
		"inputs.auto_pr != '' && inputs.auto_request != ''",
		"github.event.sender.login == 'github-actions[bot]'",
		"github.event.sender.type == 'Bot'",
		"needs.admit-revision.outputs.admitted == 'true' && github.run_attempt == 1",
		"if: needs.admit-revision.outputs.admitted == 'true'\n        run: '\"$RUNNER_TEMP/qip-agent-revise\" work'",
	} {
		if !strings.Contains(workflow, required) {
			t.Errorf("missing %q", required)
		}
	}
	if strings.Count(workflow, "group: qip-agent-revision-${{ github.event.issue.number || inputs.auto_pr }}") != 2 {
		t.Fatal("both revision admission and publication must share the pull request's concurrency group")
	}
}

func TestEngineeringWorkerHasNoWriteCredentials(t *testing.T) {
	source, err := os.ReadFile(filepath.Join("..", "..", "..", "..", ".github", "workflows", "agent-work.yaml"))
	if err != nil {
		t.Fatal(err)
	}
	_, jobs, found := strings.Cut(string(source), "\n  work:\n")
	worker, _, ended := strings.Cut(jobs, "\n  notify:\n")
	if !found || !ended {
		t.Fatal("cannot identify the hosted worker job")
	}
	for _, forbidden := range []string{"GH_ACCESS_TOKEN", "AGENT_PUBLICATION_TOKEN", ": write\n"} {
		if strings.Contains(worker, forbidden) {
			t.Errorf("worker job has %q", forbidden)
		}
	}
	if !strings.Contains(worker, "AGENT_USE_ORG_BOT: ${{ vars.AGENT_USE_ORG_BOT == 'true' }}") ||
		!strings.Contains(worker, "AGENT_ORG_BOT_LOGIN: ${{ vars.AGENT_ORG_BOT_LOGIN }}") {
		t.Fatal("worker needs organization bot identity to read admitted receipts")
	}
}

func TestFailedHostedWorkUploadsRecoveryOutsidePublication(t *testing.T) {
	data, err := os.ReadFile(filepath.Join("..", "..", "..", "..", ".github", "workflows", "agent-work.yaml"))
	if err != nil {
		t.Fatal(err)
	}
	source := string(data)
	_, afterAuthorResult, _ := strings.Cut(source, "- name: Save the author result")
	_, recovery, found := strings.Cut(afterAuthorResult, "- name: Prepare the recovery patch")
	if !found {
		t.Fatal("the work job has no recovery patch after the author result step")
	}
	recovery, _, _ = strings.Cut(recovery, "- name: Save hosted evidence")
	for _, want := range []string{
		"steps.author.outcome == 'failure'",
		"steps.revision.outputs.base_sha || steps.work.outputs.base_sha",
		"steps.assignment.outputs.scope_paths",
		"agent-hosted-recovery-${{ github.run_id }}-${{ github.run_attempt }}",
		"steps.recovery.outcome == 'success'",
		"path: ${{ runner.temp }}/qip-hosted-recovery/candidate.patch",
	} {
		if !strings.Contains(recovery, want) {
			t.Errorf("the recovery steps lack %q", want)
		}
	}
	_, publisher, _ := strings.Cut(source, "\n  publish-revision:")
	if strings.Contains(publisher, "agent-hosted-recovery") || strings.Contains(recovery, "qip-agent\" seal") {
		t.Error("the recovery patch must stay outside the publication protocol")
	}
}

func TestRevisionPullRequestPermissions(t *testing.T) {
	data, err := os.ReadFile(filepath.Join("..", "..", "..", "..", ".github", "workflows", "agent-work.yaml"))
	if err != nil {
		t.Fatal(err)
	}
	for job, permission := range map[string]string{
		"admit-revision":   "write",
		"work":             "read",
		"publish-revision": "write",
	} {
		_, body, found := strings.Cut(string(data), "\n  "+job+":\n")
		beforeSteps, _, _ := strings.Cut(body, "\n    steps:")
		_, permissions, _ := strings.Cut(beforeSteps, "\n    permissions:\n")
		if !found || !strings.Contains(permissions, "      issues: read\n") ||
			!strings.Contains(permissions, "      pull-requests: "+permission+"\n") {
			t.Errorf("%s needs read access to issues and %s access to pull requests", job, permission)
		}
	}
}

func TestManualRevisionRunsThroughTheCommentController(t *testing.T) {
	read := func(name string) string {
		t.Helper()
		data, err := os.ReadFile(filepath.Join("..", "..", "..", "..", ".github", "workflows", name))
		if err != nil {
			t.Fatal(err)
		}
		return string(data)
	}
	control, work := read("agent-control.yaml"), read("agent-work.yaml")
	trigger, _, _ := strings.Cut(work, "\njobs:")
	if !strings.Contains(control, "\n  issue_comment:\n    types: [created]") ||
		!strings.Contains(control, "format('qip-agent-revise|{0}|{1}', github.event.issue.number, github.event.comment.id)") ||
		strings.Contains(trigger, "\n  issue_comment:") ||
		!strings.Contains(trigger, "value: ${{ jobs.admit-revision.outputs.admitted }}") {
		t.Fatal("only the controller may receive the comment and it needs the admission result")
	}
	_, revise, _ := strings.Cut(control, "\n  revise-command:")
	revise, observe, _ := strings.Cut(revise, "\n  observe-manual-revision:")
	observe, _, _ = strings.Cut(observe, "\n  observe-revision:")
	for _, required := range []string{
		"github.event_name == 'issue_comment'",
		"vars.AGENT_ENABLED == 'true' && vars.AGENT_MODE == 'hosted'",
		"github.event.issue.pull_request",
		"github.event.comment.user.type == 'User'",
		"startsWith(github.event.comment.body, '/agent revise ')",
		"github.ref == format('refs/heads/{0}', github.event.repository.default_branch)",
		"group: qip-agent-work\n      queue: max\n      cancel-in-progress: false",
		"uses: ./.github/workflows/agent-work.yaml",
	} {
		if !strings.Contains(revise, required) {
			t.Errorf("the manual revision job needs %q", required)
		}
	}
	for _, required := range []string{
		"needs: revise-command",
		"!cancelled() && needs.revise-command.outputs.revision_admitted == 'true'",
		"pull_request: ${{ format('{0}', github.event.issue.number) }}",
		"uses: ./.github/workflows/agent-ci.yaml",
	} {
		if !strings.Contains(observe, required) {
			t.Errorf("the manual revision observation needs %q", required)
		}
	}
}

func TestLinkedIssueCheckExemptsOnlyPullRequestsOpenedByRenovate(t *testing.T) {
	data, err := os.ReadFile(filepath.Join("..", "..", "..", "..", ".github", "workflows", "pr-linked-issue.yaml"))
	if err != nil {
		t.Fatal(err)
	}
	_, job, _ := strings.Cut(string(data), "\n  linked-issue:\n")
	settings, _, _ := strings.Cut(job, "\n    steps:")
	if !strings.Contains(settings, "\n    if: github.event.pull_request.user.login != 'renovate[bot]'\n") {
		t.Fatal("the linked issue check must exempt Renovate by pull request author")
	}
}

func TestIssueWorkerNotifiesControllerEvenWhenAdmissionFails(t *testing.T) {
	data, err := os.ReadFile("../../../../.github/workflows/agent-work.yaml")
	if err != nil {
		t.Fatal(err)
	}
	_, notify, found := strings.Cut(string(data), "\n  notify:\n")
	condition, _, ok := strings.Cut(notify, "\n    runs-on:")
	if !found || !ok {
		t.Fatal("missing notify job condition")
	}
	for _, guard := range []string{"always()", "vars.AGENT_ENABLED == 'true'", "github.event_name == 'workflow_dispatch'", "inputs.issue != ''", "inputs.auto_pr == ''", "inputs.auto_request == ''", "github.event.repository.default_branch"} {
		if !strings.Contains(condition, guard) {
			t.Errorf("notify condition lacks %q: %s", guard, condition)
		}
	}
	for _, gate := range []string{"needs.admit.", "github.run_attempt"} {
		if strings.Contains(condition, gate) {
			t.Errorf("notify depends on %q: %s", gate, condition)
		}
	}
}
