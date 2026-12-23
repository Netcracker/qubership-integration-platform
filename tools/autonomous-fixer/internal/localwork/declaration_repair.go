package localwork

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io/fs"
	"os"
	"path/filepath"
	"strings"

	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/workcycle"
)

func unwrapJSONFence(raw string) (string, bool) {
	text := strings.TrimSpace(raw)
	first, body, ok := strings.Cut(text, "\n")
	first = strings.TrimSuffix(first, "\r")
	if !ok || (first != "```json" && first != "```") {
		return raw, false
	}
	body = strings.TrimSpace(body)
	if !strings.HasSuffix(body, "\n```") {
		return raw, false
	}
	body = strings.TrimSuffix(body, "\n```")
	return body, true
}

func declarationInventory(root string) (map[string]string, error) {
	inventory := map[string]string{}
	err := filepath.WalkDir(root, func(path string, entry fs.DirEntry, walkErr error) error {
		if walkErr != nil {
			return walkErr
		}
		if entry.IsDir() {
			return nil
		}
		info, err := entry.Info()
		if err != nil {
			return err
		}
		if info.Mode()&os.ModeSymlink != 0 {
			target, err := filepath.EvalSymlinks(path)
			if err != nil || !inside(root, target) {
				return fmt.Errorf("documentation evidence link escapes the inventory or has no target: %s", path)
			}
			link, err := os.Readlink(path)
			if err != nil {
				return err
			}
			inventory[path] = "link:" + link
			return nil
		}
		if !info.Mode().IsRegular() {
			return fmt.Errorf("declaration repair requires regular evidence files: %s", path)
		}
		data, err := os.ReadFile(path)
		if err != nil {
			return err
		}
		inventory[path] = bytesDigest(data)
		return nil
	})
	return inventory, err
}

func (d *DocumentationRun) withImmutableDeclarationInputs(ctx context.Context, evidenceDir string, repair func(workcycle.Snapshot, map[string]string) (workcycle.Response, map[string]string, error)) (workcycle.Response, error) {
	before, err := d.Snapshot(ctx)
	if err != nil {
		return workcycle.Response{}, err
	}
	if err := d.checkArtifacts(); err != nil {
		return workcycle.Response{}, err
	}
	inventory, err := declarationInventory(evidenceDir)
	if err != nil {
		return workcycle.Response{}, err
	}
	response, added, repairErr := repair(before, inventory)
	after, snapshotErr := d.Snapshot(ctx)
	if snapshotErr == nil && before.ID != after.ID {
		snapshotErr = fmt.Errorf("candidate changed during declaration repair")
	}
	current, inventoryErr := declarationInventory(evidenceDir)
	if inventoryErr == nil {
		expected := make(map[string]string, len(inventory)+len(added))
		for path, sum := range inventory {
			expected[path] = sum
		}
		for path, sum := range added {
			if _, exists := expected[path]; exists {
				inventoryErr = fmt.Errorf("declaration repair attempted to replace evidence: %s", path)
				break
			}
			expected[path] = sum
		}
		if inventoryErr == nil {
			if len(current) != len(expected) {
				inventoryErr = fmt.Errorf("evidence inventory changed during declaration repair")
			}
			for path, want := range expected {
				if current[path] != want {
					inventoryErr = fmt.Errorf("evidence changed during declaration repair: %s", path)
					break
				}
			}
		}
	}
	return response, errors.Join(repairErr, snapshotErr, inventoryErr, d.checkArtifacts())
}

func cloneDeclaration(response workcycle.Response) (workcycle.Response, error) {
	data, err := json.Marshal(response)
	if err != nil {
		return response, err
	}
	var copy workcycle.Response
	err = json.Unmarshal(data, &copy)
	return copy, err
}
