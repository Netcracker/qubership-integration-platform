import http, { type IncomingHttpHeaders } from "node:http";
import https from "node:https";
import { gunzipSync } from "node:zlib";
import { platformHeaders } from "../../env/platform-http.js";
import { expect, test } from "../../support/fixtures.js";
import { readCorpusState, seedChain } from "../../support/corpus.js";
import { coversBehavior } from "../../registry/covers.js";

interface RawResponse {
  status: number;
  headers: IncomingHttpHeaders;
  body: Buffer;
}

async function postRaw(url: string, mode: string): Promise<RawResponse> {
  const target = new URL(url);
  const transport = target.protocol === "https:" ? https : http;
  const headers = await platformHeaders(target);
  const body = Buffer.from("request café", "latin1");
  return new Promise((resolve, reject) => {
    const request = transport.request(target, {
      method: "POST",
      headers: {
        ...headers,
        "Content-Type": "text/plain; charset=ISO-8859-1",
        "Content-Length": body.length,
        "e2e-response-mode": mode,
      },
    }, (response) => {
      const chunks: Buffer[] = [];
      response.on("data", (chunk: Buffer) => chunks.push(chunk));
      response.on("end", () => resolve({
        status: response.statusCode ?? 0,
        headers: response.headers,
        body: Buffer.concat(chunks),
      }));
      response.on("error", reject);
    });
    request.on("error", reject);
    request.end(body);
  });
}

function decodeLegacyResponseText(body: Buffer): string {
  try {
    return new TextDecoder("utf-8", { fatal: true }).decode(body);
  } catch {
    return body.toString("latin1");
  }
}

function parseJsonBody(body: Buffer): unknown {
  return JSON.parse(decodeLegacyResponseText(body));
}

test.describe("HTTP response serialization", { tag: ["@engine"] }, () => {
  test("preserves plain, chunked and gzip response serialization", async ({ env }) => {
    coversBehavior("http-trigger", "response-serialization");
    const chain = seedChain(readCorpusState(), "http-response-serialization");
    const url = env.chainUrl(chain.contextPath);

    const plain = await postRaw(url, "plain");
    expect(plain.status).toBe(200);
    expect(plain.headers["content-type"]).toMatch(/^text\/plain;\s*charset=ISO-8859-1$/i);
    expect(plain.headers["content-encoding"]).toBeUndefined();
    expect(parseJsonBody(plain.body)).toEqual({ message: "café" });

    const chunked = await postRaw(url, "chunked");
    expect(chunked.status).toBe(200);
    expect(chunked.headers["content-type"]).toMatch(/^text\/plain;\s*charset=ISO-8859-1$/i);
    expect(chunked.headers["transfer-encoding"]).toBe("chunked");
    expect(parseJsonBody(chunked.body)).toEqual({ message: "café" });
    expect(chunked.body).toEqual(plain.body);

    const gzip = await postRaw(url, "gzip");
    expect(gzip.status).toBe(200);
    expect(gzip.headers["content-type"]).toMatch(/^text\/plain;\s*charset=ISO-8859-1$/i);
    expect(gzip.headers["content-encoding"]).toBe("gzip");
    const decompressed = gunzipSync(gzip.body);
    expect(parseJsonBody(decompressed)).toEqual({ message: "café" });

    const explicit = await postRaw(url, "explicit");
    expect(explicit.status).toBe(200);
    expect(explicit.headers["content-type"]).toMatch(/^text\/plain;\s*charset=ISO-8859-1$/i);
    expect(parseJsonBody(explicit.body)).toEqual({ message: "café" });

    const explicitGzip = await postRaw(url, "explicit-gzip");
    expect(explicitGzip.status).toBe(200);
    expect(explicitGzip.headers["content-type"]).toMatch(/^text\/plain;\s*charset=ISO-8859-1$/i);
    expect(explicitGzip.headers["content-encoding"]).toBe("gzip");
    expect(parseJsonBody(gunzipSync(explicitGzip.body))).toEqual({ message: "café" });

    const chars = await postRaw(url, "chars");
    expect(chars.status).toBe(200);
    expect(chars.headers["content-type"]).toMatch(/^text\/plain;\s*charset=ISO-8859-1$/i);
  });

  test("writes a character-array response body", {
    tag: ["@engine", "@classic-only"],
    annotation: {
      type: "classic-only",
      description: "The micro response path returns an empty body for a char[] result, so this assertion covers the classic serializer change.",
    },
  }, async ({ env }) => {
    coversBehavior("http-trigger", "response-serialization");
    const chain = seedChain(readCorpusState(), "http-response-serialization");
    const chars = await postRaw(env.chainUrl(chain.contextPath), "chars");

    expect(chars.status).toBe(200);
    expect(chars.headers["content-type"]).toMatch(/^text\/plain;\s*charset=ISO-8859-1$/i);
    expect(decodeLegacyResponseText(chars.body)).toBe("café");
  });
});
