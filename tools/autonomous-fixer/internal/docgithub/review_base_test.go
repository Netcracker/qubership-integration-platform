package docgithub

import (
	"errors"
	"slices"
	"strings"
	"testing"
)

const mapperComponent = "ui/src/components/mapper/MappingTableView.tsx"

func modified(path string) map[string]string {
	return map[string]string{"filename": path, "status": "modified", "patch": "@@ -1 +1 @@\n-Old\n+New"}
}

func TestPublishAfterIndependentChanges(t *testing.T) {
	for _, tc := range []struct {
		name  string
		files []map[string]string
	}{
		{"independent changes", []map[string]string{modified("tools/autonomous-fixer/internal/fixer/controller.go"), modified(".github/workflows/agent-work.yaml"), modified(mapperComponent), modified("ui/tests/components/mapper/MappingTableView.test.tsx")}},
		{"root component test", []map[string]string{modified("ui/tests/components/ServicesList.test.tsx")}},
		{"new independent test", []map[string]string{{"filename": "engine/src/test/java/org/example/HttpSenderDependencyBinderTest.java", "status": "added"}}},
		{"modified independent test", []map[string]string{modified("engine/src/test/java/org/example/HttpSenderDependencyBinderTest.java")}},
		{"unrelated page in existing navigation", []map[string]string{modified("help/docs/elements/readme.md")}},
		{"unchanged link beside an edit", []map[string]string{{"filename": "help/docs/other/readme.md", "status": "modified", "patch": "@@ -10,2 +10,2 @@\n-Old\n+New\n [Graph](../readme.md#graph)"}}},
		{"independent Markdown page", []map[string]string{modified("help/docs/other/README.MDX")}},
	} {
		t.Run(tc.name, func(t *testing.T) {
			plan, run, source := publicationFixture(t, true)
			setup := func(t *testing.T) (*Client, *publicationAPI) {
				t.Helper()
				c, api := apiFixture(t, plan)
				api.head = strings.Repeat("e", 40)
				api.mainFiles = tc.files
				return c, api
			}
			t.Run("preview", func(t *testing.T) {
				c, api := setup(t)
				preview, err := Publish(t.Context(), c, plan, run, PublishOptions{Actor: "alice", SourcePath: source})
				if err != nil || preview.Status != "planned" || api.commentCreates+api.prCreates+api.branchCreates != 0 {
					t.Errorf("preview = %s, %v, want a plan without writes", preview.Status, err)
				}
			})
			t.Run("apply", func(t *testing.T) {
				c, api := setup(t)
				result, err := Publish(t.Context(), c, plan, run, PublishOptions{Actor: "alice", SourcePath: source, Apply: true})
				if err != nil || result.PRNumber == 0 || result.Plan == nil || result.Plan.BaseSHA != plan.BaseSHA {
					t.Errorf("publication = %s, %v, want a PR on the original base", result.Status, err)
				}
				if api.treeSource != plan.BaseSHA || !slices.Equal(api.commitParents, []string{plan.BaseSHA}) {
					t.Errorf("tree source = %q, parents = %q, want both from %s", api.treeSource, api.commitParents, plan.BaseSHA)
				}
			})
		})
	}
}

func TestPublishRejectsDependentOrUnverifiedChanges(t *testing.T) {
	for _, tc := range []struct {
		name  string
		files []map[string]string
	}{
		{"removed test", []map[string]string{{"filename": "engine/src/test/java/org/example/HttpSenderDependencyBinderTest.java", "status": "removed"}}},
		{"test fixture", []map[string]string{modified("engine/src/test/resources/settings.yaml")}},
		{"root test utility", []map[string]string{modified("ui/tests/components/ServicesList.tsx")}},
		{"root component", []map[string]string{modified("ui/src/components/ServicesList.tsx")}},
		{"selected page", []map[string]string{modified("help/docs/selected.md")}},
		{"new link target", []map[string]string{modified("help/docs/guide/readme.md")}},
		{"incoming link", []map[string]string{{"filename": "help/docs/other/readme.md", "status": "modified", "patch": "@@ -1 +1 @@\n-Old\n+[Graph](../readme.md#graph)"}}},
		{"missing help patch", []map[string]string{{"filename": "help/docs/other/readme.md", "status": "modified"}}},
		{"new page", []map[string]string{{"filename": "help/docs/other.md", "status": "added"}}},
		{"removed page", []map[string]string{{"filename": "help/docs/other.md", "status": "removed"}}},
		{"help asset", []map[string]string{modified("help/docs/image.svg")}},
		{"help changed", []map[string]string{modified("help/docs/readme.md")}},
		{"source changed", []map[string]string{modified("engine/file.go")}},
		{"instructions changed", []map[string]string{modified(".agents/skills/docs-authoring/SKILL.md")}},
		{"new component", []map[string]string{{"filename": mapperComponent, "status": "added"}}},
		{"renamed help", []map[string]string{{"filename": "tools/autonomous-fixer/old.md", "previous_filename": "help/docs/readme.md", "status": "renamed"}}},
		{"unknown comparison", nil},
		{"removed incoming link", []map[string]string{{"filename": "help/docs/other/readme.md", "status": "modified", "patch": "@@ -1 +1 @@\n-[Graph](../readme.md#graph)\n+New"}}},
	} {
		t.Run(tc.name, func(t *testing.T) {
			plan, run, source := publicationFixture(t, true)
			c, api := apiFixture(t, plan)
			api.head = strings.Repeat("e", 40)
			api.mainFiles = tc.files
			for _, apply := range []bool{false, true} {
				_, err := Publish(t.Context(), c, plan, run, PublishOptions{Actor: "alice", SourcePath: source, Apply: apply})
				if !errors.Is(err, errStaleBase) || api.commentCreates+api.prCreates+api.branchCreates != 0 {
					t.Errorf("apply=%v: got %v, want stale base without writes", apply, err)
				}
			}
		})
	}
}

func TestProductNoChangeStillRequiresTheOriginalHead(t *testing.T) {
	plan, run, source := publicationFixture(t, false)
	c, api := apiFixture(t, plan)
	api.head = strings.Repeat("e", 40)
	api.mainFiles = []map[string]string{{"filename": "tools/autonomous-fixer/internal/fixer/controller.go", "status": "modified"}}
	_, err := Publish(t.Context(), c, plan, run, PublishOptions{Actor: "alice", SourcePath: source, Apply: true})
	if !errors.Is(err, errStaleBase) || api.closeCalls+api.doneCalls+api.commentCreates != 0 {
		t.Fatalf("automatic completion returned %v, want stale base without writes", err)
	}
}

func TestPublishChecksTheWholeComparisonAndTheCurrentIssue(t *testing.T) {
	plan, run, source := publicationFixture(t, true)
	file := modified("tools/autonomous-fixer/internal/fixer/controller.go")
	for _, tc := range []struct {
		name    string
		change  func(*publicationAPI)
		wantErr error
	}{
		{"comparison limit", func(api *publicationAPI) {
			for len(api.mainFiles) < 300 {
				api.mainFiles = append(api.mainFiles, file)
			}
		}, errStaleBase},
		{"diverged", func(api *publicationAPI) { api.headComparison = "diverged" }, errStaleBase},
		{"implementation changed", func(api *publicationAPI) { api.implementationSHA = strings.Repeat("f", 40) }, errImplementationChanged},
		{"main moved twice", func(api *publicationAPI) {
			api.publicationWrite = func(state Publication) {
				if state.BranchWrite == branchAttempted {
					api.head = strings.Repeat("f", 40)
				}
			}
		}, errStaleBase},
	} {
		t.Run(tc.name, func(t *testing.T) {
			c, api := apiFixture(t, plan)
			api.head = strings.Repeat("e", 40)
			api.mainFiles = []map[string]string{file}
			tc.change(api)
			_, err := Publish(t.Context(), c, plan, run, PublishOptions{Actor: "alice", SourcePath: source, Apply: true})
			if !errors.Is(err, tc.wantErr) || api.prCreates+api.branchCreates+api.closeCalls+api.doneCalls != 0 {
				t.Fatalf("Publish() = %v, created %d branches and %d PRs, want %v before creating either", err, api.branchCreates, api.prCreates, tc.wantErr)
			}
		})
	}
}

func TestReviewInputsProtectCitedFilesAndComponents(t *testing.T) {
	var c Candidate
	c.dependencies.addEvidence([]byte(`ServiceFactoryTest.java:24
HttpSenderDependencyBinder.java:12
ui/src/components/ai/AiDecisionCard.tsx:40
DeploymentMappingTableView.tsx and MappingTableView.tsx:51
tools/autonomous-fixer/cmd/docs-agent/main.go:100`))
	for _, p := range []string{
		"engine/src/test/java/ServiceFactoryTest.java",
		"engine/src/test/java/HttpSenderDependencyBinderTest.java",
		"ui/src/components/ai/AiAssistant.tsx",
		"ui/tests/components/ai/Assistant.test.tsx",
		"ui/tests/components/AiDecisionCard.test.tsx",
		"ui/tests/components/MappingTableView.test.tsx",
		"ui/src/components/mapper/MappingTableView.tsx",
		"ui/src/components/Navigation.tsx",
		"tools/autonomous-fixer/cmd/docs-agent/main.go",
		"tools/autonomous-fixer/AGENTS.md",
	} {
		if c.independentChange(comparedFile{Filename: p, Status: "modified"}) {
			t.Errorf("accepted a change to %s", p)
		}
	}
}

func TestPublishClosedFixerIssueAfterUnrelatedProductEdit(t *testing.T) {
	fixer := []string{"tools/autonomous-fixer/internal/fixer/controller.go", ".github/workflows/agent-work.yaml"}
	for _, tc := range []struct {
		name, change           string
		paths                  []string
		open, moveAgain        bool
		previewErr, publishErr error
		status                 string
		done                   int
	}{
		{"unrelated UI", mapperComponent, fixer, false, false, nil, nil, "completed", 1},
		{"mixed implementation", mapperComponent, append(fixer, "ui/src/app.tsx"), false, false, errStaleBase, errStaleBase, "planned", 0},
		{"tooling changed", "tools/autonomous-fixer/internal/docgithub/intake.go", fixer, false, false, errStaleBase, errStaleBase, "planned", 0},
		{"help changed", "help/docs/other.md", fixer, false, false, errStaleBase, errStaleBase, "planned", 0},
		{"issue still open", mapperComponent, fixer, true, false, errStaleBase, errStaleBase, "planned", 0},
		{"second advance", mapperComponent, fixer, false, true, nil, errStaleBase, "superseded", 0},
	} {
		t.Run(tc.name, func(t *testing.T) {
			plan, run, source := publicationFixtureForPaths(t, false, false, tc.paths)
			if tc.open {
				plan.IssueState, plan.ID = "open", ""
				plan.ID = Digest(plan)
			}
			setup := func(t *testing.T) (*Client, *publicationAPI) {
				t.Helper()
				client, api := apiFixture(t, plan)
				api.state = plan.IssueState
				api.head = strings.Repeat("e", 40)
				api.mainFiles = []map[string]string{modified(tc.change)}
				return client, api
			}
			t.Run("preview", func(t *testing.T) {
				client, api := setup(t)
				_, err := Publish(t.Context(), client, plan, run, PublishOptions{Actor: "alice", SourcePath: source})
				if !errors.Is(err, tc.previewErr) || api.commentCreates+api.doneCalls+api.closeCalls != 0 {
					t.Errorf("preview returned %v, want %v without writes", err, tc.previewErr)
				}
			})
			t.Run("apply", func(t *testing.T) {
				client, api := setup(t)
				if tc.moveAgain {
					api.publicationWrite = func(state Publication) {
						if state.ProjectDoneAttempted {
							api.head = strings.Repeat("f", 40)
						}
					}
				}
				result, err := Publish(t.Context(), client, plan, run, PublishOptions{Actor: "alice", Apply: true, SourcePath: source})
				if !errors.Is(err, tc.publishErr) || result.Status != tc.status || api.doneCalls != tc.done || api.closeCalls != 0 {
					t.Errorf("publication = %s, %v, %d Done, %d closes, want %s, %v, %d Done, no closes", result.Status, err, api.doneCalls, api.closeCalls, tc.status, tc.publishErr, tc.done)
				}
			})
		})
	}
}

func TestFreshPublicationStopsAfterManualProjectCompletion(t *testing.T) {
	plan, run, source := publicationFixture(t, true)
	client, api := apiFixture(t, plan)
	api.head = strings.Repeat("e", 40)
	api.mainFiles = []map[string]string{modified(mapperComponent)}
	api.project = "DONE"
	for _, apply := range []bool{false, true} {
		_, err := Publish(t.Context(), client, plan, run, PublishOptions{Actor: "alice", SourcePath: source, Apply: apply})
		if !errors.Is(err, errProjectAlreadyDone) || api.commentCreates+api.prCreates+api.branchCreates+api.closeCalls+api.doneCalls != 0 {
			t.Errorf("apply=%v: got %v, want manual completion without writes", apply, err)
		}
	}
}

func TestReviewInputsIgnorePartialIdentifiers(t *testing.T) {
	var c Candidate
	c.dependencies.addEvidence([]byte("Scripted stubs, DeploymentStatusTag.tsx, MappingGapWait, NewHttpSender, UnrelatedScript"))
	for _, p := range []string{"ui/tests/components/Script.test.tsx", "ui/src/components/labels/StatusTag.tsx", "ui/src/components/mapper/Mapping.tsx", "engine/src/test/java/HttpSenderTest.java"} {
		if !c.independentChange(comparedFile{Filename: p, Status: "modified"}) {
			t.Errorf("a partial name blocked an unrelated change to %s", p)
		}
	}
}

func TestReviewMatchesRecordedPaths(t *testing.T) {
	paths := []string{"help/docs/extra.mdx", "ui/src/components/services/ServiceEditor.tsx", "engine/src/main/java/ChainBuilder.java"}
	plan, run, source := publicationFixtureForPaths(t, true, false, paths)
	for _, tc := range []struct {
		change string
		want   error
	}{
		{"help/docs/extra.md", nil},
		{"help/docs/extra.mdx", errStaleBase},
		{"ui/src/components/services/AnotherEditor.tsx", errStaleBase},
		{"ui/tests/components/ServiceEditor.test.tsx", errStaleBase},
		{"engine/src/test/java/ChainBuilderTest.java", errStaleBase},
	} {
		t.Run(tc.change, func(t *testing.T) {
			client, api := apiFixture(t, plan)
			api.head = strings.Repeat("e", 40)
			api.mainFiles = []map[string]string{modified(tc.change)}
			_, err := Publish(t.Context(), client, plan, run, PublishOptions{Actor: "alice", SourcePath: source})
			if !errors.Is(err, tc.want) {
				t.Errorf("preview after editing %s = %v, want %v", tc.change, err, tc.want)
			}
		})
	}
}

func TestReviewMatchesPathsInEvidence(t *testing.T) {
	c := Candidate{Files: []CandidateFile{{Path: "help/docs/another.md"}}}
	c.dependencies.addEvidence([]byte("See help/docs/extra.mdx:2 and help/docs/guide.md#notes"))
	for _, tc := range []struct {
		name        string
		independent bool
	}{
		{"help/docs/extra.md", true},
		{"help/docs/extra.mdx", false},
		{"help/docs/guide.md", false},
	} {
		file := comparedFile{Filename: tc.name, Status: "modified", Patch: "@@ -1 +1 @@\n-Old\n+New"}
		if got := c.independentChange(file); got != tc.independent {
			t.Errorf("independentChange(%q) = %t, want %t", tc.name, got, tc.independent)
		}
	}
}
