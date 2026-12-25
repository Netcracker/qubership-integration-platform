package localwork

import (
	"os"
	"regexp"
	"strings"
)

var credentialValue = regexp.MustCompile(`(?i)(authorization|cookie|api[_-]?key|access[_-]?token|password|secret)(["'\s:=]+)([^\s,"'}]+)`)
var bearerValue = regexp.MustCompile(`(?i)bearer\s+[A-Za-z0-9._~+/=-]+`)
var urlCredentials = regexp.MustCompile(`(?i)(https?://)[^/@\s]+:[^/@\s]+@`)
var providerToken = regexp.MustCompile(`(?:sk-[A-Za-z0-9_-]{12,}|gh[pousr]_[A-Za-z0-9_]{12,}|github_pat_[A-Za-z0-9_]+)`)

func sanitizeDiagnostic(text string) string {
	text = RedactDiagnostic(text)
	if len(text) > 6000 {
		text = text[len(text)-6000:]
	}
	return text
}

// RedactDiagnostic masks known credentials and token patterns in diagnostic text.
func RedactDiagnostic(text string) string {
	for _, key := range []string{"OPENROUTER_API_KEY", "OPENAI_API_KEY", "GITHUB_TOKEN", "GH_TOKEN", "GH_ACCESS_TOKEN", "AGENT_PROJECT_TOKEN"} {
		if secret := os.Getenv(key); secret != "" {
			text = strings.ReplaceAll(text, secret, "<REDACTED>")
		}
	}
	text = bearerValue.ReplaceAllString(text, "Bearer <REDACTED>")
	text = credentialValue.ReplaceAllString(text, "${1}${2}<REDACTED>")
	text = urlCredentials.ReplaceAllString(text, "${1}<REDACTED>@")
	return providerToken.ReplaceAllString(text, "<REDACTED>")
}
