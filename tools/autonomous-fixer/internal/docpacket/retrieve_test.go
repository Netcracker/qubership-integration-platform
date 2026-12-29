package docpacket

import (
	"context"
	"encoding/json"
	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"slices"
	"strings"
	"testing"
)

func TestAutomaticRetrievalAtDocsRevision(t *testing.T) {
	dir := t.TempDir()
	git := func(args ...string) string {
		t.Helper()
		b, e := exec.Command("git", append([]string{"-C", dir}, args...)...).CombinedOutput()
		if e != nil {
			t.Fatalf("git %v: %v: %s", args, e, b)
		}
		return strings.TrimSpace(string(b))
	}
	write := func(p, s string) {
		t.Helper()
		p = filepath.Join(dir, p)
		if e := os.MkdirAll(filepath.Dir(p), 0755); e != nil {
			t.Fatal(e)
		}
		if e := os.WriteFile(p, []byte(s), 0644); e != nil {
			t.Fatal(e)
		}
	}
	git("init", "-b", "main")
	git("config", "user.name", "Test")
	git("config", "user.email", "test@example.com")
	write("ui/src/WidgetPanel.tsx", "export const WidgetPanel = 'old'\n")
	write("ui/src/Consumer.tsx", "WidgetPanel consumer\nWidgetPanel repeated\n")
	write("help/docs/widget.md", "WidgetPanel historical\n")
	write("help/docs/linked.md", "linked detail\n")
	git("add", ".")
	git("commit", "-m", "initial")
	write("ui/src/WidgetPanel.tsx", "export const WidgetPanel = 'new'\n")
	write("ai-service/src/main/java/ApprovalCard.java", "class ApprovalCard {}\n")
	write("help/docs/widget.md", "WidgetPanel intermediate\n")
	git("add", ".")
	git("commit", "-m", "change")
	merge := git("rev-parse", "HEAD")
	write("help/docs/widget.md", "WidgetPanel current [details](linked.md)\n")
	write("runtime-catalog/src/main/WidgetConsumer.java", "WidgetPanel consumer\n")
	write("ai-service/src/main/java/Consumer.java", "ApprovalCard consumer\n")
	write("ai-service/src/main/java/Unrelated.java", "WidgetPanel example\n")
	write("ai-service/src/test/java/Fixture.java", "ApprovalCard test\n")
	git("add", ".")
	git("commit", "-m", "current")
	ref := git("rev-parse", "HEAD")
	write("help/docs/widget.md", "dirty documentation")
	c := Config{RepositoryPath: dir, Repository: "owner/repo", DocsRef: ref, AutoRetrieve: true, Issue: Issue{Number: 1, Title: "WidgetPanel linked behavior", PRs: []PR{{Number: 2, MergeSHA: merge, Target: "main"}}}, ResolvePRHead: singleCommitPRHead}
	p, r, e := Build(context.Background(), c)
	if e != nil {
		t.Fatal(e)
	}
	if p.Complete || !p.CanClassify() {
		t.Fatal("a complete landed change with partial retrieval should reach the classifier")
	}
	joined := func(v any) string { b, _ := json.Marshal(v); return string(b) }
	docs := joined(p.Documentation)
	sources := joined(p.Sources)
	evidence := joined(r.SearchEvidence)
	for _, want := range []string{"WidgetPanel current", "linked detail"} {
		if !strings.Contains(docs, want) {
			t.Fatalf("missing %q: %s", want, docs)
		}
	}
	if strings.Contains(docs, "intermediate") || strings.Contains(docs, "dirty documentation") {
		t.Fatal("used historical or dirty documentation")
	}
	if strings.Contains(sources, "Fixture.java") || strings.Contains(sources, "Unrelated.java") {
		t.Error("selected an unrelated AI service file")
	}
	for _, want := range []string{"ui/src/Consumer.tsx", "runtime-catalog/src/main/WidgetConsumer.java", "ai-service/src/main/java/Consumer.java"} {
		if !strings.Contains(sources, want) {
			t.Fatalf("missing consumer %s: %s", want, sources)
		}
	}
	if !strings.Contains(evidence, "search at") || !strings.Contains(evidence, "Selected local link") {
		t.Fatalf("missing search evidence: %s", evidence)
	}
	p2, r2, e := Build(context.Background(), c)
	if e != nil || joined(p) != joined(p2) || joined(r) != joined(r2) {
		t.Fatal("retrieval is not deterministic")
	}
	t.Run("source budget", func(t *testing.T) {
		cfg := c
		for _, src := range p.Sources {
			if src.Path != "ai-service/src/main/java/Consumer.java" {
				cfg.MaxSourceBytes += len(src.Content)
			}
		}
		cfg.MaxSourceBytes++
		t.Run("automatic consumer only fills spare space", func(t *testing.T) {
			got, report, err := Build(t.Context(), cfg)
			if err != nil || !got.OnlyMissingMappings || strings.Contains(joined(got.Sources), "ai-service/src/main/java/Consumer.java") || !strings.Contains(joined(report.SearchEvidence), "ai-service/src/main/java/Consumer.java") {
				t.Fatalf("unexpected sources %v or gaps %v: %v", got.Sources, got.Limitations, err)
			}
		})
		t.Run("explicit consumer counts toward the budget", func(t *testing.T) {
			explicit := cfg
			explicit.SourcePaths = []string{"ai-service/src/main/java/Consumer.java"}
			got, _, err := Build(t.Context(), explicit)
			if err != nil || got.OnlyMissingMappings || !strings.Contains(joined(got.Limitations), "Source budget truncated") {
				t.Fatalf("an explicit source must count against the budget: %v, %v", got.Limitations, err)
			}
		})
	})
	t.Run("batch preserves repeated and overlapping matches", func(t *testing.T) {
		run := c.git(t.Context())
		var names []string
		for i := range 64 {
			names = append(names, fmt.Sprintf("Other%02d", i))
		}
		names = append(names, "Widget", "WidgetPanel")
		var result retrievalResult
		calls := 0
		got := result.findConsumers(func(args ...string) ([]byte, error) {
			calls++
			return run(args...)
		}, ref, map[string]bool{}, names, "UI", "ui/src")
		if calls != 2 || len(result.limitations) > 0 || !slices.Equal(got, []string{"ui/src/Consumer.tsx", "ui/src/WidgetPanel.tsx"}) {
			t.Fatalf("got %d calls, paths %v, and gaps %v", calls, got, result.limitations)
		}
		for _, name := range []string{"Widget", "WidgetPanel"} {
			if strings.Contains(strings.Join(result.evidence, "\n"), fmt.Sprintf("for %q returned no results", name)) {
				t.Errorf("missing matches for %s", name)
			}
		}
	})
	t.Run("oversized PR retains the issue change and the full path list", func(t *testing.T) {
		git("switch", "-c", "shared")
		t.Cleanup(func() { git("switch", "main") })
		write("ui/src/Alpha.tsx", strings.Repeat("padding", 500))
		write("ui/src/DeploymentLog.tsx", "show deployment status\n")
		write("ui/src/ReviewCard.tsx", "render approval request\n")
		git("add", "ui")
		git("commit", "-m", "feat: #12 add a deployment log and approval card", "-m", "fix(ui): #2 body text is not a subject")
		write("ui/src/ReviewCard.tsx", "show a decision card\n")
		git("add", "ui")
		git("commit", "-m", "fix(ui): #1 replace the form")
		head := git("rev-parse", "HEAD")
		git("switch", "-c", "shared-merge", ref)
		git("merge", "--no-ff", head, "-m", "Merge the shared feature")
		merged := git("rev-parse", "HEAD")
		git("switch", "-c", "shared-squash", ref)
		git("merge", "--squash", head)
		git("commit", "-m", "feat(ui): ship the shared feature (#33)")
		squashed := git("rev-parse", "HEAD")
		for _, landing := range []struct{ name, sha string }{{"merge", merged}, {"squash", squashed}} {
			t.Run(landing.name, func(t *testing.T) {
				cfg := c
				cfg.DocsRef = landing.sha
				cfg.Issue.PRs = []PR{{Number: 33, MergeSHA: cfg.DocsRef, Target: "main"}}
				cfg.ResolvePRHead = func(context.Context, PR) (PRHead, error) { return PRHead{SHA: head, CommitCount: 2}, nil }
				all, report, err := Build(t.Context(), cfg)
				if err != nil || len(report.OmittedBodies) != 0 || !strings.Contains(all.Diff, "diff --git a/ui/src/Alpha.tsx") || !strings.Contains(all.Diff, "show a decision card") {
					t.Fatalf("full PR lost a change: %v, omissions %v", err, report.OmittedBodies)
				}
				cfg.MaxDiffBytes = 350
				for _, tc := range []struct {
					number            int
					title, body, want string
				}{
					{1, "Deployment log", "", "ui/src/ReviewCard.tsx"},
					{2, "Deployment log", "Alpha is unrelated.", "ui/src/DeploymentLog.tsx"},
					{3, "Deployment log", "Update ReviewCard.tsx", "ui/src/ReviewCard.tsx"},
				} {
					t.Run(fmt.Sprintf("issue-%d", tc.number), func(t *testing.T) {
						input := cfg
						input.Issue.Number, input.Issue.Title, input.Issue.Body = tc.number, tc.title, tc.body
						got, report, err := Build(t.Context(), input)
						if err != nil {
							t.Fatal(err)
						}
						var wantSubjects []string
						if tc.number == 1 {
							wantSubjects = []string{"fix(ui): #1 replace the form"}
						}
						if !slices.Equal(report.IssueCommitSubjects, wantSubjects) {
							t.Errorf("issue #%d: got commit subjects %q, want %q", tc.number, report.IssueCommitSubjects, wantSubjects)
						}
						if got.CanClassify() || !slices.Equal(got.ChangedPaths, all.ChangedPaths) || len(report.OmittedBodies) != 2 || len(got.Diff) > cfg.MaxDiffBytes {
							t.Errorf("issue #%d: classifiable %t, paths %v, omissions %v, diff size %d", tc.number, got.CanClassify(), got.ChangedPaths, report.OmittedBodies, len(got.Diff))
						}
						if !strings.Contains(got.Diff, tc.want) || len(got.Sources) == 0 || got.Sources[0].Path != tc.want {
							t.Errorf("issue #%d: paths %v, omitted %d, want %s first, got diff %s", tc.number, got.ChangedPaths, len(report.OmittedBodies), tc.want, got.Diff)
						}
					})
				}
			})
		}
	})
	t.Run("source limits on autonomous fixer changes", func(t *testing.T) {
		git("switch", "-c", "fixer")
		t.Cleanup(func() { git("switch", "main") })
		for i := range sourceFileLimit + 1 {
			write(fmt.Sprintf("ui/src/Use%02d.tsx", i), "WorkerEvent\n")
		}
		git("add", "ui")
		git("commit", "-m", "Add existing consumers")
		base := git("rev-parse", "HEAD")
		for _, tc := range []struct {
			name, extra                       string
			files, maxSource, maxDiff, maxDoc int
			wantOptional, wantClassifiable    bool
		}{
			{"consumer cap", "", 1, 0, 0, 0, true, true},
			{"current file cap", ".github/workflows/agent-docs.yaml", sourceFileLimit + 1, 0, 0, 0, true, true},
			{"byte cap", ".github/workflows/agent-control.yaml", 2, 28, 0, 0, true, true},
			{"product change", "engine/src/main/Worker.java", 1, 0, 0, 0, false, true},
			{"other workflow", ".github/workflows/release.yaml", 1, 0, 0, 0, false, true},
			{"incomplete patch", "", 1, 0, 20, 0, false, false},
			{"incomplete help", "", 1, 0, 0, 4, false, false},
		} {
			t.Run(tc.name, func(t *testing.T) {
				git("switch", "--detach", base)
				file := "WorkerEvent.go"
				if tc.files > 1 {
					file = "publish.go"
				}
				for i := range tc.files {
					write(fmt.Sprintf("tools/autonomous-fixer/internal/fixer/%d/%s", i, file), "package fixer\n")
				}
				if tc.extra != "" {
					write(tc.extra, "updated\n")
				}
				git("add", "tools")
				if tc.extra != "" {
					git("add", tc.extra)
				}
				git("commit", "-m", "Update the worker")
				sha := git("rev-parse", "HEAD")
				cfg := Config{
					RepositoryPath: dir, Repository: "owner/repo", DocsRef: sha, AutoRetrieve: true,
					DocsPaths: []string{"help/docs/widget.md"}, ResolvePRHead: singleCommitPRHead,
					Issue:          Issue{Number: 1, Title: "WorkerEvent", PRs: []PR{{Number: 2, MergeSHA: sha, Target: "main"}}},
					MaxSourceBytes: tc.maxSource, MaxDiffBytes: tc.maxDiff, MaxDocBytes: tc.maxDoc,
				}
				got, _, err := Build(t.Context(), cfg)
				if err != nil {
					t.Fatal(err)
				}
				if got.Complete || got.OnlyMissingMappings || got.OnlyOptionalRetrievalGaps != tc.wantOptional || got.CanClassify() != tc.wantClassifiable {
					t.Fatalf("complete=%t optional=%t mappings=%t classifiable=%t, want optional=%t classifiable=%t, gaps=%v", got.Complete, got.OnlyOptionalRetrievalGaps, got.OnlyMissingMappings, got.CanClassify(), tc.wantOptional, tc.wantClassifiable, got.Limitations)
				}
			})
		}
	})
	t.Run("excerpt from oversized pages", func(t *testing.T) {
		git("switch", "-c", "large-help")
		t.Cleanup(func() { git("switch", "main") })
		long := strings.Repeat("Supporting text. ", 9000)
		write("help/docs/widget.md", "## WidgetPanel\nOpen the widget.\n## Appendix\n"+long)
		write("help/docs/linked.md", "## Appendix\n"+long)
		git("add", "help/docs")
		git("commit", "-m", "Expand the guides")
		large := c
		large.DocsRef = git("rev-parse", "HEAD")
		large.MaxDocBytes = 1_000_000
		packet, _, err := Build(context.Background(), large)
		if err != nil || !packet.CanClassify() || len(packet.HelpExcerpts) == 0 {
			t.Fatalf("short section on oversized page should reach Jev: %v", err)
		}
	})
	t.Run("local link limit with missing mappings", func(t *testing.T) {
		git("switch", "-c", "many-links")
		t.Cleanup(func() { git("switch", "main") })
		var guide strings.Builder
		guide.WriteString("WidgetPanel current\n")
		for i := range 24 {
			path := fmt.Sprintf("linked-%02d.md", i)
			fmt.Fprintf(&guide, "[Details](%s)\n", path)
			write("help/docs/"+path, "Supporting detail\n")
		}
		write("help/docs/widget.md", guide.String())
		git("add", "help/docs")
		git("commit", "-m", "Add links to supporting guides")
		withLinks := c
		withLinks.DocsRef = git("rev-parse", "HEAD")

		for _, tc := range []struct {
			name                               string
			maxDiff, maxDoc, maxSource         int
			wantClassifiable, wantOptionalGaps bool
		}{
			{"complete diff and selected evidence", 0, 0, 0, true, true},
			{"truncated diff", 60, 0, 0, false, false},
			{"truncated help", 0, 4, 0, false, false},
			{"truncated source", 0, 0, 1, true, false},
		} {
			t.Run(tc.name, func(t *testing.T) {
				cfg := withLinks
				cfg.MaxDiffBytes = tc.maxDiff
				cfg.MaxDocBytes = tc.maxDoc
				cfg.MaxSourceBytes = tc.maxSource
				p, _, err := Build(t.Context(), cfg)
				if err != nil {
					t.Fatal(err)
				}
				if p.Complete || p.OnlyMissingMappings || !slices.Contains(p.Limitations, "Local links exceeded the page limit.") {
					t.Errorf("Build() complete = %t, only missing mappings = %t, limitations = %v, want the local link limit", p.Complete, p.OnlyMissingMappings, p.Limitations)
				}
				if p.CanClassify() != tc.wantClassifiable || p.OnlyOptionalRetrievalGaps != tc.wantOptionalGaps {
					t.Errorf("Build() classifiable = %t, only optional retrieval gaps = %t, want %t and %t, limitations = %v", p.CanClassify(), p.OnlyOptionalRetrievalGaps, tc.wantClassifiable, tc.wantOptionalGaps, p.Limitations)
				}
			})
		}
	})
	// A documentation-only change with a resolved link can complete the plan.
	write("help/docs/widget.md", "WidgetPanel final [details](linked.md)\n")
	git("add", "help/docs/widget.md")
	git("commit", "-m", "documentation only")
	docCommit := git("rev-parse", "HEAD")
	docOnly := Config{RepositoryPath: dir, Repository: "owner/repo", DocsRef: docCommit, AutoRetrieve: true, Issue: Issue{Number: 3, Title: "WidgetPanel linked", PRs: []PR{{Number: 4, MergeSHA: docCommit, Target: "main"}}}, ResolvePRHead: singleCommitPRHead}
	complete, _, err := Build(context.Background(), docOnly)
	if err != nil || !complete.Complete {
		t.Fatalf("complete documentation plan: %+v %v", complete.Limitations, err)
	}
	c.MaxDiffBytes = 60
	p, _, e = Build(context.Background(), c)
	if e != nil || p.CanClassify() {
		t.Fatal("sent an incomplete implementation diff to the classifier", e)
	}
	c.MaxDiffBytes = 0
	c.MaxDocBytes = 4
	p, _, e = Build(context.Background(), c)
	if e != nil || p.CanClassify() || !strings.Contains(joined(p.Limitations), "budget truncated") {
		t.Fatal("documentation truncation not reported")
	}
}

func TestRetrievalMappingsAndBuildOnly(t *testing.T) {
	paths := []string{
		"ui/src/components/UserMenu.tsx",
		"ui/src/pages/ChainGraphView.tsx",
		"ui/src/components/admin_tools/design-templates/DesignTemplates.tsx",
		"ui/src/components/services/context/ContextServiceList.tsx",
		"ui/src/components/services/mcp/McpServiceList.tsx",
		"schemas/src/main/resources/conf-model/element/service-call.schema.yaml",
	}
	want := []string{"2__General_Functions/readme.md", "1__Graph/readme.md", "7__Design_Templates/readme.md", "4__Context/readme.md", "5__MCP/readme.md", "6__Service_Call/readme.md"}
	got := autoDocumentationCandidates(paths)
	if len(got) != len(want) {
		t.Fatalf("mappings: %+v", got)
	}
	for i := range want {
		if !strings.HasSuffix(got[i].CurrentPath, want[i]) {
			t.Errorf("mapping %s: %s", paths[i], got[i].CurrentPath)
		}
	}
	if !buildOnly([]string{"engine/Dockerfile", "infrastructure/docker/docker-compose.yml"}) || buildOnly([]string{"engine/Dockerfile", "ui/src/pages/Chains.tsx"}) {
		t.Fatal("build-only classification")
	}
}
