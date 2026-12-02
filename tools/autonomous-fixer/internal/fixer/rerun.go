package fixer

import (
	"context"
	"fmt"
)

func canRetryExecution(s *State, e *Execution) bool {
	if e.Run == nil || e.Mode != "hosted" || s.Desired != "running" || e.Generation != s.Generation || e.ContractVersion != s.Contract.Version || s.HostedCandidate != nil || s.HostedPublication != nil || s.Replan {
		return false
	}
	questions := openQuestions(s)
	if s.Phase == "working" {
		return len(questions) == 0 && e.Status == "running"
	}
	if s.Phase != "waiting-human" || len(questions) != 1 || (e.Status != "completed" && e.Status != "running") {
		return false
	}
	d := s.Decisions[questions[0]]
	return d.ID == fmt.Sprintf("%s/checkpoint/%d", e.ID, e.ContractVersion) && d.Reason == "environment-blocked" && d.HostedResult == nil
}

func (s *actionSession) retryFailedWorker(ctx context.Context, controller *Controller) (Result, error) {
	previous := s.execution.Run
	if s.cfg.Mode != "hosted" || previous == nil || previous.RunID != s.run.ID || previous.RunAttempt >= s.run.RunAttempt || s.run.Status != "completed" || s.run.Conclusion != "success" || !human(s.run.TriggeringActor) {
		return Result{State: s.state, Disposition: "ignored", Reason: "No failed admission to retry."}, nil
	}
	var prior WorkflowRun
	if err := s.cfg.Client.Request(ctx, "GET", fmt.Sprintf("/actions/runs/%d/attempts/%d", previous.RunID, previous.RunAttempt), nil, &prior); err != nil {
		return Result{}, err
	}
	expected := s.adapter.expected(*s.execution)
	expected.RunID, expected.RunAttempt = previous.RunID, previous.RunAttempt
	if !MatchWorkerRun(prior, expected) || prior.Status != "completed" || prior.Conclusion != "failure" {
		return Result{State: s.state, Disposition: "ignored", Reason: "The admitted attempt did not fail."}, nil
	}
	event := s.callback("rerun-requested", 1)
	event.Actor = s.run.TriggeringActor.Login
	return controller.Handle(ctx, event)
}
