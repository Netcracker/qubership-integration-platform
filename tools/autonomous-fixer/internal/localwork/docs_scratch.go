package localwork

import (
	"os"
	"path/filepath"
)

func prepareDocumentationEnvironment(dir, workspace, evidence string) ([]string, error) {
	scratch := filepath.Join(dir, "scratch")
	if err := os.Mkdir(scratch, 0700); err != nil {
		return nil, err
	}
	config := map[string]any{"documentation": map[string]string{
		"source": "local", "path": filepath.Join(workspace, "help", "docs"),
	}}
	if err := writeJSON(filepath.Join(scratch, ".documentation-config.json"), config); err != nil {
		return nil, err
	}
	// fetch-documentation resolves this asset relative to its working directory.
	asset := filepath.Join("src", "assets", "doc", "context-doc-mapping.json")
	data, err := os.ReadFile(filepath.Join(workspace, "ui", asset))
	if err != nil && !os.IsNotExist(err) {
		return nil, err
	}
	if err == nil {
		target := filepath.Join(scratch, asset)
		if err := os.MkdirAll(filepath.Dir(target), 0700); err != nil {
			return nil, err
		}
		if err := os.WriteFile(target, data, 0600); err != nil {
			return nil, err
		}
	}
	return []string{"DOCS_SCRATCH=" + scratch, "DOCS_EVIDENCE=" + evidence, "DOCS_FETCH=" + filepath.Join(workspace, "ui", "scripts", "fetch-documentation.mjs")}, nil
}
