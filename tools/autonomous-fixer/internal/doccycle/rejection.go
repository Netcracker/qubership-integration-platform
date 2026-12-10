package doccycle

import "errors"

type RejectionCode string

const (
	RejectedResultFormat     RejectionCode = "rejected-result-format"
	RejectedObservationCount RejectionCode = "author-observation-count"
	RejectedObservationStage RejectionCode = "author-observation-stage"
	RejectedInitialSnapshot  RejectionCode = "author-initial-snapshot"
	RejectedSnapshotMismatch RejectionCode = "author-snapshot-mismatch"
	RejectedCandidate        RejectionCode = "author-candidate-mismatch"
	RejectedInvocation       RejectionCode = "author-invocation-mismatch"
	RejectedEntry            RejectionCode = "author-entry-invalid"
	RejectedScope            RejectionCode = "author-scope-invalid"
	RejectedReview           RejectionCode = "author-unexpected-review"
	RejectedQuestion         RejectionCode = "author-unexpected-question"
	RejectedQuestionInvalid  RejectionCode = "author-question-invalid"
	RejectedFindings         RejectionCode = "author-unexpected-findings"
	RejectedEvidence         RejectionCode = "author-invalid-evidence"
	RejectedClaimEvidence    RejectionCode = "author-invalid-claim-evidence"
	RejectedDecision         RejectionCode = "author-decision-mismatch"
	RejectedDecisionInvalid  RejectionCode = "author-decision-invalid"
	RejectedIssueComment     RejectionCode = "author-issue-comment-missing"
	RejectedNoChangeEdits    RejectionCode = "author-no-change-edits"
	RejectedPRDescription    RejectionCode = "author-pr-description-missing"
	RejectedHelpPatch        RejectionCode = "author-help-patch-missing"
	RejectedEvidenceMissing  RejectionCode = "evidence-file-missing"
	RejectedEvidenceEmpty    RejectionCode = "evidence-file-empty"
	RejectedEvidenceRelative RejectionCode = "evidence-path-relative"
	RejectedEvidenceFileType RejectionCode = "evidence-file-type"
	RejectedEvidenceScope    RejectionCode = "evidence-scope"
	RejectedChecksMissing    RejectionCode = "checks-missing"
	RejectedCheckConfig      RejectionCode = "checks-config-invalid"
	RejectedCheckResult      RejectionCode = "check-result-invalid"
	RejectedCheckFailed      RejectionCode = "check-failed"
	RejectedCheckEvidence    RejectionCode = "check-evidence-missing"
)

type rejection struct {
	cause error
	code  RejectionCode
}

func (r *rejection) Error() string { return r.cause.Error() }

func (r *rejection) Unwrap() error { return r.cause }

// Reject attaches a public diagnostic code without replacing the underlying error.
func Reject(code RejectionCode, cause error) error {
	return &rejection{cause: cause, code: code}
}

// RejectionCodeOf returns an empty code for errors without a documentation diagnostic.
func RejectionCodeOf(err error) string {
	var rejected *rejection
	if errors.As(err, &rejected) {
		return string(rejected.code)
	}
	return ""
}
