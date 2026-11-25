/**
 * `kafka-trigger-2` and `kafka-sender-2`, against `fixtures/brokers/kafka-*`.
 *
 * Correlation is per call: the producing
 * side sets a per-call `external-session-cip-id` **Kafka header**, and `SessionsService.java:91`
 * reads it off `exchange.getMessage().getHeader(...)` the same way it reads an HTTP one —
 * `KafkaHeaderStringDeserializer` is what makes a Kafka record header arrive as a plain string Camel
 * header. So a trigger case never calls the chain itself; it publishes with `kafkajs` and finds the
 * session the same way an HTTP case would.
 *
 * A sender case is the mirror image: an ordinary HTTP call drives the chain (correlated the usual
 * way, through `sessions.byExternalId`), and a `kafkajs` consumer reads the topic to prove a real
 * message landed with the payload the call carried — the session trace alone only proves the
 * `kafka-sender-2` step ran, not that anything reached the broker.
 *
 * `propagateContext` is read off the record's headers: the engine strips the caller's `X-Request-Id`
 * from the exchange when the exchange starts, and only `contextPropagationProcessor` writes it back
 * before the send. The record carries `X-Channel-Request-Id` when the engine is configured to
 * propagate it and the sender enables propagation.
 *
 * Shown failing: before #1368 the broker received the caller's channel request id even with
 * optional propagation off, with both values of `propagateContext`.
 */
import { test, expect } from "../../support/fixtures.js";
import { BROKERS_FIXTURE_DIR, BROKERS_LOGGING, brokerChain, deleteKafkaTopics, ensureKafkaTopics, readBrokersCorpusState, waitForKafkaConsumers } from "../../support/brokers.js";
import { consumeMatchingKafka, publishKafka as publish, consumeOneKafka as consumeOne } from "../../support/broker-clients.js";
import { callToken, tokenized } from "../../support/run.js";
import { CALLER_REQUEST_ID, CHANNEL_REQUEST_ID_HEADER, callChain, elementNames, failedElements, HTTP_TRIGGER_STEPS, REQUEST_ID_HEADER } from "../../support/sessions.js";
import { expectBrokerTrigger } from "../../support/broker-trigger.js";
import { covers, coversBehavior } from "../../registry/covers.js";
import { readUntil } from "../../support/poll.js";
import { withOwnFixture } from "../../support/spec-owned.js";

/** The duplicate-delivery window starts after all expected records have arrived. */
const KAFKA_DUPLICATE_WINDOW = 10_000;

/** What `readUntil` gets for the offset-moved case's settle window, instead of a bare literal. */
const OFFSET_SETTLE_TIMEOUT = 10_000;

test.describe("kafka", { tag: ["@engine", "@sessions", "@kafka"] }, () => {
  test.describe("kafka-trigger-2", () => {
    test("a message with the correlation header records a session", async ({ sessions }) => {
      covers("kafka-trigger-2");
      covers("kafka-trigger-2", "connectionSourceType", "manual");
      covers("kafka-trigger-2", "securityProtocol", "PLAINTEXT");
      covers("kafka-trigger-2", "autoOffsetReset", "latest");
      covers("kafka-trigger-2", "keyDeserializer", "org.apache.kafka.common.serialization.StringDeserializer");
      covers("kafka-trigger-2", "valueDeserializer", "org.apache.kafka.common.serialization.StringDeserializer");

      await expectBrokerTrigger("kafka", brokerChain(readBrokersCorpusState(), "kafka-trigger-basic"), sessions);
    });

    test("a failed message does not stall the next one", async ({ sessions }) => {
      const corpus = readBrokersCorpusState();
      const chain = brokerChain(corpus, "kafka-trigger-fail");
      const topic = chain.broker.topics as string;
      const firstToken = callToken("kafka-fail-1");
      const secondToken = callToken("kafka-fail-2");

      const before = await sessions.idsOf(chain.id);
      await publish(topic, firstToken, JSON.stringify({ ping: "fail-1" }));
      const first = await sessions.byExternalId(firstToken, { elements: 2 });
      expect(first.chainId).toBe(chain.id);
      // The http-sender step fails on a host that can never resolve: this is the contract, not the
      // assertion this case exists to make.
      expect(failedElements(first).map((each) => each.elementName)).toEqual(["HTTP Sender"]);

      await publish(topic, secondToken, JSON.stringify({ ping: "fail-2" }));
      // The contract this case pins: the consumer commits past a failed record and reads the next one
      // rather than re-reading the first forever. A second session appearing at all is the proof — if
      // the offset had not moved, this message would never be picked up.
      const second = await sessions.byExternalId(secondToken, { elements: 2 });
      expect(second.chainId).toBe(chain.id);
      expect(second.id).not.toBe(first.id);

      // The other half of the case: the offset moved *past* the failed
      // record rather than merely tolerating the next one, so the first message is never re-read.
      // `readUntil` spends the full window rather than exiting on the first (always true) reading, and
      // the settled set is checked against exactly the two sessions already found — a third one for
      // this chain would be `first` reprocessed.
      const settled = await readUntil(
        () => sessions.idsOf(chain.id),
        (ids) => [...ids].filter((id) => !before.has(id)).length > 2,
        OFFSET_SETTLE_TIMEOUT,
        1_000,
      );
      const fresh = [...settled].filter((id) => !before.has(id));
      expect(fresh.sort()).toEqual([first.id, second.id].sort());
    });

    test("legacy Kafka headers and sender keys remain supported", { tag: ["@classic-only"], annotation: { type: "classic-only", description: "the case deploys its own broker chains, and a deploy into the shared micro domain rolls its pod" } }, async ({ catalog, sessions, run }) => {
      const sourceTopic = tokenized(run, "kafka-legacy-header-source");
      const outputTopic = tokenized(run, "kafka-legacy-header-output");
      const cases = [
        {
          token: callToken("legacy-header-repeated"),
          inputKey: "input-key",
          userHeaderValues: ["first", "second"],
          senderMode: "legacy-only",
          senderKey: "legacy-output-key",
        },
        {
          token: callToken("legacy-header-null-key"),
          inputKey: undefined,
          userHeaderValues: undefined,
          senderMode: "both-same",
          senderKey: "paired-output-key",
        },
        {
          token: callToken("legacy-header-conflict"),
          inputKey: "input-conflict-key",
          userHeaderValues: undefined,
          senderMode: "both-conflict",
          senderKey: "legacy-wins-key",
          currentSenderKey: "current-loses-key",
        },
        {
          token: callToken("legacy-header-current-only"),
          inputKey: "input-current-key",
          userHeaderValues: undefined,
          senderMode: "current-only",
          senderKey: "current-only-key",
          currentSenderKey: "current-only-key",
        },
        {
          token: callToken("legacy-header-empty-key"),
          inputKey: "",
          userHeaderValues: undefined,
          senderMode: "legacy-only",
          senderKey: "",
        },
      ];
      await ensureKafkaTopics([sourceTopic, outputTopic]);
      try {
        await withOwnFixture(catalog, run, "kafka-legacy-header-callee.yaml", { dir: BROKERS_FIXTURE_DIR }, async () => {
          await withOwnFixture(catalog, run, "kafka-legacy-header-source.yaml", { dir: BROKERS_FIXTURE_DIR, logging: BROKERS_LOGGING }, async (sourceChain) => {
            await waitForKafkaConsumers([sourceTopic]);
            for (const entry of cases) {
              const payload = {
                token: entry.token,
                userHeaderName: "e2e-user-header",
                senderMode: entry.senderMode,
                senderKey: entry.senderKey,
                currentSenderKey: "currentSenderKey" in entry ? entry.currentSenderKey : undefined,
                marker: entry.token,
              };
              await publish(sourceTopic, entry.token, JSON.stringify(payload), {
                ...(entry.inputKey === undefined ? {} : { key: entry.inputKey }),
                ...(entry.userHeaderValues === undefined ? {} : { headers: { "e2e-user-header": entry.userHeaderValues } }),
              });
            }

            const recorded = await Promise.all(cases.map((entry) =>
              sessions.onlyOf(sourceChain.id, 2, (each) => each.externalSessionCipId === entry.token),
            ));
            for (const session of recorded) {
              expect(session.chainId).toBe(sourceChain.id);
              expect(failedElements(session)).toEqual([]);
            }

            const records = await consumeMatchingKafka(
              outputTopic,
              `${outputTopic}-e2e-consumer`,
              (record) => record.value !== null && cases.some((entry) => record.value!.includes(entry.token)),
              KAFKA_DUPLICATE_WINDOW,
            );
            const tokens = new Set(cases.map((entry) => entry.token));
            const matchingSessions = (await sessions.search({}, { chainId: sourceChain.id, count: 100 })).sessions
              .filter((session) => tokens.has(session.externalSessionCipId ?? ""));
            expect(matchingSessions, "sessions created for the three trigger messages").toHaveLength(cases.length);
            for (const entry of cases) {
              expect(matchingSessions.filter((session) => session.externalSessionCipId === entry.token), `sessions recorded for ${entry.token}`).toHaveLength(1);
            }
            expect(records, "records published for the three trigger messages").toHaveLength(cases.length);
            for (const entry of cases) {
              const matching = records.filter((record) => record.value?.includes(entry.token));
              expect(matching, `records published for ${entry.token}`).toHaveLength(1);
              expect(matching[0].key).toBe(entry.senderKey);
              const output = JSON.parse(matching[0].value!) as { marker: string; observed: { topic: string; key: string | null; userHeaders: string[] | null } };
              expect(output.marker).toBe(entry.token);
              expect(output.observed).toEqual({
                topic: sourceTopic,
                key: entry.inputKey ?? null,
                userHeaders: entry.userHeaderValues ?? null,
              });
            }
          });
        });
      } finally {
        await deleteKafkaTopics([sourceTopic, outputTopic]);
      }
    });
  });

  test.describe("kafka-sender-2", () => {
    test("an HTTP call puts the payload on the topic", async ({ request, env, sessions }) => {
      covers("kafka-sender-2");
      covers("kafka-sender-2", "connectionSourceType", "manual");
      covers("kafka-sender-2", "securityProtocol", "PLAINTEXT");
      covers("kafka-sender-2", "keySerializer", "org.apache.kafka.common.serialization.StringSerializer");
      covers("kafka-sender-2", "valueSerializer", "org.apache.kafka.common.serialization.StringSerializer");

      const corpus = readBrokersCorpusState();
      const chain = brokerChain(corpus, "kafka-sender-basic");
      const topic = chain.broker.topics as string;
      const body = { ping: "kafka-send", nonce: callToken("nonce") };

      const { token, response } = await callChain(request, env.chainUrl(chain.contextPath), { data: body });
      expect(response.status()).toBe(200);

      const session = await sessions.byExternalId(token, { elements: 3 });
      expect(session.chainId).toBe(chain.id);
      expect(elementNames(session)).toEqual(["HTTP Trigger", "Validate Request", "Kafka Sender"]);
      expect(failedElements(session)).toEqual([]);

      // Started only now, after the session lookup above already spent part of its own budget: the
      // topic retains what it holds and `consumeOne` subscribes `fromBeginning`, so a consumer that
      // starts this late still reads the message, and the wait gets the full window instead of one
      // `sessions.byExternalId` poll already ate into. The nonce skips a message an earlier run left.
      const message = await consumeOne(topic, `${topic}-consumer`, (value) => value?.includes(body.nonce) ?? false);
      expect(message, `no message arrived on ${topic} within the wait`).not.toBeNull();
      expect(JSON.parse(message!.value ?? "null")).toEqual(body);
    });

    for (const value of [true, false]) {
      const branch = `propagateContext=${value}`;
      test(`${branch} ${value ? "sends" : "drops"} the caller's request id`, async ({ request, env, sessions }) => {
        covers("kafka-sender-2", "propagateContext", value);
        if (value) coversBehavior("kafka-sender-2", "optional-channel-request-id");

        const chain = brokerChain(readBrokersCorpusState(), `kafka-sender-propagate-context-${value}`);
        const topic = chain.broker.topics as string;
        const propagatesChannelId = value && test.info().config.metadata.channelRequestIdPropagation === true;
        const channelRequestIds = propagatesChannelId ? [callToken("channel"), callToken("channel"), undefined] : [callToken("channel")];

        for (const channelRequestId of channelRequestIds) {
          await test.step(channelRequestId ?? "Missing channel request id", async () => {
            const body = { ping: "kafka-propagate-context", nonce: callToken("nonce") };
            const headers: Record<string, string> = { [REQUEST_ID_HEADER]: CALLER_REQUEST_ID };
            if (channelRequestId !== undefined) headers[CHANNEL_REQUEST_ID_HEADER] = channelRequestId;

            const { token, response } = await callChain(request, env.chainUrl(chain.contextPath), { data: body, headers });
            expect(response.status()).toBe(200);
            const session = await sessions.byExternalId(token, { elements: 3 });
            expect(elementNames(session)).toEqual([...HTTP_TRIGGER_STEPS, branch]);
            expect(failedElements(session)).toEqual([]);

            const message = await consumeOne(topic, `${topic}-consumer`, (each) => each?.includes(body.nonce) ?? false);
            expect(message, `no message arrived on ${topic} within the wait`).not.toBeNull();
            expect(message!.headers[REQUEST_ID_HEADER]).toBe(value ? CALLER_REQUEST_ID : undefined);
            const channelHeaders = Object.entries(message!.headers)
              .filter(([name]) => name.toLowerCase() === CHANNEL_REQUEST_ID_HEADER.toLowerCase())
              .map(([, headerValue]) => headerValue);
            expect(channelHeaders).toEqual(propagatesChannelId ? [channelRequestId ?? "-"] : []);
          });
        }
      });
    }
  });
});
