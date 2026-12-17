package localwork

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"io"
	"log"
	"net"
	"net/http"
	"net/http/httputil"
	"net/url"
	"regexp"
	"strings"
	"time"

	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/experimentruntime"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/openrouterusage"
)

var openCodeSessionID = regexp.MustCompile(`^ses_[0-9a-f]{12}[0-9A-Za-z]{14}$`)

func startOpenRouterRelay(key string, meter *openrouterusage.Recorder, profiles ...experimentruntime.Profile) (string, func(), error) {
	listener, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		return "", nil, fmt.Errorf("start the OpenRouter relay: %w", err)
	}
	upstream := &url.URL{Scheme: "https", Host: "openrouter.ai"}
	server := &http.Server{
		Handler:           openRouterRelay(upstream, key, profiles, meter),
		ReadHeaderTimeout: 10 * time.Second,
	}
	go server.Serve(listener)
	return "http://" + listener.Addr().String() + "/api/v1", func() {
		ctx, cancel := context.WithTimeout(context.Background(), time.Second)
		defer cancel()
		if err := server.Shutdown(ctx); err != nil {
			_ = server.Close()
		}
	}, nil
}

func openRouterRelay(upstream *url.URL, key string, profiles []experimentruntime.Profile, meter *openrouterusage.Recorder) http.Handler {
	models := make(map[string]bool, len(profiles))
	for _, profile := range profiles {
		models[strings.TrimPrefix(profile.Model, "openrouter/")] = true
	}
	proxyErrors := log.New(io.Discard, "", 0)
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodPost || r.URL.RawQuery != "" || r.URL.Path != "/api/v1/chat/completions" {
			http.NotFound(w, r)
			return
		}
		if r.Header.Get("Authorization") != "Bearer "+experimentruntime.OpenRouterRelayKey {
			http.Error(w, "OpenRouter relay authorization is required.", http.StatusUnauthorized)
			return
		}
		var request map[string]json.RawMessage
		var model string
		if err := json.NewDecoder(r.Body).Decode(&request); err != nil || json.Unmarshal(request["model"], &model) != nil {
			http.Error(w, "Send a model request as JSON.", http.StatusBadRequest)
			return
		}
		if !models[model] || request["models"] != nil {
			http.Error(w, "The OpenRouter relay accepts the configured models.", http.StatusForbidden)
			return
		}
		request["usage"] = json.RawMessage(`{"include":true}`)
		var stream bool
		if json.Unmarshal(request["stream"], &stream) == nil && stream {
			setStreamUsage(request)
		}
		payload, err := json.Marshal(request)
		if err != nil {
			http.Error(w, "The OpenRouter relay could not encode the model request.", http.StatusBadRequest)
			return
		}
		r.Body = io.NopCloser(bytes.NewReader(payload))
		r.ContentLength = int64(len(payload))
		r.Header.Del("Content-Length")
		attempt := openrouterusage.Request{
			Role:            openCodeRequestRole(r.Header, len(profiles) > 1),
			RequestedEffort: requestedEffort(request),
			StreamRequested: stream,
		}
		if key == "" || !strings.Contains(model, key) {
			attempt.RequestedModel = model
		}
		finish := meter.Begin(attempt)
		var result openrouterusage.RequestResult
		var observation openrouterusage.ResponseObservation
		var transportFailed bool
		defer func() {
			result.Provider = observation.Provider
			result.ProviderErrorCode = observation.ProviderErrorCode
			result.StreamOutcome = streamOutcome(stream, observation)
			result.Outcome = relayOutcome(result, observation, r.Context().Err() != nil, transportFailed)
			finish(result)
		}()
		proxy := &httputil.ReverseProxy{
			ErrorLog: proxyErrors,
			ErrorHandler: func(w http.ResponseWriter, _ *http.Request, _ error) {
				transportFailed = true
				w.WriteHeader(http.StatusBadGateway)
			},
			Rewrite: func(r *httputil.ProxyRequest) {
				r.SetURL(upstream)
				r.Out.Header.Set("Authorization", "Bearer "+key)
				r.Out.Header.Set("Accept-Encoding", "identity")
			},
			ModifyResponse: func(response *http.Response) error {
				result.HTTPStatus = response.StatusCode
				if response.StatusCode != http.StatusSwitchingProtocols {
					response.Body = openrouterusage.Observe(response.Body, response.Header.Get("Content-Type"), key, &result.Generation, &observation)
				}
				return nil
			},
		}
		proxy.ServeHTTP(w, r)
	})
}

func openCodeRequestRole(headers http.Header, reviewerEnabled bool) string {
	sessions := headers.Values("X-OpenCode-Session-Id")
	if len(sessions) != 1 || !openCodeSessionID.MatchString(sessions[0]) {
		return "unknown"
	}
	parents := headers.Values("X-OpenCode-Parent-Session-Id")
	if len(parents) == 0 {
		return "author"
	}
	if reviewerEnabled && len(parents) == 1 && parents[0] != sessions[0] && openCodeSessionID.MatchString(parents[0]) {
		return "reviewer"
	}
	return "unknown"
}

func requestedEffort(request map[string]json.RawMessage) string {
	var reasoning struct {
		Effort string `json:"effort"`
	}
	var shorthand string
	if raw := request["reasoning"]; raw != nil && json.Unmarshal(raw, &reasoning) != nil {
		return "unknown"
	}
	if raw := request["reasoning_effort"]; raw != nil && json.Unmarshal(raw, &shorthand) != nil {
		return "unknown"
	}
	if reasoning.Effort != "" {
		if shorthand != "" && reasoning.Effort != shorthand {
			return "unknown"
		}
		shorthand = reasoning.Effort
	}
	switch shorthand {
	case "max", "xhigh", "high", "medium", "low", "minimal", "none":
		return shorthand
	default:
		return "unknown"
	}
}

func streamOutcome(requested bool, observation openrouterusage.ResponseObservation) string {
	switch {
	case observation.Stream && observation.ProviderError:
		return "provider_error"
	case observation.Stream && observation.Done:
		return "complete"
	case observation.Stream && observation.EOF:
		return "missing_done"
	case observation.Stream:
		return "interrupted"
	case requested:
		return "not_received"
	default:
		return ""
	}
}

func relayOutcome(result openrouterusage.RequestResult, observation openrouterusage.ResponseObservation, canceled, transportFailed bool) string {
	switch {
	case result.HTTPStatus == http.StatusForbidden && observation.WorkspaceBudgetExceeded:
		return "workspace_budget_exceeded"
	case result.HTTPStatus == http.StatusPaymentRequired && observation.CreditsInFlight:
		return "credits_in_flight"
	case result.HTTPStatus != 0 && (result.HTTPStatus < http.StatusOK || result.HTTPStatus >= http.StatusMultipleChoices):
		return "http_error"
	case observation.ProviderError:
		return "provider_error"
	case canceled && !observation.Done && !observation.EOF:
		return "canceled"
	case transportFailed:
		return "transport_error"
	case observation.ReadFailed && !observation.Done:
		return "read_error"
	case result.StreamOutcome != "" && result.StreamOutcome != "complete":
		return "stream_incomplete"
	default:
		return "completed"
	}
}

func setStreamUsage(request map[string]json.RawMessage) {
	var options map[string]json.RawMessage
	if value := request["stream_options"]; value != nil && json.Unmarshal(value, &options) != nil {
		return
	}
	if options == nil {
		options = make(map[string]json.RawMessage)
	}
	options["include_usage"] = json.RawMessage("true")
	request["stream_options"], _ = json.Marshal(options)
}
