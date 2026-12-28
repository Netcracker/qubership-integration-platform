/**
 * Tracks a route's `/api/` fetch/XHR requests so `routes-smoke.spec.ts` waits for load requests
 * without `waitForLoadState("networkidle")`.
 *
 * `EventPooling.tsx` polls `GET /api/v1/cip/catalog/events` every 3 seconds on every screen, and
 * external deployments can also keep non-`/api/` background connections open, so `networkidle` can
 * stall for the full test timeout without naming what kept the network busy.
 */

export interface TrackedRequest {
  method(): string;
  url(): string;
  resourceType(): string;
}

export interface RequestSource {
  on(event: "request" | "requestfinished" | "requestfailed", listener: (request: TrackedRequest) => void): void;
  off(event: "request" | "requestfinished" | "requestfailed", listener: (request: TrackedRequest) => void): void;
  url?(): string;
}

export interface SettleOptions {
  /** How long no tracked `/api/` request must be in flight before the route settles. */
  quietMs?: number;
  /** Maximum time to wait for tracked `/api/` requests on one route. */
  timeoutMs?: number;
}

export interface RouteApiTracker {
  /** Currently in-flight tracked `/api/` requests as `METHOD /pathname` labels. */
  pending(): string[];
  /** Waits until tracked `/api/` requests stay empty for `quietMs`, or throws naming what stayed active. */
  settle(route: string, options?: SettleOptions): Promise<void>;
  /**
   * Runs `ready` (navigation, redirect, and landmark assertions) under one strict deadline with
   * `settle`, reporting pending `/api/` requests when readiness is blocked or fails.
   */
  run(route: string, ready: () => Promise<void>, options?: SettleOptions): Promise<void>;
  /** Detaches listeners from the page. Always call in `finally`. */
  stop(): void;
}

/** Global notification poller (`ui/src/components/notifications/EventPooling.tsx`). */
const EVENT_POLL = /^\/api\/v\d+\/[^/]+\/catalog\/events$/;
const API_RESOURCE_TYPES = new Set(["fetch", "xhr"]);
const DEFAULT_QUIET_MS = 500;
const DEFAULT_TIMEOUT_MS = 20_000;

function trackedPath(request: TrackedRequest): string | undefined {
  if (!API_RESOURCE_TYPES.has(request.resourceType())) return undefined;
  const parsed = URL.parse(request.url());
  if (!parsed || !parsed.pathname.startsWith("/api/")) return undefined;
  if (request.method().toUpperCase() === "GET" && EVENT_POLL.test(parsed.pathname)) return undefined;
  return parsed.pathname;
}

function labelOf(request: TrackedRequest, pathname: string): string {
  return `${request.method().toUpperCase()} ${pathname}`;
}

function currentPathname(source: RequestSource): string | undefined {
  const raw = source.url?.();
  if (!raw) return undefined;
  return URL.parse(raw)?.pathname;
}

/**
 * Starts tracking `/api/` fetch/XHR requests on `source`. Call before `page.goto()` so requests
 * fired during mount are captured before `settle()` starts waiting.
 */
export function trackRouteApi(source: RequestSource): RouteApiTracker {
  const active = new Map<TrackedRequest, string>();
  let lastSeen: string | undefined;
  let onChange: (() => void) | undefined;

  const onRequest = (request: TrackedRequest) => {
    const pathname = trackedPath(request);
    if (!pathname) return;
    const label = labelOf(request, pathname);
    active.set(request, label);
    lastSeen = label;
    onChange?.();
  };

  const onDone = (request: TrackedRequest) => {
    if (!active.delete(request)) return;
    onChange?.();
  };

  source.on("request", onRequest);
  source.on("requestfinished", onDone);
  source.on("requestfailed", onDone);

  const pending = (): string[] => [...active.values()];

  const settleError = (route: string, quietMs: number, timeoutMs: number): Error => {
    const inFlight = pending();
    if (inFlight.length > 0) {
      return new Error(
        `route ${route} still had ${inFlight.length} API request(s) in flight after ${timeoutMs} ms: ${inFlight.join(", ")}`,
      );
    }
    return new Error(
      `route ${route} did not stay quiet for ${quietMs} ms within ${timeoutMs} ms` +
        (lastSeen ? ` (last API request: ${lastSeen})` : ""),
    );
  };

  const settle = (route: string, options: SettleOptions = {}): Promise<void> => {
    const quietMs = options.quietMs ?? DEFAULT_QUIET_MS;
    const timeoutMs = options.timeoutMs ?? DEFAULT_TIMEOUT_MS;
    if (timeoutMs <= 0) return Promise.reject(settleError(route, quietMs, timeoutMs));
    return new Promise<void>((resolve, reject) => {
      let quietTimer: ReturnType<typeof setTimeout> | undefined;
      let deadlineTimer: ReturnType<typeof setTimeout> | undefined;

      const clear = () => {
        if (quietTimer !== undefined) clearTimeout(quietTimer);
        if (deadlineTimer !== undefined) clearTimeout(deadlineTimer);
        quietTimer = undefined;
        deadlineTimer = undefined;
        onChange = undefined;
      };

      const scheduleQuiet = () => {
        if (quietTimer !== undefined) clearTimeout(quietTimer);
        quietTimer = undefined;
        if (active.size === 0) {
          quietTimer = setTimeout(() => {
            clear();
            resolve();
          }, quietMs);
        }
      };

      deadlineTimer = setTimeout(() => {
        const error = settleError(route, quietMs, timeoutMs);
        clear();
        reject(error);
      }, timeoutMs);

      onChange = scheduleQuiet;
      scheduleQuiet();
    });
  };

  const run = async (route: string, ready: () => Promise<void>, options: SettleOptions = {}): Promise<void> => {
    const quietMs = options.quietMs ?? DEFAULT_QUIET_MS;
    const timeoutMs = options.timeoutMs ?? DEFAULT_TIMEOUT_MS;
    const deadline = Date.now() + timeoutMs;

    await new Promise<void>((resolve, reject) => {
      let finished = false;

      const timer = setTimeout(() => {
        if (finished) return;
        finished = true;
        const inFlight = pending();
        if (inFlight.length > 0) {
          reject(
            new Error(
              `route ${route} did not become ready within ${timeoutMs} ms while ${inFlight.length} API request(s) stayed in flight: ${inFlight.join(", ")}`,
            ),
          );
          return;
        }
        const landed = currentPathname(source);
        reject(
          new Error(
            `route ${route} did not become ready within ${timeoutMs} ms` +
              (landed && landed !== route ? ` (current path: ${landed})` : "") +
              (lastSeen ? ` (last API request: ${lastSeen})` : ""),
          ),
        );
      }, timeoutMs);

      ready().then(
        () => {
          if (finished) return;
          finished = true;
          clearTimeout(timer);
          resolve();
        },
        (cause: unknown) => {
          if (finished) return;
          finished = true;
          clearTimeout(timer);
          const inFlight = pending();
          if (inFlight.length > 0) {
            const detail = cause instanceof Error ? cause.message : String(cause);
            reject(
              new Error(`${detail} (in-flight API requests on ${route}: ${inFlight.join(", ")})`, { cause }),
            );
            return;
          }
          reject(cause);
        },
      );
    });

    const remaining = Math.max(0, deadline - Date.now());
    await settle(route, { quietMs, timeoutMs: remaining });
  };

  return {
    pending,
    settle,
    run,
    stop(): void {
      onChange = undefined;
      source.off("request", onRequest);
      source.off("requestfinished", onDone);
      source.off("requestfailed", onDone);
    },
  };
}
