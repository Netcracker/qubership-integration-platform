package docgithub

import (
	"encoding/base64"
	"encoding/json"
	"fmt"
	"strings"
	"testing"

	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/docpacket"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/fixer"
)

func TestLargeParentEvidenceFitsTheRecoverablePublicationComment(t *testing.T) {
	legacy := parentPlanWithResults()
	for n := 0; n < 6; n++ {
		legacy.RelatedDocumentation = append(legacy.RelatedDocumentation, docpacket.RelatedDocumentation{
			Issue: n + 12, PlanID: strings.Repeat("d", 64), CommentID: int64(n + 51), Decision: "no_change",
			Title: fmt.Sprintf("Child request %d", n), Result: strings.Repeat("Documented behavior and source evidence. ", 350),
		})
	}
	plan := legacy
	plan.compactRelationshipEvidence()
	plan = bindRelationshipPlan(plan)
	if hold := plan.CheckPublicationSize(); hold != nil {
		t.Fatalf("CheckPublicationSize() = %v, want the parent to reach authoring", hold)
	}
	client, api := apiFixture(t, plan)
	p := &publisher{client: client, plan: plan, runDir: t.TempDir(), author: 99}
	state := Publication{Decision: "no_change", Status: "completed", IssueComment: "The merged child documentation covers the parent."}
	if err := p.saveState(t.Context(), state); err != nil {
		t.Fatalf("saveState() = %v, want a recoverable publication comment", err)
	}
	if len(api.comments) != 1 {
		t.Fatalf("saved comments = %d, want 1", len(api.comments))
	}
	recovered, err := RecoverPlan(t.Context(), client, plan.IssueNumber)
	if err != nil || recovered.ID != plan.ID {
		t.Fatalf("RecoverPlan() = %q, %v, want %q", recovered.ID, err, plan.ID)
	}
	if got, want := scheduleBasis(recovered), scheduleBasis(legacy); got != want {
		t.Errorf("recovered schedule basis = %q, want %q", got, want)
	}
}

func TestLegacyParentPublicationKeepsItsPlanAndScheduledBasis(t *testing.T) {
	const legacyID = "fb6d16e0b0789ac352c9bba86563fd9fcd8c472ec9ade39d1a9a08dffc511703"
	const legacyBasis = "655f91b54122b62409f287326947e2094536f33bbb503d4bbc52d5840517a624"
	var legacy Plan
	if err := json.Unmarshal([]byte(legacyParentReceiptPlan), &legacy); err != nil {
		t.Fatal(err)
	}
	plan := legacy
	plan.compactRelationshipEvidence()
	plan = bindRelationshipPlan(plan)
	if plan.ID == legacyID || scheduleBasis(plan) != legacyBasis {
		t.Fatalf("compact plan id = %q, basis = %q, want a new receipt identity with legacy basis %q", plan.ID, scheduleBasis(plan), legacyBasis)
	}
	client, api := apiFixture(t, plan)
	receipt, err := json.Marshal(map[string]any{"plan_id": legacyID, "plan": json.RawMessage(legacyParentReceiptPlan), "applied": true, "decision": "no_change", "status": "completed"})
	if err != nil {
		t.Fatal(err)
	}
	api.comments = []issueComment{{ID: 1, User: fixer.GitHubUser{ID: 99, Login: "agent-bot"},
		Body: marker(legacy) + "\nLegacy parent review.\n\n<!-- qip-docs-state:" + base64.StdEncoding.EncodeToString(receipt) + " -->"}}
	recovered, err := RecoverPlan(t.Context(), client, legacy.IssueNumber)
	if err != nil || recovered.ID != legacyID || !recovered.matchesRelationships(relationshipEvidence{Children: legacy.RelatedDocumentation}) {
		t.Fatalf("RecoverPlan() = %q, %v, want verified legacy plan %q", recovered.ID, err, legacyID)
	}
	hold, _, err := scheduleIssueBlock(t.Context(), client, client.API, plan, 99, ScheduledAttempt{})
	if err != nil || hold == nil || hold.Reason != "basis-already-published" {
		t.Errorf("scheduleIssueBlock() = %v, %v, want the compact plan deduplicated against the legacy basis", hold, err)
	}
}

func TestCompactPlanBindsChildResultsInThePreparedPacket(t *testing.T) {
	child := docpacket.RelatedDocumentation{
		Issue: 10, PlanID: strings.Repeat("d", 64), CommentID: 51, Decision: "no_change",
		Title: "Child request", Result: "Current help covers the child.",
	}
	plan, run, source := publicationFixtureRoute(t, true, false, child)
	if _, err := ValidateCandidate(t.Context(), plan, run, source); err != nil {
		t.Fatalf("ValidateCandidate() = %v, want the prepared child result accepted", err)
	}
	child.Result = "The review covers a different requirement."
	plan.RelationshipBasis = ""
	plan.RelatedDocumentation = []docpacket.RelatedDocumentation{child}
	plan.compactRelationshipEvidence()
	plan = bindRelationshipPlan(plan)
	if _, err := ValidateCandidate(t.Context(), plan, run, source); err == nil || err.Error() != "verified child reviews differ from publication plan" {
		t.Fatalf("ValidateCandidate() = %v, want changed child evidence rejected", err)
	}
}

func TestCompactDuplicateKeepsTheCanonicalLinkAndBindsItsEvidence(t *testing.T) {
	canonical := docpacket.RelatedDocumentation{
		Issue: 10, PlanID: strings.Repeat("d", 64), CommentID: 51, Decision: "no_change",
		Title: "Canonical request", Result: strings.Repeat("Documented behavior and source evidence. ", 1500),
	}
	plan := parentPlanWithResults()
	resolution := &IntakeResolution{Kind: resolveDuplicate, Canonical: &canonical}
	plan.Resolution = resolution
	plan.compactRelationshipEvidence()
	plan = bindRelationshipPlan(plan)
	if err := validatePublicationPlan(plan); err != nil {
		t.Fatal(err)
	}
	if got, want := plan.Resolution.comment(plan.Repository), resolution.comment(plan.Repository); got != want {
		t.Errorf("compact resolution comment = %q, want %q", got, want)
	}
	if hold := plan.CheckPublicationSize(); hold != nil || !plan.matchesRelationships(relationshipEvidence{Resolution: resolution}) {
		t.Fatalf("compact duplicate holds with %v or lost the verified canonical evidence", hold)
	}
	canonical.Result = "The current canonical review covers different requirements."
	if plan.matchesRelationships(relationshipEvidence{Resolution: resolution}) {
		t.Error("the compact plan accepted changed canonical evidence")
	}
}

func TestOversizedRequiredPublicationStateStopsBeforeAuthoring(t *testing.T) {
	plan := parentPlanWithResults()
	for n := 0; n < 800; n++ {
		plan.ImplementingPRs = append(plan.ImplementingPRs, docpacket.PR{Number: n + 2, MergeSHA: fmt.Sprintf("%040x", n), Target: "main"})
	}
	plan = bindRelationshipPlan(plan)
	hold := plan.CheckPublicationSize()
	if hold == nil || hold.Reason != "publication-plan-too-large" {
		t.Errorf("CheckPublicationSize() = %v, want publication-plan-too-large", hold)
	}
}

func parentPlanWithResults() Plan {
	return Plan{
		Version: "docs-plan-v2", Repository: "org/repo", IssueNumber: 1, IssueNodeID: "ISSUE",
		IssueTitle: "Parent request", IssueBodyHash: Digest("Body"), IssueState: "closed",
		DefaultBranch: "main", BaseSHA: strings.Repeat("a", 40), PacketSHA256: strings.Repeat("b", 64),
		Project: Project{Number: 12, ID: "PROJECT", ItemID: "ITEM", StatusFieldID: "FIELD", ReviewOptionID: "REVIEW", DoneOptionID: "DONE"},
	}
}

const legacyParentReceiptPlan = `{
	"packet_sha256":"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
	"issue_state":"closed",
	"version":"docs-plan-v2",
	"id":"fb6d16e0b0789ac352c9bba86563fd9fcd8c472ec9ade39d1a9a08dffc511703",
	"repository":"org/repo",
	"issue_number":1,
	"issue_node_id":"ISSUE",
	"issue_title":"Parent request",
	"issue_body_hash":"faaa4f6b40001667f44669448c95e384f2e64754738e59be24925c08fcf93d0e",
	"default_branch":"main",
	"base_sha":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
	"project":{"number":12,"id":"PROJECT","item_id":"ITEM","status_field_id":"FIELD","review_option_id":"REVIEW","done_option_id":"DONE","review_status":"","done_status":""},
	"implementing_prs":null,
	"related_documentation":[{"issue":10,"plan_id":"dddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddd","comment_id":51,"decision":"no_change","implementing_prs":null,"title":"Child request","result":"Current help covers the child."}]
}`
