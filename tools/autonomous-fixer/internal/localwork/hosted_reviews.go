package localwork

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"os/exec"
	"time"
)

func (d *engineeringRun) verifyReviewOutcome(ctx context.Context, home string, submission *hostedSubmission, submittedAtMillis int64, firstTurn bool) {
	success := submission.Outcome == "fixed" || submission.Outcome == "no-change"
	if d.reviewCalls == 0 {
		if submission.Outcome == "no-change" {
			*submission = hostedSubmission{Outcome: "blocked", Reason: "The unchanged PR head has no recorded reviewer call."}
		}
		return
	}
	canRecover := firstTurn && (submission.Outcome == "blocked" || submission.Outcome == "")
	if !success && !canRecover {
		return
	}
	if submittedAtMillis == 0 {
		submittedAtMillis = time.Now().UnixMilli()
	}
	err := d.checkHostedReviews(ctx, home, submittedAtMillis)
	if err == nil {
		return
	}
	var failure failedReview
	if firstTurn && errors.As(err, &failure) {
		d.callsBeforeRecovery = d.reviewCalls
		d.reviewFailure = failure
	}
	if success {
		*submission = hostedSubmission{Outcome: "blocked", Reason: err.Error() + ". Check report.json and the author step's provider-requests.json in the hosted evidence before retrying."}
	}
}

// OpenCode completes a subagent tool call at launch. Only the parent session records delivery.
func (d *engineeringRun) checkHostedReviews(ctx context.Context, home string, submittedAtMillis int64) error {
	if d.authorSessionID == "" {
		return fmt.Errorf("OpenCode did not identify the author session for review verification")
	}
	env, err := d.environmentFor(home, d.authorProfile)
	if err != nil {
		return err
	}
	cmd := exec.CommandContext(ctx, d.Config.RuntimeBinary, "session", "export", "--standalone", d.authorSessionID)
	cmd.Dir, cmd.Env = d.Config.Workspace, env
	data, err := cmd.Output()
	if err != nil {
		return fmt.Errorf("export the OpenCode author session for review verification: %w", err)
	}
	return checkReviewDelivery(data, d.authorSessionID, d.reviewCalls, d.callsBeforeRecovery, submittedAtMillis)
}

type failedReview string

func (e failedReview) Error() string { return string(e) }

func checkReviewDelivery(data []byte, session string, expectedLaunches, callsBeforeRecovery int, submittedAtMillis int64) error {
	var history struct {
		Info     struct{ ID string }
		Messages []struct {
			Type     string
			Time     struct{ Created int64 }
			Metadata struct{ Source, ChildID, State string }
			Content  []struct {
				Name, Type string
				State      struct {
					Status   string
					Metadata struct{ SessionID string }
				}
			}
		}
	}
	if json.Unmarshal(data, &history) != nil || history.Info.ID != session {
		return fmt.Errorf("OpenCode returned invalid review history for the author session")
	}
	pending := map[string]int{}
	sessions := map[string]bool{}
	var failed failedReview
	var fresh bool
	recordFailure := func(call int, reason string) error {
		if failed != "" || callsBeforeRecovery > 0 && call > callsBeforeRecovery {
			return fmt.Errorf("OpenCode could not complete reviewer call %d (%s)", call, reason)
		}
		failed = failedReview(fmt.Sprintf("OpenCode reviewer call %d failed (%s)", call, reason))
		return nil
	}
	launches := 0
	var lastResult, lastAuthor int64
	for _, msg := range history.Messages {
		switch msg.Type {
		case "assistant":
			if msg.Time.Created <= submittedAtMillis {
				lastAuthor = max(lastAuthor, msg.Time.Created)
			}
			for _, tool := range msg.Content {
				if tool.Type != "tool" || tool.Name != "subagent" {
					continue
				}
				launches++
				if tool.State.Status == "error" {
					sessions[tool.State.Metadata.SessionID] = true
					if err := recordFailure(launches, "tool error"); err != nil {
						return err
					}
					continue
				}
				id := tool.State.Metadata.SessionID
				if tool.State.Status != "completed" {
					return fmt.Errorf("OpenCode reviewer call %d has no confirmed terminal status", launches)
				}
				if id == "" {
					return fmt.Errorf("OpenCode reviewer call %d has no session ID", launches)
				}
				if launches > callsBeforeRecovery && !sessions[id] {
					fresh = true
				}
				sessions[id] = true
				// A follow-up sent to a running reviewer joins its current round.
				pending[id] = launches
			}
		case "synthetic":
			result := msg.Metadata
			if result.Source != "subagent" || pending[result.ChildID] == 0 {
				continue
			}
			if result.State == "error" {
				if err := recordFailure(pending[result.ChildID], "child session error"); err != nil {
					return err
				}
				delete(pending, result.ChildID)
				continue
			}
			if result.State != "completed" {
				return fmt.Errorf("an OpenCode reviewer stopped without a successful result")
			}
			if msg.Time.Created <= 0 || msg.Time.Created >= submittedAtMillis {
				return fmt.Errorf("OpenCode delivered a review too late to confirm the fix")
			}
			lastResult = max(lastResult, msg.Time.Created)
			delete(pending, result.ChildID)
		}
	}
	if launches != expectedLaunches {
		return fmt.Errorf("OpenCode recorded %d reviewer calls in the session and %d in the event stream", launches, expectedLaunches)
	}
	if len(pending) == 0 && failed != "" && callsBeforeRecovery == 0 {
		return failed
	}
	if callsBeforeRecovery > 0 && (!fresh || failed == "") {
		return fmt.Errorf("OpenCode did not confirm a fresh reviewer for the failed call")
	}
	if len(pending) > 0 || lastResult == 0 {
		return fmt.Errorf("OpenCode recorded %d reviewer calls with %d sessions still awaiting results", launches, len(pending))
	}
	if lastAuthor < lastResult {
		return fmt.Errorf("the author submitted the fix without a turn to process the last review")
	}
	return nil
}
