package main

import (
	"bytes"
	"context"
	"image"
	"image/png"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

type roundTripFunc func(*http.Request) (*http.Response, error)

func (f roundTripFunc) RoundTrip(req *http.Request) (*http.Response, error) { return f(req) }

func TestScreenshotUploadReturnsOnlyGitHubAttachmentLinks(t *testing.T) {
	var data bytes.Buffer
	if err := png.Encode(&data, image.NewRGBA(image.Rect(0, 0, 2, 2))); err != nil {
		t.Fatal(err)
	}
	for _, link := range []string{"https://github.com/user-attachments/assets/b117eb3a-ff04-43af-8734-4e106c60a649", "https://example.org/image.png"} {
		client := &http.Client{Transport: roundTripFunc(func(r *http.Request) (*http.Response, error) {
			body, err := io.ReadAll(r.Body)
			if err != nil || !bytes.Equal(body, data.Bytes()) || r.Method != "POST" || r.URL.Host != "uploads.github.com" || r.URL.Query().Get("repository_id") != "42" {
				t.Fatalf("unexpected upload to %v", r.URL)
			}
			return &http.Response{StatusCode: http.StatusCreated, Body: io.NopCloser(strings.NewReader(`{"url":"` + link + `"}`))}, nil
		})}
		got, err := uploadScreenshot(context.Background(), client, 42, "before-light.png", "test-token", data.Bytes())
		if strings.HasPrefix(link, "https://github.com/") {
			if err != nil || got != link {
				t.Fatalf("attachment = %q, error = %v", got, err)
			}
		} else if err == nil || got != "" {
			t.Fatalf("accepted unexpected attachment %q", got)
		}
	}
}

func TestScreenshotSectionReportsOnlyMissingImagesNamedInTheReport(t *testing.T) {
	dir := t.TempDir()
	names := []string{"before-light.png", "after-light.png", "before-dark.png", "after-dark.png"}
	var data bytes.Buffer
	if err := png.Encode(&data, image.NewRGBA(image.Rect(0, 0, 2, 2))); err != nil {
		t.Fatal(err)
	}
	for _, name := range names {
		if err := os.WriteFile(filepath.Join(dir, name), data.Bytes(), 0600); err != nil {
			t.Fatal(err)
		}
	}

	original := http.DefaultTransport
	t.Cleanup(func() { http.DefaultTransport = original })
	http.DefaultTransport = roundTripFunc(func(r *http.Request) (*http.Response, error) {
		return &http.Response{StatusCode: http.StatusCreated, Body: io.NopCloser(strings.NewReader(`{"url":"https://github.com/user-attachments/assets/b117eb3a-ff04-43af-8734-4e106c60a649"}`))}, nil
	})
	summary := strings.Join(names, " ")
	section := screenshotSection(context.Background(), dir, "42", "token", summary)
	if strings.Count(section, "](https://github.com/user-attachments/") != 4 {
		t.Fatal(section)
	}
	if err := os.Remove(filepath.Join(dir, "after-dark.png")); err != nil {
		t.Fatal(err)
	}
	section = screenshotSection(context.Background(), dir, "42", "token", summary)
	if strings.Count(section, "](https://github.com/user-attachments/") != 3 || !strings.Contains(section, "report mentions after-dark.png") {
		t.Fatal(section)
	}
	if section := screenshotSection(context.Background(), t.TempDir(), "42", "token", "Updated logging."); section != "" {
		t.Fatal(section)
	}
}

func TestMissingScreenshotMatchesACompleteFilename(t *testing.T) {
	dir := t.TempDir()
	for _, report := range []string{"sidebar-before-light.png", "before-light.png.bak", "before-light.png/notes.txt"} {
		if section := screenshotSection(context.Background(), dir, "42", "token", report); section != "" {
			t.Errorf("%q produced %q", report, section)
		}
	}
	for _, report := range []string{"See `before-light.png`.", "See ./images/before-light.png."} {
		if section := screenshotSection(context.Background(), dir, "42", "token", report); !strings.Contains(section, "report mentions before-light.png") {
			t.Errorf("%q produced %q", report, section)
		}
	}
}
