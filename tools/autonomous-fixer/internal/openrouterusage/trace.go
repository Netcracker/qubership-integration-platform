package openrouterusage

import "time"

const TraceFilename = "provider-requests.json"

type Request struct {
	Sequence        int        `json:"sequence"`
	StartedAt       time.Time  `json:"started_at"`
	FinishedAt      *time.Time `json:"finished_at,omitempty"`
	DurationMS      *int64     `json:"duration_ms,omitempty"`
	Role            string     `json:"role"`
	RequestedEffort string     `json:"requested_effort"`
	StreamRequested bool       `json:"stream_requested"`
	RequestResult
}

type RequestResult struct {
	ProviderErrorCode int    `json:"provider_error_code,omitempty"`
	HTTPStatus        int    `json:"http_status,omitempty"`
	Outcome           string `json:"outcome"`
	StreamOutcome     string `json:"stream_outcome,omitempty"`
	Provider          string `json:"provider,omitempty"`
	Generation
}

type Trace struct {
	Requests []Request `json:"requests"`
}

func (r *Recorder) Begin(request Request) func(RequestResult) {
	r.mu.Lock()
	index := len(r.attempts)
	started := time.Now()
	request.Sequence = index + 1
	request.StartedAt = started.UTC()
	request.Outcome = "in_progress"
	r.attempts = append(r.attempts, request)
	r.mu.Unlock()
	return func(result RequestResult) {
		finished := time.Now()
		duration := finished.Sub(started).Milliseconds()
		finished = finished.UTC()
		result.RequestedModel = request.RequestedModel
		r.mu.Lock()
		defer r.mu.Unlock()
		r.attempts[index].FinishedAt = &finished
		r.attempts[index].DurationMS = &duration
		r.attempts[index].RequestResult = result
	}
}

func (r *Recorder) Trace() Trace {
	r.mu.Lock()
	defer r.mu.Unlock()
	return Trace{Requests: append([]Request{}, r.attempts...)}
}
