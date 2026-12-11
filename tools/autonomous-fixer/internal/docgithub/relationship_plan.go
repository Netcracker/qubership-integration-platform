package docgithub

import "github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/docpacket"

func (p *Plan) compactRelationshipEvidence() {
	if !p.hasChildReviews() && (p.Resolution == nil || p.Resolution.Canonical == nil) {
		return
	}
	p.RelationshipBasis = scheduleBasis(*p)
	p.RelatedDocumentation = nil
	p.Resolution = compactResolution(p.Resolution)
}

func (p Plan) hasChildReviews() bool {
	return len(p.RelatedDocumentation) > 0 || (p.RelationshipBasis != "" && p.Resolution == nil)
}

func compactResolution(resolution *IntakeResolution) *IntakeResolution {
	if resolution == nil || resolution.Canonical == nil {
		return resolution
	}
	c := resolution.Canonical
	return &IntakeResolution{Kind: resolution.Kind, Canonical: &docpacket.RelatedDocumentation{
		Issue: c.Issue, PlanID: c.PlanID, CommentID: c.CommentID, PullRequest: c.PullRequest,
		MergeSHA: c.MergeSHA, Decision: c.Decision,
	}}
}

func (p Plan) matchesPacketRelationships(children []docpacket.RelatedDocumentation) bool {
	if p.RelationshipBasis == "" {
		return Digest(p.RelatedDocumentation) == Digest(children)
	}
	return p.matchesRelationships(relationshipEvidence{Children: children})
}

func (p Plan) matchesRelationships(evidence relationshipEvidence) bool {
	if p.RelationshipBasis != "" {
		if Digest(p.Resolution) != Digest(compactResolution(evidence.Resolution)) {
			return false
		}
		withEvidence := p
		withEvidence.RelationshipBasis = ""
		withEvidence.RelatedDocumentation = evidence.Children
		withEvidence.Resolution = evidence.Resolution
		return scheduleBasis(withEvidence) == p.RelationshipBasis
	}
	return Digest(p.RelatedDocumentation) == Digest(evidence.Children) && Digest(p.Resolution) == Digest(evidence.Resolution)
}
