import { SpecificationTypeDetector } from "./SpecificationTypeDetector";
import { ApiSpecificationType } from "../api-services/importApiTypes";

describe("SpecificationTypeDetector", () => {
  describe("parse", () => {
    it("parses JSON", () => {
      expect(SpecificationTypeDetector.parse('{"a":1}')).toEqual({ a: 1 });
    });
    it("falls back to YAML", () => {
      expect(SpecificationTypeDetector.parse("a: 1")).toEqual({ a: 1 });
    });
    it("returns null on invalid content", () => {
      expect(SpecificationTypeDetector.parse(":\n  - [")).toBeNull();
    });
  });

  describe("type recognition", () => {
    it("recognizes OpenAPI and Swagger", () => {
      expect(
        SpecificationTypeDetector.isOpenApiOrSwagger({ openapi: "3.1.0" }),
      ).toBe(true);
      expect(
        SpecificationTypeDetector.isOpenApiOrSwagger({ swagger: "2.0" }),
      ).toBe(true);
      expect(SpecificationTypeDetector.isOpenApiOrSwagger({})).toBe(false);
    });

    it("recognizes AsyncAPI", () => {
      expect(SpecificationTypeDetector.isAsyncApi({ asyncapi: "3.0.0" })).toBe(
        true,
      );
      expect(SpecificationTypeDetector.isAsyncApi({ asyncapi: 3 })).toBe(false);
    });

    it("detectStructuredType prioritizes AsyncAPI, then HTTP, else null", () => {
      expect(
        SpecificationTypeDetector.detectStructuredType({ asyncapi: "3.0.0" }),
      ).toBe(ApiSpecificationType.ASYNC);
      expect(
        SpecificationTypeDetector.detectStructuredType({ openapi: "3.0.0" }),
      ).toBe(ApiSpecificationType.HTTP);
      expect(SpecificationTypeDetector.detectStructuredType({})).toBeNull();
    });
  });

  it.each(["operation", "reply"])("rejects a mixed AsyncAPI transport through a reusable %s channel", (kind) => {
    const channel = { $ref: "#/channels/partner" };
    const orders = { $ref: "#/channels/orders" };
    const spec = {
      asyncapi: "3.0.0",
      servers: { ordersKafka: { protocol: "kafka" } },
      components: {
        channels: { partner: { servers: [{ $ref: "#/components/servers/partnerAmqp" }] } },
        servers: { partnerAmqp: { protocol: "amqp" } },
      },
      channels: {
        orders: { servers: [{ $ref: "#/servers/ordersKafka" }] },
        partner: { $ref: "#/components/channels/partner" },
      },
      operations: kind === "reply"
        ? { send: { action: "send", channel: orders, reply: { channel } } }
        : { send: { action: "send", channel: orders }, receive: { action: "receive", channel } },
    };

    expect(() => SpecificationTypeDetector.extractAsyncProtocolName(spec, undefined, "orders.yaml"))
      .toThrow(/AsyncAPI file "orders\.yaml".*"ordersKafka" \(KAFKA\).*"\/components\/servers\/partnerAmqp" \(AMQP\)/);
  });

  it.each(["%", "%xy"])("reports the channel reference location for a malformed server escape %s", (escape) => {
    const spec = {
      asyncapi: "3.0.0",
      servers: { kafka: { protocol: "kafka" } },
      channels: { orders: { servers: [{ $ref: "#/servers/kafka" + escape }] } },
      operations: { send: { action: "send", channel: { $ref: "#/channels/orders" } } },
    };

    expect(() => SpecificationTypeDetector.extractAsyncProtocolName(spec, undefined, "orders.json"))
      .toThrow('Invalid AsyncAPI reference at "/channels/orders/servers/0/$ref" in "orders.json"');
  });

  describe("extractSpecVersion", () => {
    it("reads info.version for a recognized spec", () => {
      expect(
        SpecificationTypeDetector.extractSpecVersion({
          openapi: "3.0.0",
          info: { version: "2.5.0" },
        }),
      ).toBe("2.5.0");
    });
    it("falls back when no spec marker or version", () => {
      expect(SpecificationTypeDetector.extractSpecVersion({})).toBe("1.0.0");
      expect(
        SpecificationTypeDetector.extractSpecVersion({ openapi: "3.0.0" }),
      ).toBe("1.0.0");
      expect(
        SpecificationTypeDetector.extractSpecVersion(
          { openapi: "3.0.0", info: { version: "   " } },
          "2.0.0",
        ),
      ).toBe("2.0.0");
    });
  });

  describe("async protocol", () => {
    it("uses the protocol hint when a declared server matches", () => {
      expect(
        SpecificationTypeDetector.extractAsyncProtocolName({
          info: { "x-protocol": "kafka" },
          servers: { other: { protocol: "amqp" }, selected: { protocol: "kafka" } },
        }),
      ).toBe("kafka");
    });
    it("selects the protocol from the server referenced by active AsyncAPI 3.0 channels", () => {
      const makeV3 = (
        servers: Record<string, { protocol: string }>,
        amqpServerKey: string,
      ) => ({
        asyncapi: "3.0.0",
        servers,
        channels: {
          orders: {
            address: "orders.queue",
            servers: [{ $ref: `#/servers/${amqpServerKey}` }],
          },
        },
        operations: {
          sendOrder: {
            action: "send",
            channel: { $ref: "#/channels/orders" },
          },
        },
      });

      expect(
        SpecificationTypeDetector.extractAsyncProtocolName(
          makeV3({ unusedKafka: { protocol: "kafka" }, main: { protocol: "amqp" } }, "main"),
        ),
      ).toBe("amqp");
      expect(
        SpecificationTypeDetector.extractAsyncProtocolName(
          makeV3({ main: { protocol: "amqp" }, unusedKafka: { protocol: "kafka" } }, "main"),
        ),
      ).toBe("amqp");
      expect(
        SpecificationTypeDetector.extractAsyncProtocolName(
          makeV3({ unusedKafka: { protocol: "kafka" }, broker: { protocol: "amqp" } }, "broker"),
        ),
      ).toBe("amqp");
      expect(
        SpecificationTypeDetector.extractAsyncProtocolName(
          makeV3({ broker: { protocol: "amqp" }, unusedKafka: { protocol: "kafka" } }, "broker"),
        ),
      ).toBe("amqp");
    });

    it("selects the protocol from the server referenced by active AsyncAPI 2.x channels", () => {
      expect(
        SpecificationTypeDetector.extractAsyncProtocolName({
          asyncapi: "2.6.0",
          servers: {
            unusedKafka: { protocol: "kafka" },
            broker: { protocol: "amqp" },
          },
          channels: {
            "orders.queue": {
              servers: ["broker"],
              publish: { operationId: "sendOrder" },
            },
          },
        }),
      ).toBe("amqp");
    });

    it("rejects conflicting canonical transports across eligible channel servers", () => {
      expect(() =>
        SpecificationTypeDetector.extractAsyncProtocolName({
          asyncapi: "3.0.0",
          servers: {
            kafkaServer: { protocol: "kafka" },
            amqpServer: { protocol: "amqp" },
          },
          channels: {
            orders: {
              address: "orders",
            },
          },
          operations: {
            sendOrder: {
              action: "send",
              channel: { $ref: "#/channels/orders" },
            },
          },
        }),
      ).toThrow(/conflicting server protocols/i);

      expect(() =>
        SpecificationTypeDetector.extractAsyncProtocolName({
          asyncapi: "3.0.0",
          servers: {
            kafkaServer: { protocol: "kafka" },
            amqpServer: { protocol: "amqp" },
          },
          channels: {
            kafkaCh: { servers: [{ $ref: "#/servers/kafkaServer" }] },
            amqpCh: { servers: [{ $ref: "#/servers/amqpServer" }] },
          },
          operations: {
            sendKafka: { action: "send", channel: { $ref: "#/channels/kafkaCh" } },
            sendAmqp: { action: "send", channel: { $ref: "#/channels/amqpCh" } },
          },
        }),
      ).toThrow(/conflicting server protocols/i);
    });

    it("falls back to the first declared server when no channels constrain servers", () => {
      expect(
        SpecificationTypeDetector.extractAsyncProtocolName({
          servers: { only: { protocol: "kafka" } },
        }),
      ).toBe("kafka");
    });
    it("maps names to specification types", () => {
      expect(SpecificationTypeDetector.mapAsyncProtocolToType("kafka")).toBe(
        ApiSpecificationType.KAFKA,
      );
      expect(SpecificationTypeDetector.mapAsyncProtocolToType("kafka-streams")).toBe(
        ApiSpecificationType.KAFKA,
      );
      expect(SpecificationTypeDetector.mapAsyncProtocolToType("rabbit")).toBe(
        ApiSpecificationType.AMQP,
      );
      expect(SpecificationTypeDetector.mapAsyncProtocolToType("RabbitMQ")).toBe(
        ApiSpecificationType.AMQP,
      );
      expect(SpecificationTypeDetector.mapAsyncProtocolToType("unknown")).toBe(
        ApiSpecificationType.ASYNC,
      );
      expect(SpecificationTypeDetector.mapAsyncProtocolToType(undefined)).toBe(
        ApiSpecificationType.ASYNC,
      );
    });
    it("detectAsyncProtocol resolves end-to-end", () => {
      expect(
        SpecificationTypeDetector.detectAsyncProtocol({
          asyncapi: "2.6.0",
          servers: { s: { protocol: "amqp" } },
        }),
      ).toBe(ApiSpecificationType.AMQP);
    });

    it("resolves direct and chained $ref entries in AsyncAPI 3 root servers (F332)", () => {
      const spec = {
        asyncapi: "3.0.0",
        info: { title: "Orders", version: "1.0.0" },
        servers: {
          unusedKafka: { host: "kafka.example.test:9092", protocol: "kafka" },
          amqpRef: { $ref: "#/components/servers/amqpAlias" },
          cyclic: { $ref: "#/components/servers/cycleA" },
        },
        components: {
          servers: {
            amqpAlias: { $ref: "#/components/servers/amqpTarget" },
            amqpTarget: { host: "amqp.example.test:5672", protocol: "amqp" },
            cycleA: { $ref: "#/components/servers/cycleB" },
            cycleB: { $ref: "#/components/servers/cycleA" },
          },
        },
        channels: {
          orders: {
            address: "orders.created",
            servers: [{ $ref: "#/servers/amqpRef" }],
          },
        },
        operations: {
          sendOrder: {
            action: "send",
            channel: { $ref: "#/channels/orders" },
          },
        },
      };
      expect(SpecificationTypeDetector.detectAsyncProtocol(spec)).toBe(
        ApiSpecificationType.AMQP,
      );
      expect(SpecificationTypeDetector.extractEligibleAsyncServerKeys(spec)).toEqual([
        "amqpRef",
      ]);
    });

    it.each([
      [
        "amqp before amqps",
        {
          plain: { host: "amqp.example.test:5672", protocol: "amqp" },
          tls: { host: "amqps.example.test:5671", protocol: "amqps" },
        },
        ApiSpecificationType.AMQP,
      ],
      [
        "amqps before amqp",
        {
          tls: { host: "amqps.example.test:5671", protocol: "amqps" },
          plain: { host: "amqp.example.test:5672", protocol: "amqp" },
        },
        ApiSpecificationType.AMQP,
      ],
      [
        "only amqps",
        {
          tls: { host: "amqps.example.test:5671", protocol: "amqps" },
        },
        ApiSpecificationType.AMQP,
      ],
      [
        "kafka and kafka-secure",
        {
          tls: { host: "kafka.example.test:9093", protocol: "kafka-secure" },
          plain: { host: "kafka.example.test:9092", protocol: "kafka" },
        },
        ApiSpecificationType.KAFKA,
      ],
    ])("canonicalizes plain and TLS transports without conflict (%s) (F333)", (_label, servers, expected) => {
      const spec = {
        asyncapi: "3.0.0",
        info: { title: "Orders", version: "1.0.0" },
        servers,
        channels: {
          orders: {
            address: "orders.created",
            servers: Object.keys(servers).map((key) => ({ $ref: `#/servers/${key}` })),
          },
        },
        operations: {
          sendOrder: {
            action: "send",
            channel: { $ref: "#/channels/orders" },
          },
        },
      };
      expect(SpecificationTypeDetector.detectAsyncProtocol(spec)).toBe(expected);
    });
  });

  describe("GraphQL file extensions (F352)", () => {
    it.each([".graphql", ".graphqls", ".gql", ".GQL", ".GRAPHQL", ".GRAPHQLS"])(
      "detects %s as GRAPHQL case-insensitively",
      (ext) => {
        const normalized = SpecificationTypeDetector.fileExtension(`orders${ext}`);
        expect(SpecificationTypeDetector.detectByExtension(normalized)).toBe(
          ApiSpecificationType.GRAPHQL,
        );
      },
    );
  });
});
