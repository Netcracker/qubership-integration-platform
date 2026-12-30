import fs from "node:fs";
import { mock } from "node:test";
import { expect, request as api, type APIRequestContext, type TestInfo } from "@playwright/test";
import amqp from "amqplib";
import { Kafka } from "kafkajs";
import { connection } from "../../portable/connection.js";
import { Catalog } from "../../support/catalog.js";
import { deleteKafkaGroups } from "../../support/brokers.js";
import { withBrokerTrigger } from "../../support/external-brokers.js";
import { EXAMPLE_RUN_TOKEN as run } from "../../support/run.js";
import { deployTestChain } from "../../support/test-deployment.js";
import { entryNames } from "../../support/zip.js";
import { platformTest as test } from "./platform-test.js";

const domain = "test-micro";
const target = { domain, domainType: "MICRO", temporary: true } as const;

function setup(request: APIRequestContext, info: TestInfo, temporary = true) {
  const stateDir = info.outputPath("owned");
  process.env.QIP_E2E_EXTERNAL = JSON.stringify({
    run, stateDir, deployment: { ...target, temporary },
    services: { "sessions-management": "http://sessions.invalid" },
    brokers: {
      rabbitmq: { host: "amqp://broker.invalid", engine: "broker:5672", username: "test", password: "test" },
      kafka: { host: "broker.invalid:9092", engine: "broker:9092" },
    },
  });
  const catalog = new Catalog(request, "http://catalog.invalid");
  const domains = new Set(temporary ? [] : [domain]);
  const removals: string[] = [];
  const row = { id: "deployment", snapshotId: "snapshot", domain, domainType: "MICRO" };
  let active = false;
  Object.assign(catalog, {
    listDomains: async () => [...domains].map((name) => ({ name, type: "MICRO" })),
    deploy: async () => { domains.add(domain); active = true; return row; },
    listDeployments: async () => active ? [row] : [],
    undeploy: async (id: string, deployment: string) => { removals.push(id + "/" + deployment); active = false; },
    deleteCustomResource: async (name: string) => { removals.push(name); domains.delete(name); active = false; },
  });
  return { catalog, stateDir, domains, removals, row };
}

function brokerCatalog(s: ReturnType<typeof setup>) {
  const noop = async () => {};
  const sessions: string[] = [];
  mock.method(api, "newContext", async () => ({
    dispose: noop,
    delete: async (_url: string, options: { params: { chainIds: string } }) => {
      sessions.push(options.params.chainIds);
      return { ok: () => true };
    },
  }));
  let id = "";
  const deleted: string[] = [];
  Object.assign(s.catalog, {
    importChains: async (archive: Buffer) => {
      id = (await entryNames(archive))[0].split("/")[1];
      return { ok: () => true, status: () => 200, json: async () => ({ chains: [{ id }] }) };
    },
    moveChain: noop, saveLoggingProperties: noop, deleteLoggingProperties: noop,
    createSnapshot: async () => ({ id: "snapshot" }),
    runtimeDeployments: async () => s.removals.length ? {} : { [id]: [{ status: "DEPLOYED" }] },
    raw: async () => ({ status: () => 200, ok: () => true }),
    deleteChain: async (chain: string) => deleted.push(chain),
  });
  return { sessions, deleted, get id() { return id; } };
}

function busyKafkaGroup() {
  const now = Date.now;
  let elapsed = 0;
  mock.method(Date, "now", () => now() + elapsed);
  let topics: string[] = [];
  let groupId = "classic";
  const attempts: string[][] = [];
  mock.method(Kafka.prototype, "admin", () => ({
    connect: async () => {},
    disconnect: async () => {},
    createTopics: async (input: { topics: { topic: string }[] }) => {
      topics = input.topics.map(({ topic }) => topic);
    },
    listTopics: async () => topics,
    deleteTopics: async () => { topics = []; },
    describeGroups: async ([id]: string[]) => {
      groupId = id;
      return { groups: [{ groupId, state: "Stable", members: [{}] }] };
    },
    listGroups: async () => ({ groups: [{ groupId }, { groupId: "another-run" }] }),
    deleteGroups: async (ids: string[]) => {
      attempts.push(ids);
      if (!elapsed) {
        elapsed = 60_000;
        throw new Error("The group still has a member");
      }
    },
  }));
  return { attempts };
}

test.describe("micro deployment", () => {
  test.afterEach(() => mock.restoreAll());

  for (const name of ["1trial", "Trial", "a.b", "a_b", "a-", "a".repeat(64)]) {
    test(`rejects the temporary domain name ${name}`, () => {
      const endpoint = { url: "http://service.invalid" };
      expect(() => connection({ catalog: endpoint, engine: endpoint, sessions: endpoint,
        deployment: { ...target, domain: name } })).toThrow(/deployment.domain/);
    });
  }

  for (const field of ["domain", "snapshotId"]) {
    test(`rejects recovery with a different ${field}`, async ({ request }, info) => {
      const s = setup(request, info);
      Object.assign(s.catalog, {
        deploy: async () => { throw new Error("socket hang up"); },
        listDeployments: async () => [{ ...s.row, [field]: "other" }],
      });
      await expect(deployTestChain(s.catalog, "chain", "snapshot", target, 0, run)).rejects.toThrow(/unconfirmed/);
      expect(s.removals).toEqual([]);
      expect(fs.readdirSync(s.stateDir)).toHaveLength(1);
    });
  }

  for (const status of [502, 504]) {
    test(`waits for a late deployment after HTTP ${status}`, async ({ request }, info) => {
      const s = setup(request, info);
      let posts = 0;
      let reads = 0;
      mock.method(request, "fetch", async () => {
        posts++;
        return { ok: () => false, status: () => status, text: async () => "gateway error" };
      });
      Object.assign(s.catalog, {
        deploy: Catalog.prototype.deploy,
        listDeployments: async () => ++reads === 2 ? [s.row] : [],
      });
      const remove = await deployTestChain(s.catalog, "chain", "snapshot", target, 5_000, run);
      await remove(async () => {});
      expect(posts).toBe(1);
      expect(s.removals).toEqual([domain]);
      expect(fs.readdirSync(s.stateDir)).toEqual([]);
    });
  }

  test("waits for the Kafka group to empty after undeploy", async ({ request }, info) => {
    const s = setup(request, info);
    brokerCatalog(s);
    const { attempts } = busyKafkaGroup();
    let group = "";
    await withBrokerTrigger("kafka", s.catalog, "folder", run, async (chain) => {
      group = String(chain.broker.groupId);
    });
    expect(attempts).toEqual([[group], [group]]);
    expect(fs.readdirSync(s.stateDir)).toEqual([]);
  });

  test("keeps the classic Kafka cleanup limit at 15 seconds", async () => {
    const { attempts } = busyKafkaGroup();
    await expect(deleteKafkaGroups((id) => id === "classic", false)).rejects.toThrow(/within 15000 ms/);
    expect(attempts).toEqual([["classic"]]);
  });

  for (const mode of ["temporary", "borrowed"]) {
    test(`removes a broker trigger from a ${mode} domain`, async ({ request }, info) => {
      const s = setup(request, info, mode === "temporary");
      const noop = async () => {};
      mock.method(amqp, "connect", async () => ({
        close: noop,
        createChannel: async () => ({
          on() {}, assertExchange: noop, assertQueue: noop, bindQueue: noop, checkQueue: noop,
          deleteQueue: noop, deleteExchange: noop, close: noop,
        }),
      }));
      const broker = brokerCatalog(s);
      await withBrokerTrigger("rabbitmq", s.catalog, "folder", run, async (chain) => {
        expect(chain.id).toBe(broker.id);
        expect(await s.catalog.listDeployments(chain.id)).toEqual([s.row]);
      });
      expect(s.removals).toEqual([mode === "temporary" ? domain : broker.id + "/deployment"]);
      expect(s.domains.has(domain)).toBe(mode === "borrowed");
      expect(broker.deleted).toEqual([broker.id]);
      expect(broker.sessions).toEqual([broker.id]);
      expect(fs.readdirSync(s.stateDir)).toEqual([]);
    });
  }
});
