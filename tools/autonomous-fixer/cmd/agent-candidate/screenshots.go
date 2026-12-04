package main

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"image/png"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"time"

	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/fixer"
)

var reportPath = regexp.MustCompile(`[\pL\pN_./+%~@-]+`)

var attachmentURL = regexp.MustCompile("^https://github[.]com/user-attachments/assets/[0-9a-fA-F-]{36}$")

func screenshotSection(ctx context.Context, dir, repositoryID, token, summary string) string {
	id, err := strconv.ParseInt(repositoryID, 10, 64)
	canUpload := err == nil && id > 0
	client := &http.Client{Timeout: 20 * time.Second, CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}
	mentioned := make(map[string]bool)
	for _, path := range reportPath.FindAllString(summary, -1) {
		_, name := filepath.Split(strings.TrimSuffix(path, "."))
		mentioned[name] = true
	}
	var links []string
	for _, theme := range []string{"light", "dark"} {
		for _, stage := range []string{"before", "after"} {
			name := stage + "-" + theme + ".png"
			data, err := fixer.ReadHostedFile(filepath.Join(dir, name), 16<<20)
			if errors.Is(err, os.ErrNotExist) {
				if mentioned[name] {
					links = append(links, fmt.Sprintf("The report mentions %s, but the worker did not retain it for publication.", name))
				}
				continue
			}
			if err == nil && canUpload {
				var link string
				link, err = uploadScreenshot(ctx, client, id, name, token, data)
				if err == nil {
					links = append(links, fmt.Sprintf("![%s (%s theme)](%s)", stage, theme, link))
					continue
				}
			}
			links = append(links, fmt.Sprintf("See %s in the worker evidence artifact.", name))
		}
	}
	if len(links) == 0 {
		return ""
	}
	return "\n\n## Screenshots\n\n" + strings.Join(links, "\n\n")
}

func uploadScreenshot(ctx context.Context, client *http.Client, id int64, name, token string, data []byte) (string, error) {
	if _, err := png.DecodeConfig(bytes.NewReader(data)); err != nil {
		return "", err
	}
	target := fmt.Sprintf("https://uploads.github.com/user-attachments/assets?name=%s&content_type=image/png&repository_id=%d", name, id)
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, target, bytes.NewReader(data))
	if err != nil {
		return "", err
	}
	req.Header.Set("Authorization", "Bearer "+token)
	req.Header.Set("Content-Type", "image/png")
	req.Header.Set("Accept", "application/json")
	resp, err := client.Do(req)
	if err != nil {
		return "", err
	}
	defer resp.Body.Close()
	var attachment struct{ URL string }
	if resp.StatusCode != http.StatusCreated || json.NewDecoder(io.LimitReader(resp.Body, 4096)).Decode(&attachment) != nil || !attachmentURL.MatchString(attachment.URL) {
		return "", fmt.Errorf("GitHub did not return an image attachment")
	}
	return attachment.URL, nil
}
