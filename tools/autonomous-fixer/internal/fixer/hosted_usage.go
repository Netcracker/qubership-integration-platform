package fixer

import (
	"crypto/sha256"
	"encoding/json"
	"fmt"
	"path/filepath"

	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/agentsignature"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/openrouterusage"
)

const hostedMetricsFile = "qip-hosted-metrics.json"

type HostedUsage struct {
	Signature agentsignature.Signature
	SHA256    string
}

func LoadHostedUsage(dir, taskID string) (*HostedUsage, error) {
	if !filepath.IsAbs(dir) {
		return nil, fmt.Errorf("the hosted metrics directory must be absolute")
	}
	data, err := ReadHostedFile(filepath.Join(dir, hostedMetricsFile), maxHostedReportBytes)
	if err != nil {
		return nil, err
	}
	var metrics struct {
		Workflow   string
		TaskID     string `json:"task_id"`
		Profile    struct{ Model string }
		OpenRouter *openrouterusage.Report `json:"openrouter"`
	}
	if err := json.Unmarshal(data, &metrics); err != nil {
		return nil, err
	}
	if metrics.Workflow != "fix-issue" || metrics.TaskID != taskID {
		return nil, fmt.Errorf("hosted metrics do not match task %s", taskID)
	}
	if metrics.OpenRouter == nil {
		return nil, nil
	}
	for _, generation := range metrics.OpenRouter.Generations {
		if !digestPattern.MatchString(generation.IDSHA256) {
			return nil, fmt.Errorf("hosted metrics contain an invalid generation ID hash")
		}
	}
	signature := agentsignature.FromHostedProvider(*metrics.OpenRouter, metrics.Profile.Model)
	if signature.Line() == "" {
		return nil, nil
	}
	return &HostedUsage{Signature: signature, SHA256: fmt.Sprintf("%x", sha256.Sum256(data))}, nil
}
