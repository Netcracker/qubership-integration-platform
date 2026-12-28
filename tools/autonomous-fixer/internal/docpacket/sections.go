package docpacket

import (
	"iter"
	"math"
	"regexp"
	"slices"
	"sort"
	"strings"

	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/doctriage"
)

var settingName = regexp.MustCompile(`\b[A-Z][A-Z0-9]*(?:_[A-Z0-9]+)+\b`)

const titleSetting = 2

func settingRanks(issue Issue, diff string) (map[string]int, bool) {
	names := settingName.FindAllString(issue.Title, -1)
	if len(names) == 0 {
		return nil, false
	}
	ranks := make(map[string]int)
	for line := range strings.SplitSeq(diff, "\n") {
		if !isPatchChange(line) {
			continue
		}
		for _, name := range settingName.FindAllString(line, -1) {
			if slices.Contains(names, name) {
				ranks[name] = titleSetting
			}
		}
	}
	if len(ranks) == 0 {
		for _, name := range names {
			ranks[name] = titleSetting
		}
		return ranks, false
	}
	for _, name := range settingName.FindAllString(issue.Body, -1) {
		if !slices.Contains(names, name) {
			ranks[name] = 1
		}
	}
	return ranks, true
}

// selectHelpSections prefers mapped screens and changed pages. Otherwise it ranks the retrieved sections by issue terms.
func selectHelpSections(issue Issue, diff string, screens, resolved []DocMapping, pages []doctriage.Document) []doctriage.Document {
	relevant := make(map[string]bool)
	for _, mapping := range screens {
		relevant[mapping.CurrentPath] = true
	}
	changedHelp := make(map[string]bool)
	for _, mapping := range resolved {
		if mapping.CurrentPath != "" {
			relevant[mapping.CurrentPath] = true
			changedHelp[mapping.CurrentPath] = true
		}
	}
	type passage struct {
		doc                   doctriage.Document
		score                 int
		settingRank           int
		implementationHeading bool
	}
	title, body := terms(issue.Title), terms(issue.Body)
	var weights map[string]int
	var phrases map[[2]string]bool
	var titleSettingInChangedLines bool
	var settings map[string]int
	if len(relevant) == 0 {
		phrases = changedIdentifierPhrases(diff)
		body, weights = contentQuery(issue.Body, title, body, pages)
	} else {
		settings, titleSettingInChangedLines = settingRanks(issue, diff)
	}
	var matches []passage
	for _, page := range pages {
		if len(relevant) > 0 && !relevant[page.Path] {
			continue
		}
		pathWords := terms(page.Path)
		named := false
		for _, term := range title {
			if slices.Contains(pathWords, term) {
				named = true
				break
			}
		}
		if len(relevant) > 0 && !named && !changedHelp[page.Path] {
			continue
		}
		start := len(matches)
		hasTitleSetting := false
		for _, text := range markdownSections(page.Content) {
			if len(text) > doctriage.MaxHelpSectionBytes {
				continue
			}
			heading, sectionBody, _ := strings.Cut(text, "\n")
			if len(terms(sectionBody)) == 0 {
				continue
			}
			heading = strings.ToLower(heading)
			lower := strings.ToLower(text)
			score := 0
			for _, term := range title {
				if strings.Contains(lower, term) {
					score += 2 + weights[term]
				}
				if strings.Contains(heading, term) {
					score += 4
				}
				if strings.Contains(strings.ToLower(page.Path), term) {
					score++
				}
			}
			for _, term := range body {
				if strings.Contains(lower, term) {
					score += 1 + weights[term]
				}
			}
			if len(relevant) == 0 {
				score = int(float64(score) * 100 / math.Log2(float64(len(text)+2)))
			}
			matched := false
			if len(phrases) > 0 {
				for pair := range wordPairs(words.FindAllString(heading, -1)) {
					if phrases[pair] {
						matched = true
						break
					}
				}
			}
			rank := 0
			if len(settings) > 0 {
				for _, name := range settingName.FindAllString(text, -1) {
					rank = max(rank, settings[name])
				}
			}
			if score > 0 || matched || rank == titleSetting {
				matches = append(matches, passage{doctriage.Document{Path: page.Path, Content: text}, score, rank, matched})
				hasTitleSetting = hasTitleSetting || rank == titleSetting
			}
		}
		// A log line in the issue body alone can point to an unrelated troubleshooting section.
		if titleSettingInChangedLines && !hasTitleSetting {
			for i := start; i < len(matches); i++ {
				matches[i].settingRank = 0
			}
		}
	}
	sort.SliceStable(matches, func(i, j int) bool {
		if titleSettingInChangedLines && matches[i].settingRank != matches[j].settingRank {
			return matches[i].settingRank > matches[j].settingRank
		}
		return matches[i].score > matches[j].score
	})
	limit := min(doctriage.MaxHelpSections, len(matches))
	// A setting used only for reproduction must not displace the two strongest instructions.
	if !titleSettingInChangedLines && len(settings) > 0 {
		first := slices.IndexFunc(matches, func(m passage) bool { return m.settingRank == titleSetting })
		if first >= limit {
			matches[limit-1] = matches[first]
		}
	}
	// Keep the best issue match and prefer headings from the patch for the remaining places.
	if len(phrases) > 0 && len(matches) > 1 {
		rest := matches[1:]
		sort.SliceStable(rest, func(i, j int) bool {
			return rest[i].implementationHeading && !rest[j].implementationHeading
		})
	}
	var selected []doctriage.Document
	for _, m := range matches[:limit] {
		selected = append(selected, m.doc)
	}
	return selected
}

// contentQuery weights terms by inverse page frequency and preserves mixed-case identifiers.
func contentQuery(description string, title, body []string, pages []doctriage.Document) ([]string, map[string]int) {
	weights := make(map[string]int)
	lowerPages := make([]string, len(pages))
	for i, page := range pages {
		lowerPages[i] = strings.ToLower(page.Content)
	}
	// Keep identifiers such as TraceMe and DEBUG intact alongside prose search terms.
	seen := map[string]bool{}
	for _, term := range body {
		seen[term] = true
	}
	for _, token := range words.FindAllString(description, -1) {
		if token[1:] != strings.ToLower(token[1:]) {
			term := strings.ToLower(token)
			if !seen[term] {
				body = append(body, term)
				seen[term] = true
			}
			weights[term] = 5
		}
	}
	for _, term := range title {
		seen[term] = true
	}
	for term := range seen {
		count := 0
		for _, page := range lowerPages {
			if strings.Contains(page, term) {
				count++
			}
		}
		weights[term] = (1 + weights[term]) * len(pages) / max(1, count)
	}
	return body, weights
}

// Match help headings such as "Import Instructions" to changed names such as chainImportInstructionResults.
func changedIdentifierPhrases(diff string) map[[2]string]bool {
	pairs := make(map[[2]string]bool)
	for line := range strings.SplitSeq(diff, "\n") {
		if !isPatchChange(line) {
			continue
		}
		for _, identifier := range words.FindAllString(line, -1) {
			for pair := range wordPairs(strings.Fields(splitIdentifierWords(identifier))) {
				pairs[pair] = true
			}
		}
	}
	return pairs
}

func wordPairs(tokens []string) iter.Seq[[2]string] {
	return func(yield func([2]string) bool) {
		var previous string
		for _, token := range tokens {
			word := strings.TrimSuffix(strings.ToLower(token), "s")
			if previous != "" && !yield([2]string{previous, word}) {
				return
			}
			previous = word
		}
	}
}

func markdownSections(content string) []string {
	var sections []string
	start, offset := 0, 0
	var fence string
	for line := range strings.SplitAfterSeq(content, "\n") {
		trimmed := strings.TrimSpace(line)
		if fence != "" {
			if strings.HasPrefix(trimmed, fence) && strings.Trim(trimmed, fence[:1]) == "" {
				fence = ""
			}
		} else if strings.HasPrefix(trimmed, "```") || strings.HasPrefix(trimmed, "~~~") {
			fence = trimmed[:len(trimmed)-len(strings.TrimLeft(trimmed, trimmed[:1]))]
		} else {
			rest := strings.TrimLeft(line, "#")
			level := len(line) - len(rest)
			if level >= 1 && level <= 6 && strings.HasPrefix(rest, " ") && offset > start {
				sections = append(sections, content[start:offset])
				start = offset
			}
		}
		offset += len(line)
	}
	return append(sections, content[start:])
}
