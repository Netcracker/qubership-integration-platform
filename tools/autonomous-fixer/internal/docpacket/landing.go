package docpacket

import (
	"context"
	"errors"
	"fmt"
	"os/exec"
	"strconv"
	"strings"
)

type commitRange struct{ base, tip string }

type verifiedLanding struct {
	commitRange
	head, merge, evidence string
}

func resolveCommit(git func(...string) ([]byte, error), ref string) (string, error) {
	b, err := git("rev-parse", "--verify", ref+"^{commit}")
	return strings.TrimSpace(string(b)), err
}

func (c Config) verifyLanding(ctx context.Context, git func(...string) ([]byte, error), pr PR, docsSHA string) (verifiedLanding, error) {
	var result verifiedLanding
	if pr.Target != "main" {
		return result, fmt.Errorf("PR #%d targets %q; supply only linked main pull requests", pr.Number, pr.Target)
	}
	merge, e := resolveCommit(git, pr.MergeSHA)
	if e != nil {
		return result, e
	}
	if _, e = git("merge-base", "--is-ancestor", merge, docsSHA); e != nil {
		return result, fmt.Errorf("documentation revision %s does not contain PR #%d merge %s: %w", docsSHA, pr.Number, merge, e)
	}
	if c.ResolvePRHead == nil {
		return result, fmt.Errorf("resolve landed changes for PR #%d: provide the original PR head SHA and commit count to verify the landed changes", pr.Number)
	}
	head, e := c.ResolvePRHead(ctx, pr)
	if e != nil {
		return result, fmt.Errorf("resolve landed changes for PR #%d: %w", pr.Number, e)
	}
	change, evidence, e := landedRange(git, head, merge)
	if e != nil {
		return result, fmt.Errorf("resolve landed changes for PR #%d: %w", pr.Number, e)
	}
	return verifiedLanding{change, head.SHA, merge, evidence}, nil
}

func landedRange(git func(...string) ([]byte, error), head PRHead, tip string) (commitRange, string, error) {
	parentList, err := git("show", "--no-patch", "--format=%P", tip)
	if err != nil {
		return commitRange{}, "", err
	}
	parents := strings.Fields(string(parentList))
	if len(parents) == 0 {
		return commitRange{}, "", fmt.Errorf("landed commit %s has no parent", tip)
	}
	parent := parents[0]
	if head.SHA == "" || head.CommitCount < 1 {
		return commitRange{}, "", fmt.Errorf("provide the original PR head SHA and commit count to verify the landed changes")
	}
	resolved, err := git("rev-parse", "--verify", "--end-of-options", head.SHA+"^{commit}")
	if err != nil {
		return commitRange{}, "", fmt.Errorf("read original PR head %s: %w", head.SHA, err)
	}
	if strings.TrimSpace(string(resolved)) != head.SHA {
		return commitRange{}, "", fmt.Errorf("original PR head %q must be a full commit SHA", head.SHA)
	}
	if len(parents) == 2 && parents[1] == head.SHA {
		return commitRange{parent, tip}, "First parent of the merge commit.", nil
	}
	common, err := git("merge-base", "--all", parent, head.SHA)
	if err != nil {
		return commitRange{}, "", err
	}
	bases := strings.Fields(string(common))
	if len(bases) != 1 {
		return commitRange{}, "", fmt.Errorf("original PR head %s has no unique merge base with %s", head.SHA, parent)
	}
	base := bases[0]
	count, err := git("rev-list", "--count", base+".."+head.SHA)
	if err != nil {
		return commitRange{}, "", err
	}
	if strings.TrimSpace(string(count)) != strconv.Itoa(head.CommitCount) {
		return commitRange{}, "", fmt.Errorf("local history for PR head %s differs from GitHub's commit count %d", head.SHA, head.CommitCount)
	}
	if len(parents) > 1 {
		if len(parents) != 2 {
			return commitRange{}, "", fmt.Errorf("cannot attribute a merge with %d parents", len(parents))
		}
		inBranch, err := gitMatches(git, "merge-base", "--is-ancestor", head.SHA, parents[1])
		if err != nil {
			return commitRange{}, "", err
		}
		if !inBranch {
			return commitRange{}, "", fmt.Errorf("PR head %s is outside the merged branch", head.SHA)
		}
		return commitRange{base, head.SHA}, fmt.Sprintf("Original branch of the nested PR in merge %s.", tip), nil
	}
	match, err := sameChange(git, commitRange{base, head.SHA}, commitRange{parent, tip})
	if err != nil {
		return commitRange{}, "", err
	}
	if match {
		return commitRange{parent, tip}, fmt.Sprintf("Single landed commit verified against PR head %s.", head.SHA), nil
	}
	if head.CommitCount > 1 {
		candidate, err := linearBase(git, tip, head.CommitCount)
		if err != nil {
			return commitRange{}, "", err
		}
		if candidate != "" {
			containsBase, err := gitMatches(git, "merge-base", "--is-ancestor", base, candidate)
			if err != nil {
				return commitRange{}, "", err
			}
			if containsBase {
				match, err := sameChange(git, commitRange{base, head.SHA}, commitRange{candidate, tip})
				if err != nil {
					return commitRange{}, "", err
				}
				if match {
					return commitRange{candidate, tip}, fmt.Sprintf("%d landed commits verified against PR head %s.", head.CommitCount, head.SHA), nil
				}
			}
		}
	}
	return commitRange{}, "", fmt.Errorf("landed changes at %s could not be verified against PR head %s", tip, head.SHA)
}

func linearBase(git func(...string) ([]byte, error), tip string, count int) (string, error) {
	out, err := git("rev-list", "--first-parent", "--parents", "--max-count="+strconv.Itoa(count), tip)
	if err != nil {
		return "", err
	}
	commits := strings.Split(strings.TrimSpace(string(out)), "\n")
	if len(commits) != count {
		return "", nil
	}
	var base string
	for _, line := range commits {
		commit := strings.Fields(line)
		if len(commit) != 2 {
			return "", nil
		}
		base = commit[1]
	}
	return base, nil
}

func projectionMatches(git func(...string) ([]byte, error), change, target commitRange) (bool, error) {
	actual, err := git("merge-tree", "--write-tree", "--no-messages", "--merge-base="+change.base, target.base, change.tip)
	if mergeConflict(err) {
		return false, nil
	}
	if err != nil {
		return false, err
	}
	tree, err := git("rev-parse", "--verify", target.tip+"^{tree}")
	return err == nil && strings.TrimSpace(string(actual)) == strings.TrimSpace(string(tree)), err
}

func sameChange(git func(...string) ([]byte, error), source, landed commitRange) (bool, error) {
	// The reverse projection detects PR changes already present in a candidate parent.
	match, err := projectionMatches(git, landed, source)
	if err != nil || !match {
		return match, err
	}
	return projectionMatches(git, source, landed)
}

func gitMatches(git func(...string) ([]byte, error), args ...string) (bool, error) {
	_, err := git(args...)
	if mergeConflict(err) {
		return false, nil
	}
	return err == nil, err
}

func mergeConflict(err error) bool {
	var status *exec.ExitError
	return errors.As(err, &status) && status.ExitCode() == 1
}
