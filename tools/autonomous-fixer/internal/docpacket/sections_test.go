package docpacket

import (
	"slices"
	"strings"
	"testing"

	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/doctriage"
)

func TestHelpSectionsUseCurrentMappedOrChangedPages(t *testing.T) {
	const path = "help/docs/03__Admin_Tools/3__Audit/readme.md"
	const section = "## Entity Name\nClick the entity name to open it.\n\n```sh\n# A shell comment\n```\n"
	page := doctriage.Document{Path: path, Content: "# Audit\n\n" + section + "## Fields\nUnrelated field.\n"}
	issue := Issue{Title: "Audit table", Body: "Open the entity name"}
	if got := selectHelpSections(issue, "", autoDocumentationCandidates([]string{"ui/src/components/admin_tools/ActionsLog.tsx"}), nil, []doctriage.Document{page}); len(got) == 0 || got[0].Content != section {
		t.Fatalf("expected the exact entity section, got %v", got)
	}
	if got := selectHelpSections(Issue{Title: "Typography"}, "", autoDocumentationCandidates([]string{"ui/src/components/admin_tools/ActionsLog.tsx"}), nil, []doctriage.Document{page}); len(got) != 0 {
		t.Fatal("an incidental screen match displaced the full-page fallback")
	}
	renamed := []DocMapping{{ChangedPath: "help/docs/old.md", CurrentPath: path}}
	if got := selectHelpSections(Issue{Title: "Rename", Body: "entity name"}, "", nil, renamed, []doctriage.Document{page}); len(got) == 0 || got[0].Path != path {
		t.Fatal("resolved help page missing from excerpts", got)
	}
	if !slices.Contains(markdownSections(page.Content), section) || strings.Join(markdownSections(page.Content), "") != page.Content {
		t.Fatal("Markdown section boundaries changed the quoted text")
	}
}

func TestServerChangeFindsHelpByContent(t *testing.T) {
	pages := []doctriage.Document{
		{Path: "help/docs/platform/readme.md", Content: "# Platform logging\nAdjust the logging configuration."},
		{Path: "help/docs/chains/readme.md", Content: "# Session settings\nThe engine uses the Consul level for the first session. TraceMe enables DEBUG."},
	}
	sections := selectHelpSections(Issue{Title: "Missing first session", Body: "TraceMe enables DEBUG before Consul delivers the logging level."}, "", nil, nil, pages)
	if len(sections) == 0 || sections[0].Path != pages[1].Path {
		t.Fatalf("missing session logging contract: %v", sections)
	}
}

func TestImportRequestIncludesInstructionSection(t *testing.T) {
	page := doctriage.Document{Path: "help/docs/chains.md", Content: "## Chains Tab\nChain request status.\n## Chain requests\nChain request status.\n## Request status\nChain request status.\n#### Import Instructions Tab\nOnly selected entities are managed here.\n"}
	issue := Issue{Title: "Import API chainCommitRequests behavior is strange", Body: "Empty array. Setting deployAction changes import status."}
	sections := selectHelpSections(issue, "+ return restored.instructions().chainImportInstructionResults();", nil, nil, []doctriage.Document{page})
	packet := doctriage.Packet{ID: "sample", Scope: "import", Repository: "owner/repo", Issue: []byte(`{"number":1282}`), PartialContext: true, Documentation: []doctriage.Document{page}, HelpExcerpts: sections}
	req, err := doctriage.Request(packet, "jev")
	if err != nil {
		t.Fatal(err)
	}
	for _, doc := range req.State.(map[string]any)["documentation"].([]doctriage.Document) {
		if strings.Contains(doc.Content, "#### Import Instructions Tab") {
			return
		}
	}
	t.Fatal("Import Instructions Tab missing from the classifier request")
}

func TestMappedHelpPrefersSettingsNamedInTheTitle(t *testing.T) {
	const page = "help/docs/Testing/readme.md"
	const intro = "## Testing service\nTesting service production mode and the service address.\n"
	const overview = "## Production mode\nTesting service configuration, production mode and service address.\n"
	const example = "## Testing service example\nSet OTHER_PRODUCTION_MODE to change the testing service configuration.\n"
	const mode = "## Visibility\nSet `PRODUCTION_MODE` to false.\n"
	const address = "## Routing\nSet SERVICE_ADDRESS=http://example.test.\n"
	pages := []doctriage.Document{{Path: page, Content: intro + overview + example + address + mode}}
	mapped := []DocMapping{{CurrentPath: page}}
	issue := Issue{Title: "Testing service configuration with PRODUCTION_MODE", Body: "Check SERVICE_ADDRESS."}
	for _, diff := range []string{"+mode = PRODUCTION_MODE", "-mode = PRODUCTION_MODE"} {
		got := selectHelpSections(issue, diff, mapped, nil, pages)
		if len(got) != doctriage.MaxHelpSections || got[0].Content != mode || got[1].Content != address {
			t.Errorf("diff %q selected %v, want the exact mode and address before general instructions", diff, got)
		}
	}
	for _, title := range []string{"Testing service configuration", "Testing service configuration with PRODUCTION_MODE_V2"} {
		issue.Title = title
		sections := selectHelpSections(issue, "", mapped, nil, pages)
		for _, section := range sections {
			if section.Content == address {
				t.Errorf("title %q promoted a setting from the description alone", title)
			}
		}
	}
}

func TestOversizedTitleMatchDoesNotPromoteOtherSettings(t *testing.T) {
	const path = "help/docs/logging/readme.md"
	const content = "## Session logs\nSession events.\n## Session settings\nSession events.\n## Session details\nSession events.\n## Environment\nLOG_FORMAT defines the output.\n"
	page := doctriage.Document{Path: path, Content: content + "## Messages\nSESSION_STARTED " + strings.Repeat("x", doctriage.MaxHelpSectionBytes)}
	issue := Issue{Title: "Session events and SESSION_STARTED", Body: "Check LOG_FORMAT."}
	got := selectHelpSections(issue, "+SESSION_STARTED", nil, []DocMapping{{CurrentPath: path}}, []doctriage.Document{page})
	if len(got) != doctriage.MaxHelpSections {
		t.Fatalf("selected %d sections, want %d", len(got), doctriage.MaxHelpSections)
	}
	for _, section := range got {
		if !strings.HasPrefix(section.Content, "## Session") {
			t.Errorf("selected %q, want the session sections", strings.SplitN(section.Content, "\n", 2)[0])
		}
	}
}

func TestSetupSettingPreservesTheFirstTwoInstructions(t *testing.T) {
	const page = "help/docs/Testing/readme.md"
	const run = "## Run test cases in order\nRun the selected test cases in order.\n"
	const skip = "## Disabled test cases\nSkip disabled test cases.\n"
	const table = "## Test table\nSelect the rows.\n"
	const setup = "## Configuration\nSet MOCK_ENABLED to true.\n"
	const mode = "## Environment\nUse PRODUCTION_MODE for the service.\n"
	pages := []doctriage.Document{{Path: page, Content: run + skip + table + setup + mode}}
	resolved := []DocMapping{{CurrentPath: page}}
	issue := Issue{Title: "Run disabled test cases in order with MOCK_ENABLED", Body: "Set PRODUCTION_MODE to false."}
	for _, diff := range []string{
		"",
		"--- a/MOCK_ENABLED\n+++ b/MOCK_ENABLED\n MOCK_ENABLED=true\n+runInOrder()",
		"+OTHER_MOCK_ENABLED\n-MOCK_ENABLED_V2",
		"+PRODUCTION_MODE",
	} {
		got := selectHelpSections(issue, diff, nil, resolved, pages)
		if len(got) != 3 || got[0].Content != run || got[1].Content != skip || got[2].Content != setup {
			t.Errorf("diff %q selected %v, want run, skip and setup", diff, got)
		}
	}
	both := issue
	both.Title += " and PRODUCTION_MODE"
	for _, body := range []string{issue.Body, "Set MOCK_ENABLED and PRODUCTION_MODE to false."} {
		both.Body = body
		got := selectHelpSections(both, "+PRODUCTION_MODE", nil, resolved, pages)
		if len(got) != 3 || got[0].Content != mode || got[1].Content != run || got[2].Content != skip {
			t.Errorf("body %q selected %v, want the changed setting, run order, and disabled cases", body, got)
		}
	}
	const withSetting = "## Run test cases in order\nRun the selected test cases in order with MOCK_ENABLED.\n"
	pages[0].Content = withSetting + skip + table + setup + mode
	got := selectHelpSections(issue, "+runInOrder()", nil, resolved, pages)
	if len(got) != 3 || got[0].Content != withSetting || got[1].Content != skip || got[2].Content != table {
		t.Fatalf("selected %v, want no second setup section", got)
	}
}
