package docpacket

import (
	"context"
	"os"
	"os/exec"
	"path/filepath"
	"slices"
	"strings"
	"testing"
)

func TestBuildUsesOnlyCommitsExplicitlyScopedToIssue(t *testing.T) {
	dir := t.TempDir()
	git := func(args ...string) string {
		t.Helper()
		out, err := exec.Command("git", append([]string{"-C", dir}, args...)...).CombinedOutput()
		if err != nil {
			t.Fatalf("git %v: %v %s", args, err, out)
		}
		return strings.TrimSpace(string(out))
	}
	commit := func(path, contents, message string) string {
		t.Helper()
		file := filepath.Join(dir, path)
		if err := os.MkdirAll(filepath.Dir(file), 0755); err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(file, []byte(contents+"\n"), 0644); err != nil {
			t.Fatal(err)
		}
		git("add", path)
		git("commit", "-m", message)
		return git("rev-parse", "HEAD")
	}
	git("init", "-b", "main")
	git("config", "user.email", "test@example.com")
	git("config", "user.name", "Test")
	const docs = "help/docs/current.md"
	const firstPath = "ai/assessment.go"
	const secondPath = "ai/intent.go"
	const siblingPath = "ui/sibling.tsx"
	initial := commit(docs, "Current help", "Initial")
	git("switch", "-c", "feature")
	first := commit(firstPath, "Resolve each service call", "Record the assessment\n\nRefs #688, #689")
	sibling := commit(siblingPath, "Add a sibling button", "This change mentions #688 as context")
	second := commit(secondPath, "Record the HTTP method", "Record the intent\n\nRefs: owner/repo#688")
	git("switch", "main")
	base := commit("main.go", "Add main", "Update the default branch\n\nRefs #688")
	git("merge", "--no-ff", second, "-m", "Merge shared work")
	merged := git("rev-parse", "HEAD")

	config := func(merge, head string, count int, commits ...string) Config {
		return Config{
			RepositoryPath: dir, Repository: "owner/repo", DocsRef: merge, DocsPaths: []string{docs},
			Issue: Issue{Number: 688, Title: "Record one API resolution assessment per call", PRs: []PR{{Number: 1095, MergeSHA: merge, Target: "main", Commits: commits}}},
			ResolvePRHead: func(context.Context, PR) (PRHead, error) {
				return PRHead{SHA: head, CommitCount: count}, nil
			},
		}
	}

	t.Run("related commits enclose an unrelated commit", func(t *testing.T) {
		p, r, err := Build(t.Context(), config(merged, second, 3, second, first))
		if err != nil {
			t.Fatal(err)
		}
		if !p.Complete || !slices.Equal(p.ChangedPaths, []string{firstPath, secondPath}) ||
			strings.Contains(p.Diff, siblingPath) || strings.Contains(p.Diff, "main.go") {
			t.Fatalf("Build() included incorrect scope. Paths: %v, complete: %t, diff: %s", p.ChangedPaths, p.Complete, p.Diff)
		}
		if len(r.PRs) != 2 || r.PRs[0].DiffTipSHA != first || r.PRs[0].BaseSHA != initial ||
			r.PRs[1].DiffTipSHA != second || r.PRs[1].BaseSHA != sibling ||
			r.PRs[0].MergeSHA != merged || r.PRs[1].MergeSHA != merged {
			t.Errorf("Build() reports = %+v, want commit ranges for %s and %s in merge %s", r.PRs, first, second, merged)
		}
	})

	t.Run("parent packet with children that share a commit", func(t *testing.T) {
		cfg := config(merged, second, 3, second)
		covered := []PR{{Number: 1095, MergeSHA: merged, Target: "main", Commits: []string{first}}}
		cfg.Issue.RelatedDocumentation = []RelatedDocumentation{
			{Issue: 689, PlanID: "child-review", CommentID: 1, ImplementingPRs: covered, Decision: "needed"},
			{Issue: 690, PlanID: "duplicate-review", CommentID: 2, ImplementingPRs: covered, Decision: "no_change"},
		}
		p, r, err := Build(t.Context(), cfg)
		if err != nil {
			t.Fatal(err)
		}
		if p.CanClassify() || !slices.Equal(p.ChangedPaths, []string{secondPath}) ||
			strings.Contains(p.Diff, firstPath) || strings.Contains(p.Diff, siblingPath) ||
			len(r.PRs) != 1 || r.PRs[0].DiffTipSHA != second {
			t.Errorf("Build() included more than the parent's residual implementation. Paths: %v, reports: %v, diff: %s", p.ChangedPaths, r.PRs, p.Diff)
		}
	})

	t.Run("commit on the target branch", func(t *testing.T) {
		p, r, err := Build(t.Context(), config(merged, second, 3, base))
		if err == nil || !strings.Contains(err.Error(), "outside the verified PR history") || p.Complete || len(r.PRs) != 0 {
			t.Errorf("Build() accepted the target-branch commit. Reports: %v, complete: %t, error: %v", r.PRs, p.Complete, err)
		}
	})

	t.Run("incidental mention", func(t *testing.T) {
		p, r, err := Build(t.Context(), config(merged, second, 3, sibling))
		if err == nil || !strings.Contains(err.Error(), "explicit reference to issue #688") || p.Complete || len(r.PRs) != 0 {
			t.Errorf("Build() treated a mention as implementation evidence. Reports: %v, complete: %t, error: %v", r.PRs, p.Complete, err)
		}
	})

	t.Run("scoped patch changed before merge", func(t *testing.T) {
		git("switch", "feature")
		amended := commit(firstPath, "Resolve each service call with catalog evidence", "Amend the behavior")
		git("switch", "-c", "later-main", base)
		git("merge", "--no-ff", amended, "-m", "Merge amended shared work")
		merge := git("rev-parse", "HEAD")
		cfg := config(merge, amended, 4, first)
		cfg.SourcePaths = []string{firstPath}
		p, _, err := Build(t.Context(), cfg)
		if err != nil {
			t.Fatal(err)
		}
		if p.CanClassify() || !strings.Contains(strings.Join(p.Limitations, " "), "Its patch differs from merge "+merge) ||
			!strings.Contains(p.Diff, "+Resolve each service call\n") || len(p.Sources) != 1 ||
			p.Sources[0].Content != "Resolve each service call with catalog evidence\n" {
			t.Errorf("Build() lost the historical and current behavior distinction. Limitations: %v, diff: %s, sources: %v", p.Limitations, p.Diff, p.Sources)
		}
	})
}

func TestFixTrailerIdentifiesTheScopedIssue(t *testing.T) {
	if !ExplicitIssueReference("Correct deployment metadata\n\nFix #688", "owner/repo", 688) {
		t.Fatal("Fix trailer did not identify issue #688")
	}
}
