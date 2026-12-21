package localwork

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"path/filepath"
	"slices"
	"strings"

	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/doccycle"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/workcycle"
)

func repairableDocumentationEvidence(err error) bool {
	code := doccycle.RejectionCodeOf(err)
	return code == string(doccycle.RejectedEvidenceMissing) || code == string(doccycle.RejectedEvidenceRelative)
}

func (d *Driver) repairDocumentationEvidence(ctx context.Context, cfg Config, stageDir, evidence string, env []string, stdout string, original workcycle.Response, initialErr error) (workcycle.Response, error) {
	// A prefix-only correction runs no model and needs only the cited files.
	repaired, corrections, err := correctEvidencePrefixes(original, evidence)
	if err != nil {
		return original, err
	}
	err = initialErr
	if len(corrections) > 0 {
		repaired = normalizeDocumentationResponse(repaired, original.CandidateID)
		err = d.verifyArtifacts(repaired, evidence)
		if err != nil && !repairableDocumentationEvidence(err) {
			return original, err
		}
	}
	if err != nil {
		repaired, err = d.withImmutableDeclarationInputs(ctx, evidence, func(_ workcycle.Snapshot, inventory map[string]string) (workcycle.Response, map[string]string, error) {
			response, err := correctDocumentationEvidence(ctx, cfg, stageDir, evidence, env, stdout, repaired, inventory)
			return response, nil, err
		})
		if err != nil {
			return original, errors.Join(initialErr, err)
		}
		repaired = normalizeDocumentationResponse(repaired, original.CandidateID)
		if err := d.verifyArtifacts(repaired, evidence); err != nil {
			return original, errors.Join(initialErr, err)
		}
	}
	if err := writeJSON(filepath.Join(stageDir, "response-bound.json"), repaired); err != nil {
		return original, err
	}
	return repaired, nil
}

func correctDocumentationEvidence(ctx context.Context, cfg Config, stageDir, evidence string, env []string, stdout string, original workcycle.Response, inventory map[string]string) (workcycle.Response, error) {
	missing := map[string]bool{}
	for _, list := range evidenceLists(&original) {
		for _, ref := range *list {
			_, err := resolveEvidenceFile(ref, evidence)
			if err == nil {
				continue
			}
			switch doccycle.RejectionCodeOf(err) {
			case string(doccycle.RejectedEvidenceMissing):
			case string(doccycle.RejectedEvidenceRelative):
				if !filepath.IsLocal(ref) || filepath.Clean(ref) != ref {
					return original, err
				}
			default:
				return original, err
			}
			missing[ref] = true
		}
	}
	choices := map[string][]string{}
	for ref := range missing {
		choices[filepath.Base(ref)] = nil
	}
	for ref := range inventory {
		name := filepath.Base(ref)
		if _, matches := choices[name]; matches {
			if _, err := resolveEvidenceFile(ref, evidence); err == nil {
				choices[name] = append(choices[name], ref)
			}
		}
	}
	replacements := map[string]string{}
	options := map[string][]string{}
	for ref := range missing {
		paths := choices[filepath.Base(ref)]
		if !filepath.IsAbs(ref) {
			if filepath.Base(ref) != ref {
				exact := filepath.Join(evidence, ref)
				if !slices.Contains(paths, exact) {
					return original, fmt.Errorf("no existing stage evidence matches %q", ref)
				}
				paths = []string{exact}
			}
			if len(paths) != 1 {
				return original, fmt.Errorf("relative reference %q matches %d stage evidence files", ref, len(paths))
			}
			replacements[ref] = paths[0]
			continue
		}
		if len(paths) == 0 {
			return original, fmt.Errorf("no existing stage evidence matches %q", ref)
		}
		slices.Sort(paths)
		options[ref] = paths
	}
	if len(options) > 0 {
		selected, err := selectDocumentationEvidence(ctx, cfg, stageDir, env, stdout, options)
		if err != nil {
			return original, err
		}
		for before, after := range selected {
			replacements[before] = after
		}
	}
	repaired, err := cloneDeclaration(original)
	if err != nil {
		return original, err
	}
	for _, list := range evidenceLists(&repaired) {
		for i, ref := range *list {
			if replacement, ok := replacements[ref]; ok {
				(*list)[i] = replacement
			}
		}
	}
	return repaired, nil
}

func selectDocumentationEvidence(ctx context.Context, cfg Config, stageDir string, env []string, stdout string, options map[string][]string) (map[string]string, error) {
	optionJSON, err := json.MarshalIndent(options, "", "  ")
	if err != nil {
		return nil, err
	}
	prompt := fmt.Sprintf(`Return one JSON object mapping each missing path to one of the listed paths for that reference.
Omit any reference whose intended file you cannot identify.
Keep the decision, claims, check results, and publication drafts intact.
Do not use tools, edit files, or repeat checks.
Choose from these existing evidence paths, grouped by the missing reference.
%s`, optionJSON)
	text, err := continueDocumentationAuthor(ctx, cfg, stageDir, env, stdout, "evidence-repair", prompt)
	if err != nil {
		return nil, err
	}
	var replacements map[string]string
	if err := Decode(strings.NewReader(text), &replacements); err != nil {
		return nil, fmt.Errorf("decode evidence replacements: %w", err)
	}
	if len(replacements) != len(options) {
		return nil, errors.New("evidence replacements must cover every missing reference")
	}
	for before, after := range replacements {
		if !slices.Contains(options[before], after) {
			return nil, fmt.Errorf("invalid evidence replacement %q to %q", before, after)
		}
	}
	return replacements, nil
}
