package fixer

import (
	"os"
	"path/filepath"
	"slices"
	"strings"
	"testing"
)

func TestOnlyControllerSubscribesToComments(t *testing.T) {
	workflows, err := filepath.Glob("../../../../.github/workflows/agent-*.y*ml")
	if err != nil {
		t.Fatal(err)
	}
	var subscribers []string
	for _, path := range workflows {
		source, err := os.ReadFile(path)
		if err != nil {
			t.Fatal(err)
		}
		if strings.Contains(string(source), "\n  issue_comment:\n") {
			subscribers = append(subscribers, filepath.Base(path))
		}
	}
	if !slices.Equal(subscribers, []string{"agent-control.yaml"}) {
		t.Fatalf("issue_comment subscribers = %v, want only agent-control.yaml", subscribers)
	}
}
