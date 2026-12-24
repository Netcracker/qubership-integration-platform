package localwork

import (
	"context"
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"reflect"

	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/workcontext"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/workcycle"
)

func (d *DocumentationRun) loadResume(ctx context.Context) error {
	if !filepath.IsAbs(d.Config.ResumeFrom) {
		return fmt.Errorf("resume_from requires an absolute saved report path")
	}
	if d.Config.ResumeMode != "" && d.Config.ResumeMode != "verification" && d.Config.ResumeMode != "assessment" {
		return fmt.Errorf("unsupported documentation resume mode")
	}
	read := func(path string, value any) error {
		f, e := os.Open(path)
		if e != nil {
			return e
		}
		defer f.Close()
		return Decode(f, value)
	}
	var seed workcycle.Report
	if e := read(d.Config.ResumeFrom, &seed); e != nil {
		return e
	}
	oldRoot := filepath.Dir(d.Config.ResumeFrom)
	var config Config
	if e := read(filepath.Join(oldRoot, "config.json"), &config); e != nil {
		return e
	}
	if !reflect.DeepEqual(config.DocumentationTriage, d.Config.DocumentationTriage) {
		return fmt.Errorf("resume documentation triage configuration differs from the checkpoint")
	}
	if !reflect.DeepEqual(entryWithoutEvidence(seed.Request.DocumentationEntry), entryWithoutEvidence(d.Request.DocumentationEntry)) {
		return fmt.Errorf("resume documentation entry differs from the checkpoint")
	}
	if d.Request.DocumentationEntry != nil {
		if d.Request.DocumentationEntry.Route == "docs-no-change" {
			return fmt.Errorf("automatic no-change has no native stage to resume")
		}
		d.Request.DocumentationEntry = seed.Request.DocumentationEntry
	}
	if config.Workspace != d.Config.Workspace || config.Profile != d.Config.Profile || !reflect.DeepEqual(seed.Request, d.Request) {
		return fmt.Errorf("resume task, workspace, model, or request differs from the checkpoint")
	}
	var packet workcontext.Packet
	if e := read(filepath.Join(oldRoot, "context.json"), &packet); e != nil {
		return e
	}
	if !reflect.DeepEqual(packet, d.Packet) {
		return fmt.Errorf("resume context differs from the checkpoint")
	}
	current, e := d.Snapshot(ctx)
	if e != nil {
		return e
	}
	if current.ID != seed.Candidate.ID || !reflect.DeepEqual(current.ChangedPaths, seed.Candidate.ChangedPaths) {
		return fmt.Errorf("resume candidate differs from the saved snapshot")
	}
	d.priorArtifacts = map[string]string{}
	d.priorEvidence = filepath.Join(oldRoot, "evidence")
	files, e := filepath.Glob(filepath.Join(oldRoot, "step-*", "evidence-sha256.json"))
	if e != nil {
		return e
	}
	if d.Config.DocumentationTriage != nil {
		files = append(files, filepath.Join(oldRoot, "controller-evidence-sha256.json"))
	}
	if len(files) == 0 {
		return fmt.Errorf("resume evidence manifests are missing")
	}
	for _, p := range files {
		b, e := os.ReadFile(p)
		if e != nil {
			return e
		}
		var hashes map[string]string
		if e = json.Unmarshal(b, &hashes); e != nil {
			return e
		}
		for path, hash := range hashes {
			if prev, ok := d.priorArtifacts[path]; ok && prev != hash {
				return fmt.Errorf("resume evidence manifests disagree")
			}
			d.priorArtifacts[path] = hash
		}
	}
	if d.Request.DocumentationEntry != nil {
		if len(d.Request.DocumentationEntry.Evidence) != 1 || d.priorArtifacts[d.Request.DocumentationEntry.Evidence[0]] != d.triageProofHash {
			return fmt.Errorf("resume documentation routing evidence differs from the validated inputs")
		}
	}
	if e = d.checkArtifacts(); e != nil {
		return e
	}
	if d.Config.ResumeMode == "assessment" {
		if len(seed.Observations) != 1 {
			return fmt.Errorf("assessment replay requires exactly one recorded invocation")
		}
		o := &seed.Observations[0]
		o.Declaration = normalizeDocumentationResponse(o.Declaration, o.Before.ID)
		for _, ref := range o.Declaration.Evidence {
			if _, ok := d.priorArtifacts[ref]; !ok {
				return fmt.Errorf("recorded assessment evidence is not bound to a verified manifest")
			}
		}
		if e = writeJSON(filepath.Join(d.Config.OutputDirectory, "replay-source.json"), map[string]any{"report": d.Config.ResumeFrom, "mode": "revalidate recorded no-change assessment", "new_model_calls": 0, "candidate_id": seed.Candidate.ID}); e != nil {
			return e
		}
	}
	d.resume = &seed
	return nil
}
