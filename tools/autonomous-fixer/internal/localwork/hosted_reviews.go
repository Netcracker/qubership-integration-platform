package localwork

import (
	"context"
	"encoding/json"
	"fmt"
	"os/exec"
)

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
	return checkReviewDelivery(data, d.authorSessionID, d.reviewCalls, submittedAtMillis)
}

func checkReviewDelivery(data []byte, session string, expectedLaunches int, submittedAtMillis int64) error {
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
	pending := map[string]bool{}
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
				id := tool.State.Metadata.SessionID
				if tool.State.Status != "completed" || id == "" {
					return fmt.Errorf("OpenCode could not confirm a reviewer launch")
				}
				// A follow-up sent to a running reviewer joins its current round.
				pending[id] = true
				launches++
			}
		case "synthetic":
			result := msg.Metadata
			if result.Source != "subagent" || !pending[result.ChildID] {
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
	if len(pending) > 0 || lastResult == 0 {
		return fmt.Errorf("OpenCode recorded %d reviewer calls with %d sessions still awaiting results", launches, len(pending))
	}
	if lastAuthor < lastResult {
		return fmt.Errorf("the author submitted the fix without a turn to process the last review")
	}
	return nil
}
