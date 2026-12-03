package main

import (
	"bytes"
	"context"
	"image"
	"image/png"
	"io"
	"net/http"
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
