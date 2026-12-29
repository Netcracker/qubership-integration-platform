package localwork

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io/fs"
	"os"
	"path/filepath"
	"slices"
	"strings"

	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/doccycle"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/workcycle"
)

// A silent command can produce both an empty stream and a separate exit report.
func omitSilentCheckOutput(checks []workcycle.Result, evidence string) {
	for i := range checks {
		check := &checks[i]
		if check.Outcome != "pass" || len(check.Evidence) < 2 {
			continue
		}
		refs := check.Evidence
		check.Evidence = slices.DeleteFunc(refs, func(ref string) bool {
			stem, ok := strings.CutSuffix(ref, ".out")
			if !ok || !slices.Contains(refs, stem+"-result.txt") {
				return false
			}
			if _, err := resolveEvidenceFile(ref, evidence); doccycle.RejectionCodeOf(err) != string(doccycle.RejectedEvidenceEmpty) {
				return false
			}
			report, err := resolveEvidenceFile(stem+"-result.txt", evidence)
			if err != nil {
				return false
			}
			data, err := os.ReadFile(report)
			if err != nil {
				return false
			}
			command, status, _ := strings.Cut(strings.TrimSpace(string(data)), "\n")
			cmd, ok := strings.CutPrefix(command, "command=")
			return ok && strings.TrimSpace(cmd) != "" && status == "exit_code=0"
		})
	}
}

func repairableDocumentationEvidence(err error) bool {
	code := doccycle.RejectionCodeOf(err)
	return code == string(doccycle.RejectedEvidenceMissing) || code == string(doccycle.RejectedEvidenceRelative)
}

func (d *DocumentationRun) repairDocumentationEvidence(ctx context.Context, cfg Config, stageDir, evidence string, env []string, stdout string, original workcycle.Response, initialErr error) (workcycle.Response, error) {
	repaired, err := cloneDeclaration(original)
	if err != nil {
		return original, err
	}
	marker := stageEvidenceMarker(evidence)
	for _, list := range evidenceLists(&repaired) {
		for i, ref := range *list {
			if corrected := existingEvidenceWithCorrectPrefix(ref, evidence, marker); corrected != "" {
				(*list)[i] = corrected
			}
		}
	}
	missing, err := bindDocumentationPaths(&repaired, evidence)
	if err != nil {
		return original, errors.Join(err, initialErr)
	}
	if len(missing) > 0 {
		repaired, err = d.withImmutableDeclarationInputs(ctx, evidence, func(_ workcycle.Snapshot, inventory map[string]string) (workcycle.Response, map[string]string, error) {
			options, err := documentationEvidenceOptions(evidence, missing, inventory)
			if err != nil {
				return repaired, nil, err
			}
			replacements, err := selectDocumentationEvidence(ctx, cfg, stageDir, env, stdout, options)
			if err != nil {
				return repaired, nil, err
			}
			replaceDocumentationPaths(&repaired, replacements)
			return repaired, nil, nil
		})
		if err != nil {
			return original, errors.Join(initialErr, err)
		}
	}
	repaired = normalizeDocumentationResponse(repaired, original.CandidateID)
	if err := d.verifyArtifacts(repaired, evidence); err != nil {
		return original, errors.Join(err, initialErr)
	}
	if err := writeJSON(filepath.Join(stageDir, "response-bound.json"), repaired); err != nil {
		return original, err
	}
	return repaired, nil
}

func bindDocumentationPaths(response *workcycle.Response, evidence string) (map[string]bool, error) {
	missing := map[string]bool{}
	bare := map[string][]string{}
	for _, list := range evidenceLists(response) {
		for i, ref := range *list {
			if !filepath.IsAbs(ref) {
				if !filepath.IsLocal(ref) || filepath.Clean(ref) != ref {
					return nil, fmt.Errorf("invalid relative evidence path %q", ref)
				}
				if filepath.Base(ref) == ref {
					bare[ref] = nil
					continue
				}
				(*list)[i] = filepath.Join(evidence, ref)
			}
			if _, err := resolveEvidenceFile((*list)[i], evidence); err != nil {
				if doccycle.RejectionCodeOf(err) != string(doccycle.RejectedEvidenceMissing) {
					return nil, err
				}
				if !filepath.IsAbs(ref) {
					return nil, fmt.Errorf("no existing stage evidence matches %q", ref)
				}
				missing[ref] = true
			}
		}
	}
	if len(bare) == 0 {
		return missing, nil
	}
	err := filepath.WalkDir(evidence, func(path string, entry fs.DirEntry, err error) error {
		if err != nil {
			return err
		}
		if _, wanted := bare[entry.Name()]; wanted && !entry.IsDir() {
			if _, err := resolveEvidenceFile(path, evidence); err != nil {
				return err
			}
			bare[entry.Name()] = append(bare[entry.Name()], path)
		}
		return nil
	})
	if err != nil {
		return nil, err
	}
	replacements := map[string]string{}
	for ref, matches := range bare {
		if len(matches) != 1 {
			return nil, fmt.Errorf("relative reference %q matches %d stage evidence files", ref, len(matches))
		}
		replacements[ref] = matches[0]
	}
	replaceDocumentationPaths(response, replacements)
	return missing, nil
}

func replaceDocumentationPaths(response *workcycle.Response, replacements map[string]string) {
	for _, list := range evidenceLists(response) {
		for i, ref := range *list {
			if replacement, ok := replacements[ref]; ok {
				(*list)[i] = replacement
			}
		}
	}
}

func documentationEvidenceOptions(evidence string, missing map[string]bool, inventory map[string]string) (map[string][]string, error) {
	options := map[string][]string{}
	for ref := range missing {
		for path := range inventory {
			if filepath.Base(path) == filepath.Base(ref) {
				if _, err := resolveEvidenceFile(path, evidence); err == nil {
					options[ref] = append(options[ref], path)
				}
			}
		}
		if len(options[ref]) == 0 {
			return nil, fmt.Errorf("no existing stage evidence matches %q", ref)
		}
		slices.Sort(options[ref])
	}
	return options, nil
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
