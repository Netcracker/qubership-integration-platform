package main

import (
	"bytes"
	"encoding/json"
	"strings"
	"testing"

	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/docgithub"
)

func TestPublicationHoldRetry(t *testing.T) {
	plan := docgithub.Plan{ID: "test-plan", Repository: "org/repo"}
	hold := &docgithub.ReviewHold{Reason: docgithub.OverlappingDocsPR, PullRequests: []int{42}}
	for _, tc := range []struct {
		status string
		retry  bool
	}{
		{"planned", false},
		{"publishing", true},
	} {
		t.Run(tc.status, func(t *testing.T) {
			var log bytes.Buffer
			if err := writePublicationHold(&log, plan, docgithub.Publication{Status: tc.status}, hold); err != nil {
				t.Fatal(err)
			}
			var result struct {
				Retry   *bool  `json:"retry_publication"`
				Message string `json:"message"`
			}
			if err := json.Unmarshal(log.Bytes(), &result); err != nil || result.Retry == nil || *result.Retry != tc.retry || !strings.Contains(result.Message, "/pull/42") {
				t.Fatalf("Unexpected publication response %s, error %v", log.String(), err)
			}
		})
	}
}
