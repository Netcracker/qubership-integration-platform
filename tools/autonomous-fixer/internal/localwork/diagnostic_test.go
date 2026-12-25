package localwork

import (
	"context"
	"strings"
	"testing"
)

func TestClassifierCredentialNotInheritedByNativeProcess(t *testing.T) {
	t.Setenv("OPENROUTER_API_KEY", "fixture-secret")
	cfg := fixture(t)
	d, e := prepareEngineering(context.Background(), cfg)
	if e != nil {
		t.Fatal(e)
	}
	env, e := d.environment(t.TempDir())
	if e != nil {
		t.Fatal(e)
	}
	for _, v := range env {
		if strings.Contains(v, "fixture-secret") {
			t.Fatal("classifier key entered native environment")
		}
	}
}

func TestFailureDiagnosticRedactsHeadersAndURLCredentials(t *testing.T) {
	input := "ERROR request Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.credential.signature api_key=private-key password: local-password https://alice:privatepass@example.test/path"
	actual := sanitizeDiagnostic(input)
	for _, secret := range []string{"eyJhbGci", "private-key", "local-password", "privatepass"} {
		if strings.Contains(actual, secret) {
			t.Fatal("credential retained")
		}
	}
	if !strings.Contains(actual, "ERROR request") || !strings.Contains(actual, "example.test/path") {
		t.Fatal("diagnostic context lost")
	}
}
