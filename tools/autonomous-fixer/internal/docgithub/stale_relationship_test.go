package docgithub

import (
	"testing"
)

func TestReconcileRetiresStaleCanonicalReviewAtSameRevision(t *testing.T) {
	c, a := relatedReviewFixture(t)
	a.reason, a.canonical = "DUPLICATE", 10
	a.completeRelatedPublication(t, false)
	prepared, err := Prepare(t.Context(), c, 1, 12)
	if err != nil {
		t.Fatal(err)
	}
	plan := bindRelationshipPlan(prepared.Plan)
	p := &publisher{client: c, plan: plan}
	if err := p.saveState(t.Context(), Publication{CandidateDigest: plan.PacketSHA256, Decision: "no_change", Status: "publishing", InitialIssueState: "closed"}); err != nil {
		t.Fatal(err)
	}
	a.reason, a.canonical = "COMPLETED", 0
	got, err := Reconcile(t.Context(), c, plan, PublishOptions{Actor: "alice", Apply: true})
	if err != nil || got.Status != "superseded" || a.doneCalls != 0 || a.commentCreates != 1 {
		t.Fatalf("reconcile after canonical change = %q, %v; %d project updates, %d comments", got.Status, err, a.doneCalls, a.commentCreates)
	}
}
