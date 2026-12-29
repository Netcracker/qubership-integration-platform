package docpacket

import (
	"bytes"
	"errors"
	"fmt"
	"os/exec"
	"path"
	"regexp"
	"slices"
	"sort"
	"strings"
	"unicode"
)

type retrievalResult struct {
	docs, sources, evidence, limitations []string
	extraSources, sourceLimits           []string
	localLinksCapped                     bool
}
type rankedPage struct {
	path    string
	score   int
	matches []string
}

const localLinkPageLimit = 20
const sourceFileLimit = 20

var words = regexp.MustCompile(`[A-Za-z][A-Za-z0-9]{3,}`)
var links = regexp.MustCompile(`\]\(([^)#?]+)(?:[?#][^)]*)?\)`)
var stopWords = map[string]bool{"this": true, "that": true, "with": true, "from": true, "when": true, "then": true, "into": true, "have": true, "should": true, "using": true, "user": true, "issue": true, "change": true, "changes": true, "the": true, "file": true, "src": true, "components": true, "component": true, "schemas": true, "runtime": true, "catalog": true, "help": true, "docs": true, "readme": true, "main": true, "java": true, "tsx": true, "json": true, "typescript": true, "function": true, "const": true, "return": true, "import": true, "export": true, "class": true, "public": true, "private": true, "string": true, "boolean": true, "false": true, "true": true}

func IsHelpPage(name string) bool {
	if !strings.HasPrefix(name, "help/docs/") {
		return false
	}
	ext := path.Ext(name)
	return strings.EqualFold(ext, ".md") || strings.EqualFold(ext, ".mdx")
}

func ChangedHelpLinks(page, patch string) []string {
	var targets []string
	for line := range strings.SplitSeq(patch, "\n") {
		if isPatchChange(line) {
			targets = append(targets, LocalHelpLinks(page, line[1:])...)
		}
	}
	return targets
}

func LocalHelpLinks(page, text string) []string {
	var targets []string
	for _, m := range links.FindAllStringSubmatch(text, -1) {
		target := m[1]
		if strings.Contains(target, ":") || strings.HasPrefix(target, "/") {
			continue
		}
		target = path.Clean(path.Join(path.Dir(page), target))
		if !IsHelpPage(target) {
			continue
		}
		targets = append(targets, target)
	}
	return targets
}

func splitIdentifierWords(s string) string {
	// Split identifiers as well as path and prose words.
	var split strings.Builder
	var prev rune
	for _, r := range s {
		if unicode.IsUpper(r) && unicode.IsLower(prev) {
			split.WriteByte(' ')
		}
		split.WriteRune(r)
		prev = r
	}
	return split.String()
}

func terms(s string) []string {
	seen := map[string]bool{}
	var out []string
	for _, w := range words.FindAllString(splitIdentifierWords(s), -1) {
		w = strings.ToLower(w)
		if !stopWords[w] && !seen[w] {
			seen[w] = true
			out = append(out, w)
		}
	}
	sort.Strings(out)
	return out
}

func buildOnly(paths []string) bool {
	if len(paths) == 0 {
		return false
	}
	for _, p := range paths {
		if !(strings.HasSuffix(p, "/Dockerfile") || strings.HasPrefix(p, "infrastructure/docker/") || strings.HasPrefix(p, ".github/")) {
			return false
		}
	}
	return true
}

func isPatchChange(line string) bool {
	return (strings.HasPrefix(line, "+") || strings.HasPrefix(line, "-")) && !strings.HasPrefix(line, "+++") && !strings.HasPrefix(line, "---")
}

// retrieve searches only Git objects at the documentation revision.
func retrieve(git func(...string) ([]byte, error), sha string, changed []string, issue Issue, diff string, priority map[string]int) (retrievalResult, error) {
	var result retrievalResult
	if buildOnly(changed) {
		result.evidence = append(result.evidence, "Only build and infrastructure paths changed; no product help search is required by the retrieval plan.")
		return result, nil
	}
	tree, err := git("ls-tree", "-r", "--name-only", "-z", sha, "--", "help/docs")
	if err != nil {
		return result, err
	}
	var pages []string
	for _, p := range strings.Split(string(tree), "\x00") {
		if IsHelpPage(p) {
			pages = append(pages, p)
		}
	}
	sort.Strings(pages)
	pathTerms := terms(strings.Join(changed, " "))
	issueTerms := terms(issue.Title + " " + issue.Body)
	// Identifiers from changed lines are useful, but common prose and imports are noisy.
	var changedLines strings.Builder
	for _, line := range strings.Split(diff, "\n") {
		if isPatchChange(line) {
			changedLines.WriteString(line)
			changedLines.WriteByte(' ')
		}
	}
	symbolTerms := terms(changedLines.String())
	if len(symbolTerms) > 100 {
		symbolTerms = symbolTerms[:100]
		result.evidence = append(result.evidence, "Changed-line query terms capped at 100 in lexical order.")

	}
	result.evidence = append(result.evidence, fmt.Sprintf("Documentation search at %s: path terms %q; issue terms %q; changed-line terms %q. Score: 5 per path term in page path, 2 per path term in content, 2 per issue term and 1 per changed-line term in path or content; ties sort by path.", sha, pathTerms, issueTerms, symbolTerms))
	var ranked []rankedPage
	for _, p := range pages {
		b, e := git("show", sha+":"+p)
		if e != nil {
			return result, e
		}
		name := strings.ToLower(p)
		body := strings.ToLower(string(b))
		score := 0
		var matches []string
		for _, t := range pathTerms {
			if strings.Contains(name, t) {
				score += 5
				matches = append(matches, "path:"+t)
			}
			if strings.Contains(body, t) {
				score += 2
			}
		}
		for _, t := range issueTerms {
			if strings.Contains(name, t) || strings.Contains(body, t) {
				score += 2
				matches = append(matches, "issue:"+t)
			}
		}
		for _, t := range symbolTerms {
			if strings.Contains(name, t) || strings.Contains(body, t) {
				score++
				matches = append(matches, "symbol:"+t)
			}
		}
		if score > 0 {
			ranked = append(ranked, rankedPage{p, score, matches})
		}
	}
	sort.Slice(ranked, func(i, j int) bool {
		if ranked[i].score != ranked[j].score {
			return ranked[i].score > ranked[j].score
		}
		return ranked[i].path < ranked[j].path
	})
	const maxPages = 8
	for i, c := range ranked {
		if i < maxPages {
			result.docs = append(result.docs, c.path)
			result.evidence = append(result.evidence, fmt.Sprintf("Documentation search selected %s: score %d, matches %q.", c.path, c.score, c.matches))
		} else {
			result.evidence = append(result.evidence, fmt.Sprintf("Documentation search omitted %s: score %d, candidate limit %d.", c.path, c.score, maxPages))

		}
	}
	if len(ranked) == 0 {
		result.evidence = append(result.evidence, "Documentation search found no matching pages.")
	}
	// Include local Markdown links from selected pages, one hop, within a fixed candidate limit.
	seen := map[string]bool{}
	for _, p := range result.docs {
		seen[p] = true
	}
	for _, p := range append([]string(nil), result.docs...) {
		b, e := git("show", sha+":"+p)
		if e != nil {
			return result, e
		}
		for _, target := range LocalHelpLinks(p, string(b)) {
			if seen[target] {
				result.evidence = append(result.evidence, fmt.Sprintf("Selected local link %s from %s (already selected).", target, p))
				continue
			}
			seen[target] = true
			if len(terms(target)) > 0 {
				matched := false
				for _, term := range issueTerms {
					if strings.Contains(strings.ToLower(target), term) {
						matched = true
						break
					}
				}
				if !matched {
					result.evidence = append(result.evidence, fmt.Sprintf("Local link from %s omitted: %s does not match issue terms.", p, target))
					continue
				}
			}
			if _, e := git("cat-file", "-e", sha+":"+target); e != nil {
				result.evidence = append(result.evidence, fmt.Sprintf("Local link from %s omitted: %s is absent at %s.", p, target, sha))
				result.limitations = append(result.limitations, fmt.Sprintf("Local link from %s is unresolved: %s.", p, target))
				continue
			}
			if len(result.docs) >= localLinkPageLimit {
				result.evidence = append(result.evidence, fmt.Sprintf("Local link from %s omitted: %s exceeds the %d-page candidate limit.", p, target, localLinkPageLimit))
				result.localLinksCapped = true
				continue
			}
			result.docs = append(result.docs, target)
			result.evidence = append(result.evidence, fmt.Sprintf("Selected local link %s from %s.", target, p))
		}
	}
	// Current versions of changed production files complement the historical diff.
	sourceCandidates := append([]string(nil), changed...)
	rankSource := func(p string) int {
		switch {
		case strings.HasPrefix(p, "schemas/src/main/"):
			return 0
		case strings.Contains(p, "/resources/elements/"):
			return 1
		case strings.HasPrefix(p, "ui/src/pages/") || len(autoDocumentationCandidates([]string{p})) > 0:
			return 2
		case strings.HasPrefix(p, "ui/src/"):
			return 3
		default:
			return 4
		}
	}
	sort.SliceStable(sourceCandidates, func(i, j int) bool {
		a, b := sourceCandidates[i], sourceCandidates[j]
		if priority[a] != priority[b] {
			return priority[a] > priority[b]
		}
		return rankSource(a) < rankSource(b)
	})
	for _, p := range sourceCandidates {
		if strings.HasPrefix(p, "help/") || compressed(p) || npmLockfile(p) {
			continue
		}
		if _, e := git("cat-file", "-e", sha+":"+p); e != nil {
			result.evidence = append(result.evidence, fmt.Sprintf("Current source omitted: %s is absent at %s.", p, sha))
			continue
		}
		if len(result.sources) >= sourceFileLimit {
			result.evidence = append(result.evidence, fmt.Sprintf("Current source omitted: %s exceeds the %d-file candidate limit.", p, sourceFileLimit))
			result.sourceLimits = append(result.sourceLimits, "Current sources exceeded the file limit.")
			continue
		}
		result.sources = append(result.sources, p)
		result.evidence = append(result.evidence, fmt.Sprintf("Selected current source %s because its production path changed.", p))
	}
	seenSources := map[string]bool{}
	for _, p := range result.sources {
		seenSources[p] = true
	}
	// Search AI service types last so they cannot displace existing consumers.
	var identifiers, aiTypes []string
	for _, p := range changed {
		if path.Base(p) == "package.json" {
			continue
		}
		base := strings.TrimSuffix(path.Base(p), path.Ext(p))
		if len(base) >= 5 && base != "index" && base != "readme" && base != "schema" && !strings.ContainsAny(base, " .-") {
			identifiers = append(identifiers, base)
			if strings.HasPrefix(p, "ai-service/src/main/") && path.Ext(p) == ".java" {
				aiTypes = append(aiTypes, base)
			}
		}
	}
	consumers := result.findConsumers(git, sha, seenSources, identifiers, "UI, schemas, and runtime modules",
		"ui/src", "schemas", "runtime-catalog/src/main", "engine/src/main", "micro-engine/src/main",
		"integration-build-pipeline/src/main", "testing-service/internal")
	result.sources = append(result.sources, consumers...)
	result.extraSources = result.findConsumers(git, sha, seenSources, aiTypes, "ai-service", "ai-service/src/main")
	return result, nil
}

func (result *retrievalResult) findConsumers(git func(...string) ([]byte, error), sha string, seenSources map[string]bool, names []string, scope string, dirs ...string) []string {
	var selected []string
	sort.Strings(names)
	names = slices.Compact(names)
	for batch := range slices.Chunk(names, 64) {
		matches, err := sourceConsumers(git, sha, batch, dirs)
		if err != nil {
			result.evidence = append(result.evidence, fmt.Sprintf("Source consumer search for %q failed: %v.", batch, err))
			result.limitations = append(result.limitations, "Source consumer search failed.")
			continue
		}
		for _, name := range batch {
			result.evidence = append(result.evidence, fmt.Sprintf("Source consumer search at %s: fixed identifier %q in %s.", sha, name, scope))
			if len(matches[name]) == 0 {
				result.evidence = append(result.evidence, fmt.Sprintf("Source consumer search for %q returned no results.", name))
			}
			for _, p := range matches[name] {
				if seenSources[p] || compressed(p) || npmLockfile(p) {
					continue
				}
				seenSources[p] = true
				if len(seenSources) > sourceFileLimit {
					result.evidence = append(result.evidence, fmt.Sprintf("Source consumer %s omitted: %d-file candidate limit (identifier %q).", p, sourceFileLimit, name))
					result.sourceLimits = append(result.sourceLimits, "Source consumers exceeded the file limit.")
					continue
				}
				selected = append(selected, p)
				result.evidence = append(result.evidence, fmt.Sprintf("Selected source consumer %s: fixed identifier %q.", p, name))
			}
		}
	}
	return selected
}

func sourceConsumers(git func(...string) ([]byte, error), sha string, names, dirs []string) (map[string][]string, error) {
	args := []string{"grep", "-a", "-z", "-F"}
	for _, name := range names {
		args = append(args, "-e", name)
	}
	args = append(args, sha, "--")
	args = append(args, dirs...)
	out, err := git(args...)
	if err != nil {
		var exit *exec.ExitError
		if errors.As(err, &exit) && exit.ExitCode() == 1 {
			return nil, nil
		}
		return nil, err
	}
	// A line can match several identifiers, including one that is a prefix of another.
	found := make(map[string][]string)
	for len(out) > 0 {
		entry, rest, ok := bytes.Cut(out, []byte{0})
		if !ok {
			return nil, fmt.Errorf("missing file name delimiter in git grep output")
		}
		line, tail, _ := bytes.Cut(rest, []byte{'\n'})
		out = tail
		file := strings.TrimPrefix(string(entry), sha+":")
		for _, name := range names {
			files := found[name]
			if (len(files) == 0 || files[len(files)-1] != file) && bytes.Contains(line, []byte(name)) {
				found[name] = append(files, file)
			}
		}
	}
	return found, nil
}
