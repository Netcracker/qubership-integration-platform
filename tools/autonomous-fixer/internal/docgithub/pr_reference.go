package docgithub

import (
	"fmt"
	"regexp"
	"slices"
	"strings"
	"unicode"
	"unicode/utf8"
)

type pullRequestReference struct {
	Number            int    `json:"number"`
	Issue             int    `json:"issue"`
	ClosesIssue       bool   `json:"closes_issue"`
	Title             string `json:"title,omitempty"`
	BodyExcerpt       string `json:"body_excerpt,omitempty"`
	TextMentionsIssue bool   `json:"text_mentions_issue,omitempty"`
}

const (
	prTitleLimit   = 100
	prExcerptLimit = 160
	prExcerptCount = 8
)

var safeReferenceText = strings.NewReplacer("@", "＠", "::", "∶∶", "##[", "＃＃[", "${{", "＄{{")

func issueMentionPattern(repository string, issue int) *regexp.Regexp {
	repository = regexp.QuoteMeta(repository)
	return regexp.MustCompile(fmt.Sprintf(`(?i)(?:^|[^\pL\pN_./#-])((?:%s)?#%d|https://github\.com/%s/issues/%d)(?:$|[^\pL\pN_])`,
		repository, issue, repository, issue))
}

func describePullRequest(pr linkedPR, issue int, closesIssue bool, mention *regexp.Regexp) pullRequestReference {
	title := referenceLine(pr.Title)
	ref := pullRequestReference{
		Number: pr.Number, Issue: issue, ClosesIssue: closesIssue,
		Title: limitReferenceText(title, prTitleLimit), TextMentionsIssue: mention.MatchString(title),
	}
	for raw := range strings.SplitSeq(pr.BodyText, "\n") {
		line := referenceLine(raw)
		if match := mention.FindStringSubmatchIndex(line); match != nil {
			ref.TextMentionsIssue = true
			ref.BodyExcerpt = limitReferenceText(referenceWindow(line, match[2]), prExcerptLimit)
			break
		}
	}
	return ref
}

func referenceWindow(line string, mentionStart int) string {
	if utf8.RuneCountInString(line) <= prExcerptLimit {
		return line
	}
	before := []rune(line[:mentionStart])
	const room = prExcerptLimit / 2
	if len(before) <= room {
		return line
	}
	start := len(before) - room
	for i := start - 1; i < start+room/2; i++ {
		if before[i] == ' ' {
			start = i + 1
			break
		}
	}
	return "… " + string(before[start:]) + line[mentionStart:]
}

func referenceLine(text string) string {
	text = strings.Map(func(r rune) rune {
		if unicode.IsControl(r) || unicode.In(r, unicode.Cf) {
			return ' '
		}
		return r
	}, text)
	return strings.Join(strings.Fields(text), " ")
}

func limitReferenceText(text string, limit int) string {
	runes := []rune(text)
	if len(runes) > limit {
		cut := string(runes[:limit-1])
		if wordEnd := strings.LastIndexByte(cut, ' '); wordEnd >= 0 && utf8.RuneCountInString(cut[:wordEnd]) >= limit*3/4 {
			cut = cut[:wordEnd]
		}
		text = strings.TrimSpace(cut) + "…"
	}
	return safeReferenceText.Replace(text)
}

func (h *ReviewHold) withReferences(references []pullRequestReference) *ReviewHold {
	excerpts := 0
	for _, ref := range references {
		if !slices.Contains(h.PullRequests, ref.Number) && !slices.Contains(h.AmbiguousPRs, ref.Number) {
			continue
		}
		if excerpts >= prExcerptCount {
			ref.Title, ref.BodyExcerpt = "", ""
		}
		if ref.Title != "" || ref.BodyExcerpt != "" {
			excerpts++
		}
		h.References = append(h.References, ref)
	}
	return h
}

func referenceQuote(text string) string {
	delimiter := "`"
	for strings.Contains(text, delimiter) {
		delimiter += "`"
	}
	return delimiter + " " + text + " " + delimiter
}

func (r pullRequestReference) message(issue string) string {
	var parts []string
	if r.Title != "" {
		parts = append(parts, "PR title "+referenceQuote(r.Title)+".")
	}
	if r.BodyExcerpt != "" {
		parts = append(parts, "Description excerpt "+referenceQuote(r.BodyExcerpt)+".")
	}
	if r.ClosesIssue {
		parts = append(parts, "GitHub lists this PR as a closing PR for issue "+issue+".")
	} else {
		parts = append(parts, "GitHub has no closing link from this PR to issue "+issue+".")
		if !r.TextMentionsIssue {
			parts = append(parts, "The reference comes from the GitHub timeline.")
		}
	}
	return strings.Join(parts, " ")
}
