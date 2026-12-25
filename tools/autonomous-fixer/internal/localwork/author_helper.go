package localwork

import (
	"context"
	"fmt"
	"io"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"sync"
)

func startAuthorHelper(ctx context.Context, answer func(context.Context, int, string) (string, error)) (string, func(), error) {
	directory, err := os.MkdirTemp("", "qip-author-helper-")
	if err != nil {
		return "", nil, err
	}
	socket := filepath.Join(directory, "ask.sock")
	listener, err := net.Listen("unix", socket)
	if err != nil {
		_ = os.RemoveAll(directory)
		return "", nil, err
	}
	ctx, cancel := context.WithCancel(ctx)
	var gate sync.Mutex
	number := 0
	server := &http.Server{
		BaseContext: func(net.Listener) context.Context { return ctx },
		Handler: http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			if r.Method != http.MethodPost || r.URL.Path != "/" {
				http.NotFound(w, r)
				return
			}
			if !gate.TryLock() {
				http.Error(w, "An author helper request is already running.", http.StatusConflict)
				return
			}
			defer gate.Unlock()
			if r.Context().Err() != nil {
				return
			}
			body, err := io.ReadAll(r.Body)
			if err != nil || strings.TrimSpace(string(body)) == "" {
				http.Error(w, "Send a source question as plain text.", http.StatusBadRequest)
				return
			}
			number++
			text, err := answer(r.Context(), number, string(body))
			if err != nil {
				http.Error(w, fmt.Sprintf("Author helper failed for request %d. %v", number, err), http.StatusInternalServerError)
				return
			}
			w.Header().Set("Content-Type", "text/plain; charset=utf-8")
			_, _ = io.WriteString(w, text)
		}),
	}
	stopped := make(chan struct{})
	go func() {
		defer close(stopped)
		_ = server.Serve(listener)
	}()
	stop := func() {
		cancel()
		_ = server.Close()
		<-stopped
		gate.Lock()
		gate.Unlock()
		_ = os.RemoveAll(directory)
	}
	return socket, stop, nil
}
