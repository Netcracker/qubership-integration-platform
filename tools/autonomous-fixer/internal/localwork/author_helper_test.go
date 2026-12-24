package localwork

import (
	"context"
	"fmt"
	"io"
	"net"
	"net/http"
	"strings"
	"testing"
)

func TestAuthorHelperSocketRunsOneRequestAtATime(t *testing.T) {
	started := make(chan struct{})
	release := make(chan struct{})
	socket, stop, err := startAuthorHelper(context.Background(), func(ctx context.Context, number int, question string) (string, error) {
		if number == 1 {
			close(started)
			select {
			case <-release:
			case <-ctx.Done():
				return "", ctx.Err()
			}
		}
		return fmt.Sprintf("%d %s", number, question), nil
	})
	if err != nil {
		t.Fatal(err)
	}
	defer stop()
	client := &http.Client{Transport: &http.Transport{DialContext: func(ctx context.Context, _, _ string) (net.Conn, error) {
		var dialer net.Dialer
		return dialer.DialContext(ctx, "unix", socket)
	}}}
	t.Cleanup(client.CloseIdleConnections)
	ask := func(question string) (int, string, error) {
		response, err := client.Post("http://localhost/", "text/plain", strings.NewReader(question))
		if err != nil {
			return 0, "", err
		}
		defer response.Body.Close()
		body, err := io.ReadAll(response.Body)
		return response.StatusCode, string(body), err
	}
	first := make(chan error, 1)
	go func() {
		status, reply, err := ask("inspect handler")
		if err != nil || status != http.StatusOK || reply != "1 inspect handler" {
			first <- fmt.Errorf("first response: status=%d body=%q err=%v", status, reply, err)
			return
		}
		first <- nil
	}()
	<-started
	if status, _, err := ask("inspect caller"); err != nil || status != http.StatusConflict {
		t.Fatalf("concurrent response: status=%d err=%v", status, err)
	}
	close(release)
	if err := <-first; err != nil {
		t.Fatal(err)
	}
	if status, reply, err := ask("inspect caller"); err != nil || status != http.StatusOK || reply != "2 inspect caller" {
		t.Fatalf("second response: status=%d body=%q err=%v", status, reply, err)
	}
}
