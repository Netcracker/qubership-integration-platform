package openrouterusage

import (
	"bytes"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"io"
	"mime"
	"regexp"
	"strings"
)

const maxFrameBytes = 2 << 20

var (
	modelName    = regexp.MustCompile(`^[a-zA-Z0-9_.-]+/[a-zA-Z0-9_./:-]+$`)
	providerName = regexp.MustCompile(`^[a-zA-Z0-9][a-zA-Z0-9 ._()/\-]{0,79}$`)
	tokenPattern = regexp.MustCompile(`(?:sk-[a-zA-Z0-9_-]{12,}|gh[pousr]_[a-zA-Z0-9_]{12,}|github_pat_[a-zA-Z0-9_]+)`)
)

type ResponseObservation struct {
	WorkspaceBudgetExceeded bool
	CreditsInFlight         bool
	Provider                string
	Stream                  bool
	Done                    bool
	ProviderError           bool
	ProviderErrorCode       int
	EOF                     bool
	ReadFailed              bool
}

type responseReader struct {
	io.ReadCloser
	generation       *Generation
	observation      *ResponseObservation
	secret           string
	line             []byte
	event            []byte
	discard          bool
	lineTruncated    bool
	watchJSON        bool
	providerConflict bool
}

func Observe(body io.ReadCloser, contentType, secret string, generation *Generation, observation *ResponseObservation) io.ReadCloser {
	media, _, _ := mime.ParseMediaType(contentType)
	observation.Stream = media == "text/event-stream"
	return &responseReader{
		ReadCloser: body, generation: generation, observation: observation, secret: secret,
		watchJSON: media == "application/json",
	}
}

func (r *responseReader) Read(p []byte) (int, error) {
	n, err := r.ReadCloser.Read(p)
	if r.observation.Stream {
		r.readStream(p[:n])
	} else if r.watchJSON && !r.discard {
		if len(r.event)+n <= maxFrameBytes {
			r.event = append(r.event, p[:n]...)
		} else {
			r.event = nil
			r.discard = true
		}
	}
	if err == io.EOF {
		r.observation.EOF = true
		if !r.discard {
			if r.observation.Stream && len(r.line) > 0 {
				r.readLine()
			}
			r.finishEvent()
		}
	} else if err != nil {
		r.observation.ReadFailed = true
	}
	return n, err
}

func (r *responseReader) readStream(data []byte) {
	for len(data) > 0 {
		line, rest, found := bytes.Cut(data, []byte("\n"))
		if !r.lineTruncated && len(r.line)+len(line) <= maxFrameBytes {
			r.line = append(r.line, line...)
		} else {
			r.line = nil
			r.discard = true
			r.lineTruncated = true
		}
		if found {
			r.readLine()
		}
		data = rest
	}
}

func (r *responseReader) readLine() {
	if r.lineTruncated {
		r.lineTruncated = false
		return
	}
	line := bytes.TrimSuffix(r.line, []byte("\r"))
	switch {
	case len(line) == 0:
		r.finishEvent()
	case r.discard:
	case bytes.HasPrefix(line, []byte("data:")):
		data := bytes.TrimPrefix(line[len("data:"):], []byte(" "))
		if len(r.event)+len(data)+1 > maxFrameBytes {
			r.discard = true
		} else {
			if len(r.event) != 0 {
				r.event = append(r.event, '\n')
			}
			r.event = append(r.event, data...)
		}
	}
	r.line = nil
}

func (r *responseReader) finishEvent() {
	if !r.discard {
		if r.observation.Stream && bytes.Equal(bytes.TrimSpace(r.event), []byte("[DONE]")) {
			r.observation.Done = true
		} else {
			r.observeJSON(r.event)
		}
	}
	r.event = nil
	r.discard = false
}

func (r *responseReader) observeJSON(data []byte) {
	var payload struct {
		ID       string          `json:"id"`
		Model    string          `json:"model"`
		Provider json.RawMessage `json:"provider"`
		Error    json.RawMessage `json:"error"`
		Choices  json.RawMessage `json:"choices"`
		Usage    struct {
			InputTokens  *int64   `json:"prompt_tokens"`
			OutputTokens *int64   `json:"completion_tokens"`
			CostUSD      *float64 `json:"cost"`
			Prompt       struct {
				Cached *int64 `json:"cached_tokens"`
			} `json:"prompt_tokens_details"`
			Completion struct {
				Reasoning *int64 `json:"reasoning_tokens"`
			} `json:"completion_tokens_details"`
		} `json:"usage"`
	}
	if len(data) == 0 || json.Unmarshal(data, &payload) != nil {
		return
	}
	r.observeProvider(payload.Provider)
	r.observeProviderError(payload.Error, payload.Choices)
	g := Generation{
		InputTokens:  payload.Usage.InputTokens,
		OutputTokens: payload.Usage.OutputTokens,
		CachedTokens: payload.Usage.Prompt.Cached,
		Reasoning:    payload.Usage.Completion.Reasoning,
		CostUSD:      payload.Usage.CostUSD,
	}
	if payload.ID != "" {
		id := sha256.Sum256([]byte(payload.ID))
		g.IDSHA256 = hex.EncodeToString(id[:])
	}
	if len(payload.Model) <= 256 && modelName.MatchString(payload.Model) && (r.secret == "" || !strings.Contains(payload.Model, r.secret)) {
		g.ServedModel = payload.Model
	}
	r.generation.merge(g)
}

func (r *responseReader) observeProvider(raw json.RawMessage) {
	var provider string
	if len(raw) == 0 || r.providerConflict || json.Unmarshal(raw, &provider) != nil || !providerName.MatchString(provider) ||
		tokenPattern.MatchString(provider) || (r.secret != "" && strings.Contains(provider, r.secret)) {
		return
	}
	if r.observation.Provider != "" && r.observation.Provider != provider {
		r.observation.Provider = ""
		r.providerConflict = true
		return
	}
	r.observation.Provider = provider
}

func ObserveError(value json.RawMessage) ResponseObservation {
	var failure struct {
		Message string `json:"message"`
		Code    int    `json:"code"`
	}
	var result ResponseObservation
	if json.Unmarshal(value, &failure) == nil && failure.Code >= 400 && failure.Code <= 599 {
		result.ProviderErrorCode = failure.Code
		result.WorkspaceBudgetExceeded = failure.Code == 403 && strings.HasPrefix(failure.Message, "Workspace lifetime budget of ") && strings.Contains(failure.Message, " exceeded")
		result.CreditsInFlight = failure.Code == 402 && strings.Contains(failure.Message, "in-flight requests")
	}
	return result
}

func (r *responseReader) observeProviderError(value, choices json.RawMessage) {
	if r.observation.ProviderError {
		return
	}
	if len(value) != 0 && !bytes.Equal(value, []byte("null")) {
		r.observation.ProviderError = true
		failure := ObserveError(value)
		r.observation.ProviderErrorCode = failure.ProviderErrorCode
		r.observation.WorkspaceBudgetExceeded = failure.WorkspaceBudgetExceeded
		r.observation.CreditsInFlight = failure.CreditsInFlight
		return
	}
	var finishes []struct {
		FinishReason string `json:"finish_reason"`
	}
	if json.Unmarshal(choices, &finishes) == nil {
		for _, choice := range finishes {
			if choice.FinishReason == "error" {
				r.observation.ProviderError = true
				return
			}
		}
	}
}
