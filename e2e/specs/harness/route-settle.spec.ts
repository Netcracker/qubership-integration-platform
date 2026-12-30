/**
 * `trackRouteApi`, which `specs/ui/routes-smoke.spec.ts` uses instead of `waitForLoadState("networkidle")`.
 *
 * Shown failing: dropping the quiet-timer reset in `scheduleQuiet` failed the chained-request
 * case; removing the `EVENT_POLL` exclusion failed the ignored-traffic case; keeping `parsed.search`
 * in `trackedPath` failed the redaction assertions; skipping the in-flight check in `run`'s timer
 * failed the blocked-readiness case; restarting the full `timeoutMs` in `settle` failed the
 * shared-deadline case; skipping pending-request annotation on `ready` errors failed the
 * readiness-error case; omitting `source.off("request", onRequest)` failed the cleanup case.
 */
import { EventEmitter } from "node:events";
import { test, expect } from "@playwright/test";
import { trackRouteApi, type RequestSource, type TrackedRequest } from "../../support/route-settle.js";

function fakeRequest(method: string, url: string, resourceType = "fetch"): TrackedRequest {
  return { method: () => method, url: () => url, resourceType: () => resourceType };
}

function fakePage(): EventEmitter & RequestSource {
  return new EventEmitter() as EventEmitter & RequestSource;
}

test.describe("route api settling", () => {
  test("waits for pre-settle and chained API requests to finish", async () => {
    const page = fakePage();
    const api = trackRouteApi(page);
    try {
      const first = fakeRequest("GET", "http://localhost:8080/api/v1/cip/catalog/chains");
      const chained = fakeRequest("POST", "http://localhost:8080/api/v1/cip/sessions/search", "xhr");
      page.emit("request", first);

      let settled = false;
      const waiting = api.settle("/chains", { quietMs: 40, timeoutMs: 1_000 }).then(() => {
        settled = true;
      });

      await new Promise((resolve) => setTimeout(resolve, 60));
      expect(settled).toBe(false);

      page.emit("requestfinished", first);
      await new Promise((resolve) => setTimeout(resolve, 15));
      page.emit("request", chained);

      await new Promise((resolve) => setTimeout(resolve, 50));
      expect(settled).toBe(false);

      page.emit("requestfailed", chained);
      await waiting;
      expect(settled).toBe(true);
    } finally {
      api.stop();
    }
  });

  test("ignores event polling, SSE, WebSockets, and non-API traffic", async () => {
    const page = fakePage();
    const api = trackRouteApi(page);
    try {
      page.emit("request", fakeRequest("GET", "http://localhost:8080/api/v1/cip/catalog/events?lastEventId=1"));
      page.emit("request", fakeRequest("GET", "http://localhost:8080/api/v1/cip/stream", "eventsource"));
      page.emit("request", fakeRequest("GET", "http://localhost:8080/api/v1/cip/ws", "websocket"));
      page.emit("request", fakeRequest("GET", "https://sso.example.test/session/check"));
      page.emit("request", fakeRequest("GET", "http://localhost:8080/assets/app.js", "script"));

      await api.settle("/admintools/audit", { quietMs: 20, timeoutMs: 500 });
    } finally {
      api.stop();
    }
  });

  test("fails naming in-flight API requests without query strings", async () => {
    const page = fakePage();
    const api = trackRouteApi(page);
    try {
      page.emit("request", fakeRequest("GET", "http://localhost:8080/api/v1/cip/catalog/audit?token=secret"));
      await expect(api.settle("/admintools/audit", { quietMs: 20, timeoutMs: 60 })).rejects.toThrow(
        /^route \/admintools\/audit still had 1 API request\(s\) in flight after 60 ms: GET \/api\/v1\/cip\/catalog\/audit$/,
      );
    } finally {
      api.stop();
    }
  });

  test("reports pending API requests that block route readiness", async () => {
    const page = fakePage();
    const api = trackRouteApi(page);
    try {
      const blocked = api.run(
        "/admintools/testing",
        async () => {
          page.emit("request", fakeRequest("GET", "http://localhost:8080/api/v1/cip/testing-service/mode?k=secret"));
          // Simulate a redirect assertion waiting indefinitely while TestingGuard waits for `/mode`.
          await new Promise(() => {});
        },
        { quietMs: 20, timeoutMs: 60 },
      );
      await expect(blocked).rejects.toThrow(
        /^route \/admintools\/testing did not become ready within 60 ms while 1 API request\(s\) stayed in flight: GET \/api\/v1\/cip\/testing-service\/mode$/,
      );
    } finally {
      api.stop();
    }
  });

  test("enforces deadline when readiness has no pending API", async () => {
    const page = Object.assign(fakePage(), { url: () => "http://localhost:8080/not-found" });
    const api = trackRouteApi(page);
    try {
      const stalled = api.run(
        "/admintools/testing",
        async () => {
          await new Promise(() => {});
        },
        { quietMs: 20, timeoutMs: 60 },
      );
      await expect(stalled).rejects.toThrow(
        /^route \/admintools\/testing did not become ready within 60 ms \(current path: \/not-found\)$/,
      );
    } finally {
      api.stop();
    }
  });

  test("enforces one shared deadline across readiness and settling", async () => {
    const page = fakePage();
    const api = trackRouteApi(page);
    try {
      const slow = api.run(
        "/chains",
        async () => {
          await new Promise((resolve) => setTimeout(resolve, 60));
          page.emit("request", fakeRequest("GET", "http://localhost:8080/api/v1/cip/catalog/chains"));
        },
        { quietMs: 30, timeoutMs: 90 },
      );
      const error = await slow.catch((caught: unknown) => caught);
      expect(error).toBeInstanceOf(Error);
      const match = /^route \/chains still had 1 API request\(s\) in flight after (\d+) ms: GET \/api\/v1\/cip\/catalog\/chains$/.exec(
        (error as Error).message,
      );
      expect(match, (error as Error).message).not.toBeNull();
      expect(Number(match![1])).toBeLessThan(60);
    } finally {
      api.stop();
    }
  });

  test("annotates readiness errors when API requests are pending", async () => {
    const page = fakePage();
    const api = trackRouteApi(page);
    try {
      await expect(
        api.run(
          "/devtools",
          async () => {
            throw new Error("expected /devtools/maas/kafka");
          },
          { quietMs: 20, timeoutMs: 200 },
        ),
      ).rejects.toThrow(/^expected \/devtools\/maas\/kafka$/);

      const req = fakeRequest("GET", "http://localhost:8080/api/v1/cip/maas/kafka?token=secret");
      await expect(
        api.run(
          "/devtools",
          async () => {
            page.emit("request", req);
            throw new Error("expected /devtools/maas/kafka");
          },
          { quietMs: 20, timeoutMs: 200 },
        ),
      ).rejects.toThrow(
        /^expected \/devtools\/maas\/kafka \(in-flight API requests on \/devtools: GET \/api\/v1\/cip\/maas\/kafka\)$/,
      );
      page.emit("requestfinished", req);
    } finally {
      api.stop();
    }
  });

  test("detaches listeners on stop", () => {
    const page = fakePage();
    const api = trackRouteApi(page);
    expect(page.listenerCount("request")).toBe(1);
    expect(page.listenerCount("requestfinished")).toBe(1);
    expect(page.listenerCount("requestfailed")).toBe(1);

    api.stop();
    expect(page.listenerCount("request")).toBe(0);
    expect(page.listenerCount("requestfinished")).toBe(0);
    expect(page.listenerCount("requestfailed")).toBe(0);
  });
});
