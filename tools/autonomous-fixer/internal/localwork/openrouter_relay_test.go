package localwork

import (
	"context"
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"net/url"
	"strconv"
	"strings"
	"testing"
	"time"

	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/experimentruntime"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/openrouterusage"
)

func TestOpenRouterTraceUsesStartOrderForOverlappingRequests(t *testing.T) {
	const key = "fixture-secret"
	const model = "openai/gpt-6-luna"
	const authorSession = "ses_0123456789abAUTHOR12345678"
	const reviewerSession = "ses_0123456789abREVIEW12345678"
	releaseFirst, firstArrived, firstFinished := make(chan struct{}), make(chan struct{}), make(chan struct{})
	upstream := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		var body map[string]json.RawMessage
		if err := json.NewDecoder(r.Body).Decode(&body); err != nil {
			w.WriteHeader(http.StatusBadRequest)
			return
		}
		w.Header().Set("Content-Type", "text/event-stream")
		if body["reasoning"] != nil {
			close(firstArrived)
			select {
			case <-releaseFirst:
				_, _ = io.WriteString(w, `data: {"id":"first-generation","provider":"fixture-secret","model":"openai/gpt-6-luna","choices":[{"delta":{"content":"private-response"}}],"usage":{"prompt_tokens":12,"completion_tokens":3,"cost":0.001,"prompt_tokens_details":{"cached_tokens":5},"completion_tokens_details":{"reasoning_tokens":2}}}

data: [DONE]

`)
			case <-r.Context().Done():
			}
			return
		}
		_, _ = io.WriteString(w, "data: {\"id\":\"second-generation\",\"provider\":\"OpenAI\",\"error\":{\"code\":502,\"message\":\"private-error\"},\"choices\":[{\"finish_reason\":\"error\"}]}\n\n")
	}))
	defer upstream.Close()
	ctx, cancel := context.WithTimeout(t.Context(), 5*time.Second)
	defer cancel()
	var meter openrouterusage.Recorder
	profiles := []experimentruntime.Profile{
		{Model: "openrouter/" + model, Effort: "high"},
		{Model: "openrouter/" + model, Effort: "xhigh"},
	}
	relay := openRouterRelay(relayFixtureURL(t, upstream.URL), key, profiles, &meter)
	go func() {
		defer close(firstFinished)
		r := relayFixtureRequest(ctx, `{"model":"openai/gpt-6-luna","stream":true,"reasoning":{"effort":"high"},"messages":[{"role":"user","content":"private-prompt"}]}`)
		r.Header.Set("X-OpenCode-Session-Id", authorSession)
		relay.ServeHTTP(httptest.NewRecorder(), r)
	}()
	select {
	case <-firstArrived:
	case <-ctx.Done():
		t.Fatal("the first request did not reach the upstream server", ctx.Err())
	}
	r := relayFixtureRequest(ctx, `{"model":"openai/gpt-6-luna","stream":true,"reasoning_effort":"xhigh"}`)
	r.Header.Set("X-OpenCode-Session-Id", reviewerSession)
	r.Header.Set("X-OpenCode-Parent-Session-Id", authorSession)
	relay.ServeHTTP(httptest.NewRecorder(), r)
	inFlight := meter.Trace()
	if len(inFlight.Requests) != 2 || inFlight.Requests[0].Outcome != "in_progress" || inFlight.Requests[0].FinishedAt != nil {
		t.Fatalf("Trace() while the first request waits = %+v, want the first request in progress", inFlight)
	}
	close(releaseFirst)
	select {
	case <-firstFinished:
	case <-ctx.Done():
		t.Fatal("the first request did not finish", ctx.Err())
	}
	trace := meter.Trace()
	first, second := trace.Requests[0], trace.Requests[1]
	if first.Sequence != 1 || second.Sequence != 2 || first.StartedAt.After(second.StartedAt) ||
		first.FinishedAt == nil || second.FinishedAt == nil || first.FinishedAt.Before(*second.FinishedAt) ||
		second.FinishedAt.Before(second.StartedAt) || first.DurationMS == nil || second.DurationMS == nil {
		t.Errorf("Trace() intervals = %+v, want overlapping requests in start order", trace.Requests)
	}
	if first.Role != "author" || second.Role != "reviewer" || first.RequestedModel != model || second.RequestedModel != model ||
		first.RequestedEffort != "high" || second.RequestedEffort != "xhigh" || !first.StreamRequested || !second.StreamRequested {
		t.Errorf("Trace() request metadata = %+v, want a shared model, distinct roles, and the transmitted efforts", trace.Requests)
	}
	if first.HTTPStatus != 200 || first.Outcome != "completed" || first.StreamOutcome != "complete" || first.Provider != "" ||
		second.HTTPStatus != 200 || second.Outcome != "provider_error" || second.StreamOutcome != "provider_error" || second.Provider != "OpenAI" {
		t.Errorf("Trace() outcomes = %+v, want completion followed by an in-stream provider error", trace.Requests)
	}
	if first.IDSHA256 == "" || first.ServedModel != model || first.InputTokens == nil || *first.InputTokens != 12 ||
		first.OutputTokens == nil || *first.OutputTokens != 3 || first.CachedTokens == nil || *first.CachedTokens != 5 ||
		first.Reasoning == nil || *first.Reasoning != 2 || first.CostUSD == nil || *first.CostUSD != 0.001 {
		t.Errorf("Trace() first generation = %+v, want the observed model and usage", first.Generation)
	}
	raw, err := json.Marshal(trace)
	if !strings.Contains(string(raw), `"provider_error_code":502`) {
		t.Error("missing provider code for HTTP 200 stream error")
	}
	if err != nil {
		t.Fatal(err)
	}
	for _, private := range []string{key, experimentruntime.OpenRouterRelayKey, authorSession, reviewerSession, "first-generation", "second-generation", "private-prompt", "private-response", "private-error"} {
		if strings.Contains(string(raw), private) {
			t.Error("Trace() contains raw request, response, or authorization data")
		}
	}
	if report := meter.Report(); report.Attempts != 2 || len(report.Generations) != 2 || report.UnknownCosts != 1 || report.KnownCostUSD != .001 {
		t.Errorf("Report() = %+v, want the original usage accounting for both attempts", report)
	}
}

func TestOpenRouterTraceDistinguishesHTTPAndStreamFailures(t *testing.T) {
	for _, tc := range []struct {
		name, contentType, body, outcome, streamOutcome string
		status                                          int
	}{
		{"HTTP failure", "application/json", `{"error":{"code":429,"message":"private response"}}`, "http_error", "not_received", 429},
		{"stream without DONE", "text/event-stream", "data: {\"id\":\"partial\"}\n\n", "stream_incomplete", "missing_done", 200},
		{"provider finish reason", "text/event-stream", "data: {\"choices\":[{\"finish_reason\":\"error\"}]}\n\ndata: [DONE]\n\n", "provider_error", "provider_error", 200},
	} {
		t.Run(tc.name, func(t *testing.T) {
			upstream := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
				w.Header().Set("Content-Type", tc.contentType)
				w.WriteHeader(tc.status)
				_, _ = io.WriteString(w, tc.body)
			}))
			defer upstream.Close()
			var meter openrouterusage.Recorder
			profiles := []experimentruntime.Profile{{Model: "openrouter/openai/author"}, {Model: "openrouter/openai/review"}}
			relay := openRouterRelay(relayFixtureURL(t, upstream.URL), "fixture-secret", profiles, &meter)
			r := relayFixtureRequest(t.Context(), `{"model":"openai/review","stream":true,"reasoning_effort":"private-effort"}`)
			w := httptest.NewRecorder()
			relay.ServeHTTP(w, r)
			if w.Code != tc.status || w.Body.String() != tc.body {
				t.Errorf("Forwarded response = (%d, %q), want (%d, %q)", w.Code, w.Body.String(), tc.status, tc.body)
			}
			trace := meter.Trace()
			if len(trace.Requests) != 1 {
				t.Fatalf("Trace() recorded %d requests, want 1", len(trace.Requests))
			}
			got := trace.Requests[0]
			if got.HTTPStatus != tc.status || got.Outcome != tc.outcome || got.StreamOutcome != tc.streamOutcome ||
				got.Role != "unknown" || got.RequestedEffort != "unknown" {
				t.Errorf("Trace() request = %+v, want status %d, outcome %q, stream outcome %q, unknown role, and unknown effort", got, tc.status, tc.outcome, tc.streamOutcome)
			}
		})
	}
}

func TestOpenRouterTraceDistinguishesTransportFailureFromCancellation(t *testing.T) {
	var meter openrouterusage.Recorder
	profiles := []experimentruntime.Profile{{Model: "openrouter/openai/fixture"}}
	relay := openRouterRelay(&url.URL{Scheme: "unsupported", Host: "fixture"}, "fixture-secret", profiles, &meter)
	active := relayFixtureRequest(t.Context(), `{"model":"openai/fixture"}`)
	canceled, cancel := context.WithCancel(t.Context())
	cancel()
	aborted := relayFixtureRequest(canceled, `{"model":"openai/fixture"}`)
	for _, request := range []*http.Request{active, aborted} {
		w := httptest.NewRecorder()
		relay.ServeHTTP(w, request)
		if w.Code != http.StatusBadGateway {
			t.Errorf("Relay status = %d, want %d", w.Code, http.StatusBadGateway)
		}
	}
	trace := meter.Trace()
	if len(trace.Requests) != 2 || trace.Requests[0].Outcome != "transport_error" || trace.Requests[1].Outcome != "canceled" ||
		trace.Requests[0].HTTPStatus != 0 || trace.Requests[1].HTTPStatus != 0 {
		t.Errorf("Trace() = %+v, want a transport failure and a canceled request without upstream status", trace)
	}
}

func relayFixtureURL(t *testing.T, rawURL string) *url.URL {
	t.Helper()
	target, err := url.Parse(rawURL)
	if err != nil {
		t.Fatal(err)
	}
	return target
}

func relayFixtureRequest(ctx context.Context, payload string) *http.Request {
	r := httptest.NewRequestWithContext(ctx, http.MethodPost, "/api/v1/chat/completions", strings.NewReader(payload))
	r.Header.Set("Authorization", "Bearer "+experimentruntime.OpenRouterRelayKey)
	return r
}

func TestRelayDistinguishesBudgetErrors(t *testing.T) {
	for _, tc := range []struct {
		code          int
		message, want string
	}{
		{402, "This request would exceed your available credits given your current in-flight requests. Retry after in-flight requests settle, or add credits.", "credits_in_flight"},
		{402, "Insufficient credits", "http_error"},
		{403, "Workspace lifetime budget of $50.00 exceeded. Contact your org admin.", "workspace_budget_exceeded"},
		{403, "Access denied", "http_error"},
	} {
		var obs openrouterusage.ResponseObservation
		body := openrouterusage.Observe(io.NopCloser(strings.NewReader(`{"error":{"code":`+strconv.Itoa(tc.code)+`,"message":"`+tc.message+`"}}`)), "application/json", "", &openrouterusage.Generation{}, &obs)
		if _, err := io.Copy(io.Discard, body); err != nil {
			t.Fatal(err)
		}
		if got := relayOutcome(openrouterusage.RequestResult{HTTPStatus: tc.code}, obs, false, false); got != tc.want {
			t.Errorf("got %s, want %s", got, tc.want)
		}
	}
}

func TestRelayReadAfterStreamCompletion(t *testing.T) {
	for _, tc := range []struct {
		done bool
		want string
	}{{true, "completed"}, {false, "read_error"}} {
		obs := openrouterusage.ResponseObservation{Stream: true, Done: tc.done, ReadFailed: true}
		got := relayOutcome(openrouterusage.RequestResult{HTTPStatus: 200, StreamOutcome: streamOutcome(true, obs)}, obs, false, false)
		if got != tc.want {
			t.Errorf("done=%t: got %s, want %s", tc.done, got, tc.want)
		}
	}
}
