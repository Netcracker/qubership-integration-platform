package hostedcandidate

import (
	"fmt"
	"regexp"
	"slices"
	"strings"
	"unicode"

	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/fixer"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/workcycle"
)

const verificationHeading = "How to verify"
const decisionLabel = "End-to-end decision:"

// All sections and the footer must fit within GitHub's body limit after escaping.
const draftSectionLimit = 2000
const draftTitleLimit = 95

var draftHeadings = []string{"Breaking changes", "Why", "What", "User-visible changes", verificationHeading, "For the reviewer"}
var conventionalFixTitle = regexp.MustCompile(`^fix\([a-z][a-z0-9-]*(,[a-z][a-z0-9-]*)*\): \S`)

var draftText = strings.NewReplacer(
	"&", "&amp;", "<", "&lt;", ">", "&gt;", "@", "＠", "#", "＃",
	":", "&#58;", ".", "\\.", "\\", "\\\\", "`", "\\`",
	"[", "\\[", "]", "\\]", "*", "\\*", "_", "\\_", "!", "\\!", "|", "\\|", "~", "\\~",
	"-", "\\-", "+", "\\+", "=", "\\=",
)

// The publisher places literal commands in code blocks to retain copyable syntax.
var commandText = strings.NewReplacer(
	"&", "&amp;", "<", "&lt;", ">", "&gt;", "@", "&#64;", "#", "&#35;", ":", "&#58;",
)

func legacyDraft(summary string) *workcycle.PullRequestDraft {
	lines := strings.Split(strings.TrimSpace(summary), "\n")
	start, authorTitle := len(lines), ""
	for i := len(lines) - 1; i >= 0; i-- {
		if value, ok := strings.CutPrefix(strings.TrimSpace(lines[i]), "PR title: "); ok {
			start, authorTitle = i+1, value
			break
		}
	}
	if start == len(lines) && authorTitle == "" {
		if draft := maintainerDraft(summary); draft != nil {
			return draft
		}
	}
	sections := make(map[string][]string, len(draftHeadings))
	section, decision := "", ""
	for i, line := range lines[start:] {
		line = strings.TrimSpace(line)
		if start+i == len(lines)-1 && strings.EqualFold(line, "Outcome: fixed") {
			break
		}
		if heading, ok := strings.CutPrefix(line, "## "); ok {
			section = heading
			continue
		}
		if !slices.Contains(draftHeadings, section) {
			continue
		}
		if section == verificationHeading {
			if value, ok := strings.CutPrefix(line, decisionLabel); ok {
				decision = strings.TrimSpace(value)
				continue
			}
		}
		sections[section] = append(sections[section], line)
	}

	return &workcycle.PullRequestDraft{
		BreakingChanges:    strings.Join(sections["Breaking changes"], "\n"),
		UserVisibleChanges: strings.Join(sections["User-visible changes"], "\n"),
		Title:              authorTitle, Why: strings.Join(sections["Why"], "\n"),
		What:         strings.Join(sections["What"], "\n"),
		Verification: strings.Join(sections[verificationHeading], "\n"),
		EndToEnd:     decision, Reviewer: strings.Join(sections["For the reviewer"], "\n"),
	}
}

var closingLine = regexp.MustCompile(`\n+Fixes #[0-9]+[.]?$`)

func maintainerDraft(summary string) *workcycle.PullRequestDraft {
	report, draft, found := strings.Cut(summary, "\n## Maintainer draft\n")
	if !found {
		return nil
	}
	title, description, found := strings.Cut(draft, "**PR description**")
	title, labeled := strings.CutPrefix(strings.TrimSpace(title), "**PR title**")
	if !found || !labeled {
		return nil
	}
	_, verification, _ := strings.Cut(report, "\n### Verification\n")
	verification, _, _ = strings.Cut(verification, "\n#")
	return &workcycle.PullRequestDraft{
		Title:        strings.Trim(strings.TrimSpace(title), "`"),
		What:         closingLine.ReplaceAllString(strings.TrimSpace(description), ""),
		Verification: verification,
	}
}

func draftFromAuthor(author fixer.HostedAuthorContent, issueTitle string) (title, body string) {
	draft := author.PullRequest
	if draft == nil {
		draft = legacyDraft(author.Summary)
	}
	decision := draft.EndToEnd
	if decision == "" {
		decision = "The author report did not record an end-to-end decision."
	}
	sections := map[string]string{
		"Breaking changes": draft.BreakingChanges, "User-visible changes": draft.UserVisibleChanges,
		"Why": draft.Why, "What": draft.What,
		verificationHeading: draft.Verification, "For the reviewer": draft.Reviewer,
	}
	var blocks []string
	for _, heading := range draftHeadings {
		content := renderDraftSection(sections[heading], heading == verificationHeading)
		if heading == verificationHeading {
			if content == "" {
				content = "The author report did not provide reviewer verification steps."
			}
			content += "\n\n**" + decisionLabel + "** " + draftText.Replace(limitDraftText(decision))
		}
		if content != "" {
			blocks = append(blocks, "## "+heading+"\n\n"+content)
		}
	}
	return draftTitle(draft.Title, issueTitle), strings.Join(blocks, "\n\n")
}

func renderDraftSection(content string, allowCommands bool) string {
	lines := strings.Split(limitDraftText(strings.TrimSpace(content)), "\n")
	for i, line := range lines {
		if command, ok := strings.CutPrefix(line, "Command: "); ok && allowCommands {
			note := ""
			if quoted, ok := strings.CutPrefix(command, "`"); ok {
				literal, suffix, closed := strings.Cut(quoted, "`")
				if closed && suffix == "" {
					command = literal
				} else if result, ok := strings.CutPrefix(suffix, " — "); ok {
					command = literal
					note = "\n" + draftText.Replace(result)
				}
			}
			if strings.Contains(command, "/home/runner/work/_temp/") || strings.Contains(command, "$RUNNER_TEMP/") || strings.Contains(command, "${RUNNER_TEMP}/") {
				lines[i] = "The worker ran this check in its temporary directory. See the linked author evidence." + note
				continue
			}
			lines[i] = "\n<pre><code>" + commandText.Replace(command) + "</code></pre>\n" + note
		} else if bullet, ok := strings.CutPrefix(line, "- "); ok {
			lines[i] = "- " + draftText.Replace(bullet)
		} else {
			lines[i] = draftText.Replace(line)
		}
	}
	return strings.TrimSpace(strings.Join(lines, "\n"))
}

func limitDraftText(content string) string {
	runes := []rune(content)
	if len(runes) <= draftSectionLimit {
		return content
	}
	return string(runes[:draftSectionLimit]) + "…"
}

func validDraftTitle(title string) bool {
	return conventionalFixTitle.MatchString(title) && len([]rune(title)) <= draftTitleLimit
}

func ValidateDraft(d workcycle.PullRequestDraft) error {
	if !validDraftTitle(d.Title) || strings.Join(strings.Fields(d.Title), " ") != d.Title || strings.IndexFunc(d.Title, unicode.IsControl) >= 0 {
		return fmt.Errorf("use a single-line title like fix(ui): restore selection, up to %d characters with single spaces", draftTitleLimit)
	}
	if d.Why == "" || d.What == "" || d.Verification == "" || d.EndToEnd == "" {
		return fmt.Errorf("include why, what, verification, and end_to_end in pull_request for a verified fix")
	}
	for _, field := range []struct{ name, value string }{
		{"breaking_changes", d.BreakingChanges}, {"why", d.Why}, {"what", d.What}, {"user_visible_changes", d.UserVisibleChanges},
		{"verification", d.Verification}, {"end_to_end", d.EndToEnd}, {"reviewer", d.Reviewer},
	} {
		if len([]rune(field.value)) > draftSectionLimit {
			return fmt.Errorf("shorten pull_request.%s to %d characters or fewer", field.name, draftSectionLimit)
		}
	}
	_, body := draftFromAuthor(fixer.HostedAuthorContent{PullRequest: &d}, "")
	if len([]rune(body)) > 60000 {
		return fmt.Errorf("shorten the formatted description to leave room for screenshots and the PR footer")
	}
	return nil
}

func draftTitle(authorTitle, issueTitle string) string {
	title := strings.Join(strings.Fields(authorTitle), " ")
	if !validDraftTitle(title) {
		title = "fix: " + strings.Join(strings.Fields(issueTitle), " ")
	}
	title = strings.Map(func(r rune) rune {
		switch r {
		case '@':
			return '＠'
		case '#':
			return '＃'
		}
		if unicode.IsControl(r) {
			return -1
		}
		return r
	}, title)
	runes := []rune(title)
	return strings.TrimSpace(string(runes[:min(len(runes), draftTitleLimit)]))
}
