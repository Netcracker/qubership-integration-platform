import http, { type IncomingHttpHeaders } from "node:http";
import { gunzipSync } from "node:zlib";
import { expect, test } from "../../support/fixtures.js";
import { readCorpusState, seedChain } from "../../support/corpus.js";
import { coversBehavior } from "../../registry/covers.js";

interface RawResponse {
  status: number;
  headers: IncomingHttpHeaders;
  body: Buffer;
}

function postRaw(url: string, mode: string): Promise<RawResponse> {
  const target = new URL(url);
  const body = Buffer.from("request café", "latin1");
  return new Promise((resolve, reject) => {
    const request = http.request(target, {
      method: "POST",
      headers: {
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

function assertUtf8Bytes(body: Buffer): string {
  const text = body.toString("utf8");
  expect(Buffer.from(text, "utf8")).toEqual(body);
  return text;
}

test.describe("HTTP response serialization", { tag: ["@engine"] }, () => {
  test("declares charsets for plain, chunked and gzip responses", async ({ env }) => {
    coversBehavior("http-trigger", "response-serialization");
    const chain = seedChain(readCorpusState(), "http-response-serialization");
    const url = env.chainUrl(chain.contextPath);

    const plain = await postRaw(url, "plain");
    expect(plain.status).toBe(200);
    expect(plain.headers["content-type"]).toMatch(/^application\/json;\s*charset=UTF-8$/i);
    expect(plain.headers["content-encoding"]).toBeUndefined();
    expect(JSON.parse(assertUtf8Bytes(plain.body))).toEqual({ message: "café" });

    const chunked = await postRaw(url, "chunked");
    expect(chunked.status).toBe(200);
    expect(chunked.headers["transfer-encoding"]).toBe("chunked");
    expect(JSON.parse(assertUtf8Bytes(chunked.body))).toEqual({ message: "café" });
    expect(chunked.body).toEqual(plain.body);

    const gzip = await postRaw(url, "gzip");
    expect(gzip.status).toBe(200);
    expect(gzip.headers["content-type"]).toMatch(/^application\/json;\s*charset=UTF-8$/i);
    expect(gzip.headers["content-encoding"]).toBe("gzip");
    const decompressed = gunzipSync(gzip.body);
    expect(decompressed).toEqual(plain.body);
    expect(JSON.parse(assertUtf8Bytes(decompressed))).toEqual({ message: "café" });

    const explicit = await postRaw(url, "explicit");
    expect(explicit.status).toBe(200);
    expect(explicit.headers["content-type"]).toMatch(/^text\/plain;\s*charset=ISO-8859-1$/i);
    expect(JSON.parse(explicit.body.toString("latin1"))).toEqual({ message: "café" });

    const explicitGzip = await postRaw(url, "explicit-gzip");
    expect(explicitGzip.status).toBe(200);
    expect(explicitGzip.headers["content-type"]).toMatch(/^text\/plain;\s*charset=ISO-8859-1$/i);
    expect(explicitGzip.headers["content-encoding"]).toBe("gzip");
    expect(JSON.parse(gunzipSync(explicitGzip.body).toString("latin1"))).toEqual({ message: "café" });

    const chars = await postRaw(url, "chars");
    expect(chars.status).toBe(200);
    expect(chars.headers["content-type"]).toMatch(/^text\/plain;\s*charset=UTF-8$/i);
    expect(chars.body).toEqual(Buffer.from("café", "utf8"));
  });
});
