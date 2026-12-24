package docpacket

import (
	"fmt"
	"regexp"
	"slices"
	"strconv"
	"strings"
)

var issueReferenceLine = regexp.MustCompile(`(?i)^(?:refs?|references?|closes?|closed|fix(?:es|ed)?|resolves?|resolved)(?:[ \t]*:[ \t]*|[ \t]+)(.+)$`)
var issueReferenceToken = regexp.MustCompile(`(?i)^(?:(?:[\w.-]+/[\w.-]+)?#[1-9][0-9]*|https://github\.com/[\w.-]+/[\w.-]+/issues/[1-9][0-9]*)$`)
var fullCommitSHA = regexp.MustCompile(`^[a-f0-9]{40}$`)

// ExplicitIssueReference reports whether a commit subject or trailer names the issue as work covered by the commit.
func ExplicitIssueReference(message, repository string, issue int) bool {
	return slices.Contains(ExplicitIssueNumbers(message, repository), issue)
}

func ExplicitIssueNumbers(message, repository string) []int {
	message = strings.TrimSpace(strings.ReplaceAll(message, "\r\n", "\n"))
	subject, _, _ := strings.Cut(message, "\n")
	trailers := []string{subject}
	if i := strings.LastIndex(message, "\n\n"); i >= 0 {
		trailers = append(trailers, strings.Split(message[i+2:], "\n")...)
	}
	var numbers []int
	for _, line := range trailers {
		match := issueReferenceLine.FindStringSubmatch(strings.TrimSpace(line))
		if len(match) == 0 {
			continue
		}
		refs := strings.Fields(strings.ReplaceAll(strings.TrimSuffix(match[1], "."), ",", " "))
		if slices.ContainsFunc(refs, func(ref string) bool { return !issueReferenceToken.MatchString(ref) }) {
			continue
		}
		for _, ref := range refs {
			prefix, raw, ok := strings.Cut(ref, "#")
			if !ok {
				prefix, raw, _ = strings.Cut(strings.ToLower(ref), "/issues/")
				if !strings.EqualFold(prefix, "https://github.com/"+repository) {
					continue
				}
			} else if prefix != "" && !strings.EqualFold(prefix, repository) {
				continue
			}
			if number, err := strconv.Atoi(raw); err == nil {
				numbers = append(numbers, number)
			}
		}
	}
	return numbers
}

func scopedRanges(git func(...string) ([]byte, error), commits []string, repository string, issue int, base, head string) ([]commitRange, error) {
	requested := map[string]bool{}
	for _, sha := range commits {
		if !fullCommitSHA.MatchString(sha) || requested[sha] {
			return nil, fmt.Errorf("scoped commit %q must be a unique full commit SHA", sha)
		}
		requested[sha] = true
	}
	history, err := git("rev-list", "--topo-order", "--reverse", head, "^"+base)
	if err != nil {
		return nil, err
	}
	var changes []commitRange
	for _, sha := range strings.Fields(string(history)) {
		if !requested[sha] {
			continue
		}
		out, err := git("show", "-s", "--format=%P%x00%B", sha)
		if err != nil {
			return nil, err
		}
		parentList, message, _ := strings.Cut(string(out), "\x00")
		parents := strings.Fields(parentList)
		if len(parents) != 1 || !ExplicitIssueReference(message, repository, issue) {
			return nil, fmt.Errorf("commit %s requires one parent and an explicit reference to issue #%d", sha, issue)
		}
		changes = append(changes, commitRange{base: parents[0], tip: sha})
		delete(requested, sha)
	}
	if len(requested) != 0 {
		for _, sha := range commits {
			if requested[sha] {
				return nil, fmt.Errorf("commit %s is outside the verified PR history", sha)
			}
		}
	}
	return changes, nil
}
