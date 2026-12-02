package hostedrevision

import "testing"

func TestCacheWarmRequiresAnActiveAdmittedRevision(t *testing.T) {
	for _, automatic := range []bool{false, true} {
		name := "manual"
		if automatic {
			name = "automatic"
		}
		t.Run(name, func(t *testing.T) {
			var f *fixture
			if automatic {
				f, _ = automaticFixture(t)
			} else {
				f = revisionFixture(t)
			}
			check := func() error {
				sha, err := AuthorizeCacheWarm(t.Context(), f.cfg.Client, f.cfg.Repository, f.cfg.Ref, 123)
				if err == nil && sha != f.cfg.WorkflowSHA {
					t.Fatalf("warm SHA = %q, want admitted SHA %q", sha, f.cfg.WorkflowSHA)
				}
				return err
			}
			if err := check(); err == nil {
				t.Fatal("missing admission authorized a cache warm")
			}
			c := openFixture(t, f.cfg)
			if ok, err := c.OpenRevision(t.Context()); !ok || err != nil {
				t.Fatalf("admit: %v, %v", ok, err)
			}
			if err := check(); err != nil {
				t.Fatal(err)
			}
			f.change(func() {
				f.status = "completed"
				if automatic {
					r := f.runs[123]
					r.Status = "completed"
					r.Conclusion = "cancelled"
					f.runs[123] = r
				}
			})
			if err := check(); err == nil {
				t.Fatal("completed parent authorized a cache warm")
			}
		})
	}
}

func TestCacheWarmRejectsACompletedRevisionOnAnActiveRun(t *testing.T) {
	f, c, a := acceptedFixture(t)
	if err := c.Report(t.Context(), a, Result{Status: "failed"}); err != nil {
		t.Fatal(err)
	}
	if _, err := AuthorizeCacheWarm(t.Context(), f.cfg.Client, f.cfg.Repository, f.cfg.Ref, a.Run.RunID); err == nil {
		t.Fatal("terminal receipt authorized a cache warm")
	}
}
