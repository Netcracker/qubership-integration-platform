package localwork

import (
	"context"
	"slices"
	"testing"
)

func TestCandidateSnapshotTracksBothSidesOfRename(t *testing.T) {
	ctx := context.Background()
	d, err := prepareEngineering(ctx, agentFixture(t))
	if err != nil {
		t.Fatal(err)
	}
	if _, err := git(ctx, d.Config.Workspace, "mv", "engine/code.txt", "engine/renamed.txt"); err != nil {
		t.Fatal(err)
	}
	snapshot, err := d.Snapshot(ctx)
	if err != nil {
		t.Fatal(err)
	}
	if !slices.Equal(snapshot.ChangedPaths, []string{"engine/code.txt", "engine/renamed.txt"}) ||
		snapshot.FileHashes["engine/code.txt"] != "deleted" {
		t.Fatal("rename lost its original source path", snapshot)
	}
}
