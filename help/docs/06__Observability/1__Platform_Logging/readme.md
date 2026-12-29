# Logging

## Description

---

### Overview

During the operating, Cloud Integration Platform has a capability of producing logs in according to the settings. There are multiple types of logs and structures that are utilized for different purposes. In a global sense, logs are essential to track the system behavior and capture specific events in order to analyze them and promptly provide a fix if necessary. All details about each particular logging aspect are mentioned below under respective section.

![Logging Diagram](img/cip_logs.svg)

### Microservice Logs

This type of logs is being produced by Cloud Integration Platform in a **stdout** (standard output) manner, that means that produced logs shall be "captured" by some application or engine in order to collect them (e.g. **Graylog** via **Logging Agent**).

> ️ℹ️️ By default, Cloud Integration Platform has WARNING logging level for all microservices.

**Message format:**

`LOG_FORMAT` selects the microservice log format for the Engine, Micro-Engine, Runtime Catalog, and Sessions Management: `json` (default) or `text`.

The testing service uses `CIP_TESTING_LOG_FORMAT`. See [Configuration](#configuration) for service-specific settings.

Message consists from two different parts:

- *standardized part* with parameters specified in accordance to [Logging-Development guide]
- *custom part* with specific Cloud Integration Platform parameters, that described below

> ⚠️ CIP does not send any data to **business\_identifiers**.

**CIP Specific Parameters**

Following table contains list of CIP-specific parameters, that will be added **on top of** the standardized list.

| Param (text format)     | Param (JSON format)     | Availability                                           | Description                                                                                                                                                             |
|:------------------------|:------------------------|:-------------------------------------------------------|:------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| session\_id             | session\_id             | All types of calls                                     | Session id.                                                                                                                                                             |
| chain\_id               | chain\_id               | All types of calls                                     | Chain id, object id of the chain, available in chain list.                                                                                                              |
| x\_channel\_request\_id | x\_channel\_request\_id | When available                                         | Value of the `X-Channel-Request-Id` header from the request context, see [Technical Headers](../../07__Troubleshooting/1__Error_Reference/readme.md#technical-headers). |
| chain                   | chain                   | All types of calls                                     | Chain name.                                                                                                                                                             |
| chain\_element\_id      | chain\_element\_id      | All types of calls                                     | Object id of the element within the chain, that produced the message.                                                                                                   |
| chain\_element          | chain\_element          | All types of calls                                     | Chain element name.                                                                                                                                                     |
| session\_step\_id      | session\_step\_id      | JSON session step entries                              | Identifier of the session step.                                                                                                                                         |
| session\_parent\_step\_id | session\_parent\_step\_id | JSON session step entries                         | Identifier of the parent session step. It lets log consumers reconstruct the execution tree.                                                                            |
| session\_step\_name    | session\_step\_name    | JSON session step entries                              | Name of the chain element or step.                                                                                                                                      |
| session\_log\_details   | session\_log\_details   | JSON session detail entries                            | Selected detail mode: `SENDERS` or `FULL`.                                                                                                                              |
| log\_type               | log\_type               | Both engines, Runtime Catalog, and Sessions Management | `int` for chain sessions with `session_id` and `chain_id`, `audit` for Runtime Catalog audit records, and `-` otherwise, including deployment logs.                     |
| `url`                   | `url`                   | Outbound HTTP calls and HTTP Trigger responses         | Target URL for outbound calls. HTTP Trigger responses use the URL of the incoming request.                                                                              |
| responseCode            | response\_code          | Outbound HTTP calls and HTTP Trigger responses         | HTTP status code for a response, or `-` for an outbound request.                                                                                                        |
| responseTime            | response\_time          | Outbound HTTP calls and HTTP Trigger responses         | Response time in milliseconds, or `-` for an outbound request.                                                                                                          |
| direction               | direction               | Outbound HTTP calls and HTTP Trigger responses         | `request` for outbound requests and `response` for responses to inbound or outbound requests.                                                                           |

For existing log consumers, replace `element_id` with `session_step_id`, `parent_element_id` with `session_parent_step_id`, and `element_name` with `session_step_name`.

The incoming request entry for an HTTP Trigger omits `url`, `direction`, the response code, and the response time. A `direction=request` filter matches only outbound requests.

When **Session log details** is set to **Senders** or **Full** on the chain [Logging](../../01__Chains/5__Logging/readme.md) tab, the engine writes a session start entry and a session step entry after a step finishes. These entries are available only in JSON microservice logs.

#### Value Length and Padding

Where the limit applies, values longer than value of `LOG_FIELDS_MAX_SIZE` plus 3 characters are cut to the first `LOG_FIELDS_MAX_SIZE` characters, followed by `...`.

> ⚠️ Warnings
> - In `text` format, error messages, failed HTTP operations, and outbound service-call requests logged. with external service details bypass this limit.
> - In any log format, messages written by **Log Record** elements or custom scripts are not truncated.

Apart from these fields, the formats differ:

- `json` adds no padding and writes all other values in full.
- `text` pads each value to a fixed width and limits `thread`, `class`, and `method` to 15, 60, and 30 characters. The classic Engine also prints at most five stack frames of an exception.

#### JSON format

The following example contains every field emitted by the JSON session-step logger. Parameters that apply to inbound or outbound HTTP calls are not included.

Both engines write an absent value from the logging context, such as `tenant_id` or `session_id`, as `-`.

Two kinds of fields follow their own rules:

- In the Classic Engine, `session_parent_step_id` of a root session step is `null`.
- When a JSON entry includes `response_code` and `response_time`, both engines use `-` for either value if it is unavailable.

The example shows Classic Engine output.

**Session step entry:**
```json
{
  "time": "2026-10-15T09:41:36.528+0000",
  "level": "INFO",
  "message": "Session step finished with status COMPLETED_NORMALLY",
  "request_id": "f78bcac12c746f329dd2ed69f21795ed",
  "x_channel_request_id": "channel-123",
  "tenant_id": "e393a7a6-1920-4082-87d2-69179fd8e6f0",
  "thread": "0.0-8080-exec-9",
  "class": "org.qubership.integration.platform.engine.service.debugger.sessions.JsonSessionStepLogger",
  "traceId": "-",
  "spanId": "-",
  "originating_bi_id": "-",
  "business_identifiers": "-",
  "method": "logAfter",
  "log_type": "int",
  "session_id": "978ee143-8319-404d-a361-84a9b6d8701d",
  "chain_id": "3b0e487d-352f-4ed4-a0c2-8ff831be404d",
  "chain": "test-log-format",
  "chain_element_id": "76c818eb-f021-40bd-b0f8-430b77638239",
  "chain_element": "HTTP Sender",
  "domain": "default",
  "domain_type": "CLASSIC",
  "snapshot": "V1",
  "session_step_id": "9a52b9dd-2600-4f83-a829-40bb88970235",
  "session_parent_step_id": "5dbdd863-1d6e-47d5-9e0c-7b2990d57477",
  "session_step_name": "Send order",
  "session_log_details": "FULL",
  "exchange_properties": "{\"orderStatus\":{\"type\":\"java.lang.String\",\"value\":\"accepted\"}}",
  "exchange_headers": "{\"CamelHttpResponseCode\":\"200\",\"x-request-id\":\"f78bcac12c746f329dd2ed69f21795ed\"}",
  "exchange_body": "{\"orderId\":\"9001\",\"status\":\"accepted\"}"
}
```

#### Text (stdout) format

The samples below show the Classic Engine output, except the last one, which comes from Runtime Catalog.

Both engines use `-` for missing values in the logging context. When a text entry includes `responseCode` and `responseTime`, the same rule applies to those fields.

> ⚠️ If an HTTP Sender or Service Call fails with a non-Camel exception, the text entry includes `responseTime` and `direction` but omits `url` and `responseCode`.

**Message sample for successful REST inbound call:**

```text
[2026-08-17T10:11:07.129] [INFO ] [request_id=3f6d0b1c7a9e4d2f8b5a6c1e0d9f7a42] [x_channel_request_id=-] [tenant_id=cloud-common                        ] [thread=0.0-8080-exec-8] [class=o.q.i.platform.engine.service.debugger.logging.ChainLogger  ] [traceId=-               ] [spanId=-               ] [originating_bi_id=-                                   ] [business_identifiers=-                                   ] [method=info                          ] [log_type=int] [session_id=b702f2b9-58fa-4f24-8ccb-f7c9a59ad329] [chain_id=ff3ecdb8-1907-4435-8aa1-32061b341ecc] [chain=New Chain                     ] [chain_element_id=54b43763-8338-4a6a-80ea-2a60d3ae412c] [chain_element=HTTP Trigger   ] Get request from trigger. Headers: {CamelHttpUrl=http://localhost:8092/routes/test1, X-Request-Id=3f6d0b1c7a9e4d2f8b5a6c1e0d9f7a42}, body: <body not logged>, exchange properties: {}
```

**Message sample for successful REST inbound call (with exchange properties):**

```text
[2026-08-17T10:11:07.129] [INFO ] [request_id=3f6d0b1c7a9e4d2f8b5a6c1e0d9f7a42] [x_channel_request_id=-] [tenant_id=cloud-common                        ] [thread=0.0-8080-exec-8] [class=o.q.i.platform.engine.service.debugger.logging.ChainLogger  ] [traceId=-               ] [spanId=-               ] [originating_bi_id=-                                   ] [business_identifiers=-                                   ] [method=info                          ] [log_type=int] [session_id=b702f2b9-58fa-4f24-8ccb-f7c9a59ad329] [chain_id=ff3ecdb8-1907-4435-8aa1-32061b341ecc] [chain=New Chain                     ] [chain_element_id=54b43763-8338-4a6a-80ea-2a60d3ae412c] [chain_element=HTTP Trigger   ] Get request from trigger. Headers: {CamelHttpUrl=http://localhost:8092/routes/test1, X-Request-Id=3f6d0b1c7a9e4d2f8b5a6c1e0d9f7a42}, body: <body not logged>, exchange properties: {x-property-3={java.math.BigInteger, 10000}, x-property-1={java.lang.String, prop_value_1}, x-property-2={java.lang.String, prop_value_2}}
```

**Message sample for Service Call request (direction = request):**

```text
[2026-10-03T12:09:05.644] [INFO ] [request_id=d48034c009647366e83e6a75de64f256] [x_channel_request_id=-] [tenant_id=7379706c-ee6a-4487-a48a-03962958ea60] [thread=0.0-8080-exec-1] [class=o.q.i.platform.engine.service.debugger.logging.ChainLogger  ] [traceId=-               ] [spanId=-               ] [originating_bi_id=-                                   ] [business_identifiers=-                                   ] [method=info                          ] [log_type=int] [session_id=d9860fc9-8d90-4028-848b-decdbab6a08e] [chain_id=ff3ecdb8-1907-4435-8aa1-32061b341ecc] [chain=Test - Restart                ] [chain_element_id=2fe802bd-44bf-4a9f-924b-a3f994674656] [chain_element=Service Call   ] [url=qubership-integration-platform-variables-management:8080/authPolicy] [responseCode=-  ] [responseTime=-   ] [direction=request ] Send HTTP request. Headers: {x-envoy-internal=true, content-length=65, cor-id=7777, x-forwarded-proto=https, postman-token=2dfdff0f-292d-41bc-9fe0-6f15ab8020c2, CamelHttpCharacterEncoding=UTF-8, x-forwarded-port=443, CamelHttpServletRequest=SecurityContextHolderAwareRequestWrapper[ org.springframework.security.web.header.HeaderWriterFilter$HeaderWriterRequest@1501884a], accept=*/*, x-envoy-original-path=/cip-routes/check, authorization=Bearer eyJhb...Jvc
```

**Message sample for successful REST outbound call (direction = request):**

```text
[2026-08-17T10:11:07.130] [INFO ] [request_id=3f6d0b1c7a9e4d2f8b5a6c1e0d9f7a42] [x_channel_request_id=-] [tenant_id=cloud-common                        ] [thread=0.0-8080-exec-8] [class=o.q.i.platform.engine.service.debugger.logging.ChainLogger  ] [traceId=-               ] [spanId=-               ] [originating_bi_id=-                                   ] [business_identifiers=-                                   ] [method=info                          ] [log_type=int] [session_id=b702f2b9-58fa-4f24-8ccb-f7c9a59ad329] [chain_id=ff3ecdb8-1907-4435-8aa1-32061b341ecc] [chain=New Chain                     ] [chain_element_id=a28b854c-e172-40a1-a2c1-830160b8f3c3] [chain_element=HTTP Sender    ] [url=http://host.docker.internal:8080    ] [responseCode=-  ] [responseTime=-   ] [direction=request ] Send HTTP request. Headers: {X-Request-Id=3f6d0b1c7a9e4d2f8b5a6c1e0d9f7a42, postman-token=d3d8e262-5fab-494d-9c05-094f28639fa2}, body: <body not logged>, exchange properties: {}
```

**Message sample for successful REST outbound call (direction = response):**

```text
[2026-08-17T10:11:07.147] [INFO ] [request_id=3f6d0b1c7a9e4d2f8b5a6c1e0d9f7a42] [x_channel_request_id=-] [tenant_id=cloud-common                        ] [thread=0.0-8080-exec-8] [class=o.q.i.platform.engine.service.debugger.logging.ChainLogger  ] [traceId=-               ] [spanId=-               ] [originating_bi_id=-                                   ] [business_identifiers=-                                   ] [method=info                          ] [log_type=int] [session_id=b702f2b9-58fa-4f24-8ccb-f7c9a59ad329] [chain_id=ff3ecdb8-1907-4435-8aa1-32061b341ecc] [chain=New Chain                     ] [chain_element_id=a28b854c-e172-40a1-a2c1-830160b8f3c3] [chain_element=HTTP Sender    ] [url=http://host.docker.internal:8080    ] [responseCode=200] [responseTime=17  ] [direction=response] HTTP request completed. Headers: {CamelHttpResponseCode=200, Server=nginx/1.11.4, X-Request-Id=3f6d0b1c7a9e4d2f8b5a6c1e0d9f7a42, postman-token=d3d8e262-5fab-494d-9c05-094f28639fa2}, body: <body not logged>, exchange properties: {}
```

**Message sample for inbound Kafka message:**

Kafka headers use names such as `CamelKafkaKey`, `CamelKafkaTopic`, and `CamelKafkaHeaders`. By default, the Classic Engine and Micro-Engine also expose the legacy aliases `kafka.KEY`, `kafka.TOPIC`, and `kafka.HEADERS`. The samples show the current names and omit these aliases. See [Kafka Trigger](../../01__Chains/1__Graph/1__Elements_Library/6__Triggers/8__Kafka_Trigger/readme.md#message-headers) for the header rename and the legacy aliases.

```text
[2026-08-17T10:19:19.206] [INFO ] [request_id=9c1e5a07b3d84f6e8a2d4c7b10e6f593] [x_channel_request_id=-] [tenant_id=cloud-common                        ] [thread=Consumer[test1]] [class=o.q.i.platform.engine.service.debugger.logging.ChainLogger  ] [traceId=-               ] [spanId=-               ] [originating_bi_id=-                                   ] [business_identifiers=-                                   ] [method=info                          ] [log_type=int] [session_id=2b071fa0-c54f-423c-8b5f-efe39bbd5770] [chain_id=ff3ecdb8-1907-4435-8aa1-32061b341ecc] [chain=New Chain                     ] [chain_element_id=0d58aeb4-c32d-4b89-8c0a-6edbcbea16dd] [chain_element=Kafka Trigger  ] Get request from trigger. Headers: {CamelKafkaTimestamp=1660731557399, CamelMessageTimestamp=1660731557399, Tenant=cloud-common, CamelKafkaHeaders=RecordHeaders(headers = [], isReadOnly = false), X-Request-Id=9c1e5a07b3d84f6e8a2d4c7b10e6f593, CamelKafkaOffset=1, CamelKafkaTopic=test1, CamelKafkaKey=, CamelKafkaPartition=0}, body: <body not logged>, exchange properties: {}
```

**Message sample for outbound Kafka message:**

```text
[2026-08-17T10:19:19.207] [INFO ] [request_id=9c1e5a07b3d84f6e8a2d4c7b10e6f593] [x_channel_request_id=-] [tenant_id=cloud-common                        ] [thread=Consumer[test1]] [class=o.q.i.platform.engine.service.debugger.logging.ChainLogger  ] [traceId=-               ] [spanId=-               ] [originating_bi_id=-                                   ] [business_identifiers=-                                   ] [method=info                          ] [log_type=int] [session_id=2b071fa0-c54f-423c-8b5f-efe39bbd5770] [chain_id=ff3ecdb8-1907-4435-8aa1-32061b341ecc] [chain=New Chain                     ] [chain_element_id=f993945b-8158-4a88-92c5-5ca3beae967d] [chain_element=Kafka Sender   ] Send request to queue. Headers: {CamelKafkaTimestamp=1660731557399, CamelMessageTimestamp=1660731557399, Tenant=cloud-common, CamelKafkaHeaders=RecordHeaders(headers = [], isReadOnly = false), X-Request-Id=9c1e5a07b3d84f6e8a2d4c7b10e6f593, CamelKafkaOffset=1, CamelKafkaTopic=test1, CamelKafkaKey=, CamelKafkaPartition=0}, body: <body not logged>, exchange properties: {}
```

**Message sample for outbound Kafka message (message has been placed to the queue):**

```text
[2026-08-17T10:19:19.210] [INFO ] [request_id=9c1e5a07b3d84f6e8a2d4c7b10e6f593] [x_channel_request_id=-] [tenant_id=cloud-common                        ] [thread=Producer[test2]] [class=o.q.i.platform.engine.service.debugger.logging.ChainLogger  ] [traceId=-               ] [spanId=-               ] [originating_bi_id=-                                   ] [business_identifiers=-                                   ] [method=info                          ] [log_type=int] [session_id=2b071fa0-c54f-423c-8b5f-efe39bbd5770] [chain_id=ff3ecdb8-1907-4435-8aa1-32061b341ecc] [chain=New Chain                     ] [chain_element_id=f993945b-8158-4a88-92c5-5ca3beae967d] [chain_element=Kafka Sender   ] Sending message to queue completed. Headers: {CamelKafkaTimestamp=1660731557399, CamelMessageTimestamp=1660731557399, Tenant=cloud-common, CamelKafkaHeaders=RecordHeaders(headers = [], isReadOnly = false), X-Request-Id=9c1e5a07b3d84f6e8a2d4c7b10e6f593, CamelKafkaOffset=1, CamelKafkaTopic=test1, CamelKafkaKey=, CamelKafkaPartition=0, CamelKafkaRecordMeta=[test2-0@1]}, body: <body not logged>, exchange properties: {}
```

**Message sample for import instructions file upload:**

```text
[2026-10-16T09:36:26.725] [INFO ] [request_id=0173873bb8a872327b00e6c528118cbd] [tenant_id=-                                   ] [thread=0.0-8080-exec-7] [class=o.q.i.p.r.c.rest.v1.controller.ImportInstructionsController ] [traceId=-               ] [spanId=-               ] [originating_bi_id=-                                   ] [business_identifiers=-                                   ] [method=uploadImportInstructionsConfig] [error_code=-               ] [log_type=-  ] - Request to upload import instructions config from file common-variables.yaml
```

#### Circuit Breaker

Cloud Integration Platform also logs events from Circuit Breaker element (if it is used in the chain). Available events and message format:

- **Circuit Breaker registers a call:** "Circuit breaker recorded a successful call. Elapsed time: {} ms."
- **Circuit Breaker registers an error:** "Circuit breaker recorded an error: '{}'. Elapsed time: {} ms."
- **Circuit Breaker changes the status:** "Circuit breaker changed state from *%STATUS%* to *%STATUS%*."
- **Circuit Breaker resets:** "Circuit breaker reset"
- **Circuit Breaker registers ignored error:** "Circuit breaker recorded an error which has been ignored: '{}'. Elapsed time: {} ms."
- **Circuit Breaker rejects a call due to OPEN status:** "Circuit breaker recorded a call which was not permitted. Circuit breaker state is {}."
- **Circuit Breaker registers high failure rate:** "Circuit breaker exceeded failure rate threshold. Current failure rate: {}."
- **Circuit Breaker registers high failure rate (slow calls):** "Circuit breaker exceeded slow call rate threshold. Current slow call rate: {}."

> ⚠️ Circuit Breaker events will be logged if logging level is **INFO**. When **WARNING** logging level is selected, only the events of switching status to OPEN and the events of exceeding the failure rate or slow call rate threshold will be logged.

Please refer to the few samples below:

**Circuit Breaker changes status from CLOSED to OPEN (slow calls):**

```text
[2026-07-12T13:38:49.615] [INFO ] [request_id=f4a1c3d27b9e4086a5d1e7c2b3f09a64] [x_channel_request_id=-] [tenant_id=00000000-0000-0000-0000-000000000000] [thread=0.0-8080-exec-4] [class=o.q.i.platform.engine.camel.CustomResilienceReifier         ] [traceId=-               ] [spanId=-               ] [originating_bi_id=-                                   ] [business_identifiers=-                                   ] [method=mbda$configureEventPublisher$1] [log_type=int] [session_id=43bcfba5-d9ec-4280-9451-c7a03b851f08] [chain_id=0e5a49de-15c9-4284-859f-b1a377b29d98] [chain=CLOUDCRM-201213               ] [chain_element_id=518f43b1-088b-4f89-9ab6-94876f041583] [chain_element=Circuit Breaker Configuration] Circuit breaker recorded a successful call. Elapsed time: 2104 ms.
[2026-07-12T13:38:49.625] [WARN ] [request_id=f4a1c3d27b9e4086a5d1e7c2b3f09a64] [x_channel_request_id=-] [tenant_id=00000000-0000-0000-0000-000000000000] [thread=0.0-8080-exec-4] [class=o.q.i.platform.engine.camel.CustomResilienceReifier         ] [traceId=-               ] [spanId=-               ] [originating_bi_id=-                                   ] [business_identifiers=-                                   ] [method=mbda$configureEventPublisher$7] [log_type=int] [session_id=43bcfba5-d9ec-4280-9451-c7a03b851f08] [chain_id=0e5a49de-15c9-4284-859f-b1a377b29d98] [chain=CLOUDCRM-201213               ] [chain_element_id=518f43b1-088b-4f89-9ab6-94876f041583] [chain_element=Circuit Breaker Configuration] Circuit breaker exceeded slow call rate threshold. Current slow call rate: 100.0.
[2026-07-12T13:38:49.639] [WARN ] [request_id=f4a1c3d27b9e4086a5d1e7c2b3f09a64] [x_channel_request_id=-] [tenant_id=00000000-0000-0000-0000-000000000000] [thread=0.0-8080-exec-4] [class=o.q.i.platform.engine.camel.CustomResilienceReifier         ] [traceId=-               ] [spanId=-               ] [originating_bi_id=-                                   ] [business_identifiers=-                                   ] [method=mbda$configureEventPublisher$0] [log_type=int] [session_id=43bcfba5-d9ec-4280-9451-c7a03b851f08] [chain_id=0e5a49de-15c9-4284-859f-b1a377b29d98] [chain=CLOUDCRM-201213               ] [chain_element_id=518f43b1-088b-4f89-9ab6-94876f041583] [chain_element=Circuit Breaker Configuration] Circuit breaker changed state from CLOSED to OPEN.
```

**Circuit Breaker changes status from HALF-OPEN to OPEN:**

```text
[2026-07-12T13:41:41.502] [INFO ] [request_id=2b8e6d90c5a14f37b1d4a8e3f7c60d95] [x_channel_request_id=-] [tenant_id=00000000-0000-0000-0000-000000000000] [thread=0.0-8080-exec-7] [class=o.q.i.platform.engine.camel.CustomResilienceReifier         ] [traceId=-               ] [spanId=-               ] [originating_bi_id=-                                   ] [business_identifiers=-                                   ] [method=mbda$configureEventPublisher$0] [log_type=int] [session_id=44fa5d33-4f37-4e08-9e09-50e3774a5150] [chain_id=0e5a49de-15c9-4284-859f-b1a377b29d98] [chain=CLOUDCRM-201213               ] [chain_element_id=-                                   ] [chain_element=-              ] Circuit breaker changed state from OPEN to HALF_OPEN.
[2026-07-12T13:41:43.507] [INFO ] [request_id=2b8e6d90c5a14f37b1d4a8e3f7c60d95] [x_channel_request_id=-] [tenant_id=00000000-0000-0000-0000-000000000000] [thread=0.0-8080-exec-7] [class=o.q.i.platform.engine.camel.CustomResilienceReifier         ] [traceId=-               ] [spanId=-               ] [originating_bi_id=-                                   ] [business_identifiers=-                                   ] [method=mbda$configureEventPublisher$1] [log_type=int] [session_id=44fa5d33-4f37-4e08-9e09-50e3774a5150] [chain_id=0e5a49de-15c9-4284-859f-b1a377b29d98] [chain=CLOUDCRM-201213               ] [chain_element_id=518f43b1-088b-4f89-9ab6-94876f041583] [chain_element=Circuit Breaker Configuration] Circuit breaker recorded a successful call. Elapsed time: 2005 ms.
[2026-07-12T13:41:43.508] [WARN ] [request_id=2b8e6d90c5a14f37b1d4a8e3f7c60d95] [x_channel_request_id=-] [tenant_id=00000000-0000-0000-0000-000000000000] [thread=0.0-8080-exec-7] [class=o.q.i.platform.engine.camel.CustomResilienceReifier         ] [traceId=-               ] [spanId=-               ] [originating_bi_id=-                                   ] [business_identifiers=-                                   ] [method=mbda$configureEventPublisher$0] [log_type=int] [session_id=44fa5d33-4f37-4e08-9e09-50e3774a5150] [chain_id=0e5a49de-15c9-4284-859f-b1a377b29d98] [chain=CLOUDCRM-201213               ] [chain_element_id=518f43b1-088b-4f89-9ab6-94876f041583] [chain_element=Circuit Breaker Configuration] Circuit breaker changed state from HALF_OPEN to OPEN.
```

**Circuit Breaker instantly rejects calls due to OPEN status:**

```text
[2026-07-12T13:42:19.511] [INFO ] [request_id=9d3f7a1c4e2b4085a6c1d8f0b7e35a12] [x_channel_request_id=-] [tenant_id=00000000-0000-0000-0000-000000000000] [thread=0.0-8080-exec-6] [class=o.q.i.platform.engine.camel.CustomResilienceReifier         ] [traceId=-               ] [spanId=-               ] [originating_bi_id=-                                   ] [business_identifiers=-                                   ] [method=mbda$configureEventPublisher$5] [log_type=int] [session_id=a78c4c3a-ea96-4c11-93b0-b0f395a60e28] [chain_id=0e5a49de-15c9-4284-859f-b1a377b29d98] [chain=CLOUDCRM-201213               ] [chain_element_id=-                                   ] [chain_element=-              ] Circuit breaker recorded a call which was not permitted. Circuit breaker state is OPEN.
[2026-07-12T13:42:22.748] [INFO ] [request_id=c61b8e4f2a9d47035e8b1f6d0a7c9e43] [x_channel_request_id=-] [tenant_id=00000000-0000-0000-0000-000000000000] [thread=0.0-8080-exec-8] [class=o.q.i.platform.engine.camel.CustomResilienceReifier         ] [traceId=-               ] [spanId=-               ] [originating_bi_id=-                                   ] [business_identifiers=-                                   ] [method=mbda$configureEventPublisher$5] [log_type=int] [session_id=6991b7ec-a24f-4ef7-84ed-bfd8d65a0b95] [chain_id=0e5a49de-15c9-4284-859f-b1a377b29d98] [chain=CLOUDCRM-201213               ] [chain_element_id=-                                   ] [chain_element=-              ] Circuit breaker recorded a call which was not permitted. Circuit breaker state is OPEN.
[2026-07-12T13:42:23.587] [INFO ] [request_id=47e0a9d5b3c8416f92d7a1e6c4b80f35] [x_channel_request_id=-] [tenant_id=00000000-0000-0000-0000-000000000000] [thread=.0-8080-exec-10] [class=o.q.i.platform.engine.camel.CustomResilienceReifier         ] [traceId=-               ] [spanId=-               ] [originating_bi_id=-                                   ] [business_identifiers=-                                   ] [method=mbda$configureEventPublisher$5] [log_type=int] [session_id=7810e5bc-2b0f-4c0e-b4c1-03d0ee3f1b7b] [chain_id=0e5a49de-15c9-4284-859f-b1a377b29d98] [chain=CLOUDCRM-201213               ] [chain_element_id=-                                   ] [chain_element=-              ] Circuit breaker recorded a call which was not permitted. Circuit breaker state is OPEN.
```

#### Loop

Loop element produces error messages, when parameter "Maximum iteration count" is marked and maximum iteration reached. Next message is generated:

- **Maximum number of iterations reached**

Sample:

```text
[2026-01-16T15:56:14.688] [ERROR] [request_id=5c2e7d4a91b84f3ea6d0b7f1c3a85e29] [x_channel_request_id=-] [tenant_id=00000000-0000-0000-0000-000000000000] [thread=0.0-8080-exec-1] [class=o.apache.camel.processor.errorhandler.DefaultErrorHandler   ] [traceId=-               ] [spanId=-               ] [originating_bi_id=-                                   ] [business_identifiers=-                                   ] [method=log                           ] [log_type=int] [session_id=e1b6a7c4-92d3-4f58-8a0b-1d7c35f9a2e6] [chain_id=b4e7c1a9-3d52-4f86-9a0e-6c18d5f27b43] [chain=loop-chain                    ] [chain_element_id=-                                   ] [chain_element=-              ] Failed delivery for (MessageId: DD975E4F7957628-0000000000000002 on ExchangeId: DD975E4F7957628-0000000000000002). Exhausted after delivery attempt: 1 caught: org.qubership.integration.platform.engine.camel.exceptions.IterationLimitException: Maximum number of iterations reached

Message History (source location is disabled)
---------------------------------------------------------------------------------------------------------------------------------------
Source                                   ID                             Processor                                          Elapsed (ms)
                                         route1/route1                  from[servlet-custom:///loop?chunked=true&httpBindi            7
                                         route1/process5                ref:httpTriggerProcessor                                      1

Stacktrace
---------------------------------------------------------------------------------------------------------------------------------------
org.qubership.integration.platform.engine.camel.exceptions.IterationLimitException: Maximum number of iterations reached
	at java.base/jdk.internal.reflect.DirectConstructorHandleAccessor.newInstance(DirectConstructorHandleAccessor.java:62)
	at java.base/java.lang.reflect.Constructor.newInstanceWithCaller(Constructor.java:502)
	at java.base/java.lang.reflect.Constructor.newInstance(Constructor.java:486)
	at org.apache.camel.processor.ThrowExceptionProcessor.process(ThrowExceptionProcessor.java:66)
	at org.apache.camel.processor.errorhandler.RedeliveryErrorHandler$SimpleTask.handleFirst(RedeliveryErrorHandler.java:440)
```

#### Bulk Remove Snapshots

```text
[2026-10-26T09:45:22.920] [INFO ] [request_id=3c9d7e5a1b2f4a8c9e0d6f4b7a1c2e35] [tenant_id=-                                   ] [thread=0.0-8080-exec-2] [class=o.q.i.p.r.catalog.rest.v1.controller.MaintenanceController  ] [traceId=-               ] [spanId=-               ] [originating_bi_id=-                                   ] [business_identifiers=-                                   ] [method=pruneSnapshots                ] [error_code=-               ] [log_type=-  ] - Request to clear snapshots older than 3 day(s) by 1000 snapshots
[2026-10-26T09:45:23.362] [DEBUG] [request_id=3c9d7e5a1b2f4a8c9e0d6f4b7a1c2e35] [tenant_id=-                                   ] [thread=onPool-worker-1] [class=o.q.i.platform.runtime.catalog.service.SnapshotService      ] [traceId=-               ] [spanId=-               ] [originating_bi_id=-                                   ] [business_identifiers=-                                   ] [method=pruneSnapshots                ] [error_code=-               ] [log_type=-  ] - Snapshots chunk of 1000 removed, currently removed 1000

...

[2026-10-26T09:45:28.237] [DEBUG] [request_id=3c9d7e5a1b2f4a8c9e0d6f4b7a1c2e35] [tenant_id=-                                   ] [thread=onPool-worker-1] [class=o.q.i.platform.runtime.catalog.service.SnapshotService      ] [traceId=-               ] [spanId=-               ] [originating_bi_id=-                                   ] [business_identifiers=-                                   ] [method=pruneSnapshots                ] [error_code=-               ] [log_type=-  ] - Snapshots chunk of 732 removed, currently removed 12732
[2026-10-26T09:45:28.243] [INFO ] [request_id=3c9d7e5a1b2f4a8c9e0d6f4b7a1c2e35] [tenant_id=-                                   ] [thread=onPool-worker-1] [class=o.q.i.platform.runtime.catalog.service.SnapshotService      ] [traceId=-               ] [spanId=-               ] [originating_bi_id=-                                   ] [business_identifiers=-                                   ] [method=pruneSnapshots                ] [error_code=-               ] [log_type=-  ] - Snapshots removed successfully: 12732. Time elapsed: 5 seconds
```

#### Kafka and RabbitMQ

Cloud Integration Platform logs respective global messages when Deployment fails with Kafka or RabbitMQ related issues. The Classic Engine and the Micro-Engine word the topic, queue, and connection check messages differently, so these messages are listed per engine. The other messages are the same in both engines.

Kafka, both engines:

- **Kafka topic, specified in the element, is not found in MaaS:** "Failed to get classifier %*classifier*% from MaaS."
- **Unable to get proper response from MaaS:** "Failed to resolve MaaS parameters: servers for protocol %*protocol*% not found"

Kafka, Classic Engine:

- **Kafka topic, specified in the element for a manual connection, is not found:** "Kafka topics (%*topics*%) not found, check if this topics exists in kafka"
- **Kafka authorization issue:** "Kafka predeploy check is failed with AuthorizationException. Exception not thrown"
- **Unexpected Kafka connection error:** "Kafka predeploy check is failed. Connection configuration is invalid, topics not found or broker is unavailable"
- **Retriable Kafka error:** "Kafka predeploy check is failed with retriable exception"
- **Mandatory Topic parameter is not specified:** "Topic property can't be empty"
- **Generic error (unable to identify exact scenario):** "Failed to check kafka topic(s) or connection for deployment: %*identifier%*, element: %*identifier%*"

Kafka, Micro-Engine. The Micro-Engine logs these messages only when the predeployment check is enabled, which is the default. Set `CAMEL_KAFKA_PREDEPLOY_CHECK_ENABLED` to `false` to turn it off.

- **Kafka topic, specified in the element, is not found:** "Kafka topics (%*topics*%) not found on brokers %*brokers*%. Create the topics or change the element."
- **Unexpected Kafka connection error:** "Kafka predeploy check failed for brokers %*brokers*%: connection configuration is invalid or the broker is unavailable. Check the brokers and the security settings of the element."
- **Kafka authorization issue (the check is skipped and the deployment continues):** "Kafka predeploy check skipped: brokers %*brokers*% refused to list topics"

RabbitMQ, both engines:

- **Unable to get RabbitMQ virtual host from MaaS (Common MaaS error):** "Failed to get rabbitmq vHost from MaaS"

RabbitMQ, Classic Engine:

- **Mandatory parameters are missing during configuration of RabbitMQ element:** "AMQP mandatory parameters are missing, check configuration"
- **Address, specified on chain's RabbitMQ element is invalid:** "AMQP addresses has invalid format, check configuration"
- **Exchange, specified during configuration of RabbitMQ element is not found:** "AMQP exchange %*exchange%* not found, check configuration"
- **Queue, specified during configuration of RabbitMQ element is not found:** "AMQP queue '%*queue*%' not found, check configuration"
- **Unable to reach broker:** "Connection configuration is invalid or broker is unavailable"
- **Unexpected RabbitMQ error:** "AMQP predeploy check is failed"
- **Retriable RabbitMQ error:** "AMQP predeploy check is failed with retriable exception"
- **Generic error (unable to identify exact scenario):** "Failed to check amqp connection for deployment: %*identifier*%, element: %*identifier*%"

RabbitMQ, Micro-Engine. The Micro-Engine logs these messages only when the predeployment check is enabled, which is the default. Set `CAMEL_AMQP_PREDEPLOY_CHECK_ENABLED` to `false` to turn it off.

- **Exchange, specified during configuration of RabbitMQ element is not found:** "AMQP exchange '%*exchange*%' not found. Declare the exchange or change the element."
- **Queue, specified during configuration of RabbitMQ element is not found:** "AMQP queue '%*queue*%' not found. Declare the queue or change the element."

For each of the message related to Kafka or RabbitMQ, there will be a stack trace, that contains detailed information about the issue.

Please refer to the few samples below:

**Kafka topic not found:**

```text
[2026-09-13T13:34:28.261] [ERROR] [request_id=d9b2c4f1-0a7e-4c35-8f61-2e5a7b9c3d10] [x_channel_request_id=-] [tenant_id=7379706c-ee6a-4487-a48a-03962958ea60] [thread=ymentExecutor-3] [class=o.q.i.platform.engine.service.IntegrationRuntimeService     ] [traceId=-               ] [spanId=-               ] [originating_bi_id=-                                   ] [business_identifiers={snapshotId=010f425d-94be-4eff-8e26-41d51136a931, chainId=010f425d-94be-4eff-8e26-41d51136a931, deploymentId=7160787a-4eb7-4fd3-b8df-7a78e5678241}] [method=error                         ] [log_type=-  ] [session_id=-                                   ] [chain_id=-                                   ] [chain=-                             ] [chain_element_id=-                                   ] [chain_element=-              ] [error_code=CIP-7103] Failed to deploy chain order-command-consumer with id 010f425d-94be-4eff-8e26-41d51136a931. Deployment: 7160787a-4eb7-4fd3-b8df-7a78e5678241
org.qubership.integration.platform.engine.cloudcore.maas.MaasException: Failed to get classifier order.command.queue from MaaS. 
	at org.qubership.integration.platform.engine.cloudcore.maas.MaasService.getKafkaTopic(MaasService.java:188)
	at org.qubership.integration.platform.engine.cloudcore.maas.MaasService.resolveKafkaMaasMainParameters(MaasService.java:145)
	at org.qubership.integration.platform.engine.cloudcore.maas.MaasService.resolveServiceKafkaMaasParameters(MaasService.java:244)
	at org.qubership.integration.platform.engine.cloudcore.maas.MaasService.resolveDeploymentMaasParameters(MaasService.java:79)
	at org.qubership.integration.platform.engine.service.IntegrationRuntimeService.preprocessDeploymentConfigurationXml(IntegrationRuntimeService.java:485)
Caused by: org.qubership.integration.platform.engine.cloudcore.maas.TopicNotFoundException: Failed to get classifier order.command.queue from MaaS. 
	at org.qubership.integration.platform.engine.cloudcore.maas.MaasService.lambda$getKafkaTopic$1(MaasService.java:186)
	at java.base/java.util.Optional.orElseThrow(Optional.java:403)
	at org.qubership.integration.platform.engine.cloudcore.maas.MaasService.getKafkaTopic(MaasService.java:185)
	at org.qubership.integration.platform.engine.cloudcore.maas.MaasService.resolveKafkaMaasMainParameters(MaasService.java:145)
	at org.qubership.integration.platform.engine.cloudcore.maas.MaasService.resolveServiceKafkaMaasParameters(MaasService.java:244)
```

**AMQP addresses has invalid format:**

```text
[2026-09-13T14:32:17.241] [ERROR] [request_id=b3c1f6a2-8d47-4e19-a0f5-6c7d2e9b1a34] [x_channel_request_id=-] [tenant_id=7379706c-ee6a-4487-a48a-03962958ea60] [thread=ymentExecutor-1] [class=o.q.i.p.e.s.d.p.a.context.before.AmpqConnectionCheckAction  ] [traceId=-               ] [spanId=-               ] [originating_bi_id=-                                   ] [business_identifiers={snapshotId=a98d4615-4462-4a5f-b7bf-8b70b19ab6f0, chainId=a98d4615-4462-4a5f-b7bf-8b70b19ab6f0, deploymentId=398c4c35-16db-4367-87ec-e425a7d2cdac}] [method=apply                         ] [log_type=-  ] [session_id=-                                   ] [chain_id=-                                   ] [chain=-                             ] [chain_element_id=faa0b211-4c6b-4616-9b1b-578bc240980a] [chain_element=-              ] AMQP predeploy check is failed
java.lang.IllegalArgumentException: AMQP addresses has invalid format, check configuration
	at org.qubership.integration.platform.engine.service.deployment.processing.actions.context.before.AmpqConnectionCheckAction.apply(AmpqConnectionCheckAction.java:116)
	at org.qubership.integration.platform.engine.service.deployment.processing.ElementProcessingAction.processElement(ElementProcessingAction.java:54)
	at org.qubership.integration.platform.engine.service.deployment.processing.ElementProcessingAction.lambda$execute$0(ElementProcessingAction.java:41)
	at java.base/java.util.stream.ForEachOps$ForEachOp$OfRef.accept(ForEachOps.java:184)
	at java.base/java.util.stream.ReferencePipeline$2$1.accept(ReferencePipeline.java:179)
```

**Consumer is not able to process the batch:**

```text
...
[2026-09-14T08:12:41.376] [WARN ] [request_id=-              ] [x_channel_request_id=-] [tenant_id=-                                   ] [thread= | order-events] [class=o.a.kafka.clients.consumer.internals.ConsumerCoordinator    ] [traceId=-               ] [spanId=-               ] [originating_bi_id=-                                   ] [business_identifiers=-                                   ] [method=handlePollTimeoutExpiry       ] [log_type=-  ] [session_id=-                                   ] [chain_id=-                                   ] [chain=-                             ] [chain_element_id=-                                   ] [chain_element=-              ] [Consumer clientId=consumer-order-events-1, groupId=order-events] consumer poll timeout has expired. This means the time between subsequent calls to poll() was longer than the configured max.poll.interval.ms, which typically implies that the poll loop is spending too much time processing messages. You can address this either by increasing max.poll.interval.ms or by reducing the maximum size of batches returned in poll() with max.poll.records.
...
```

#### GraphQL

When the chain's **Log level** is **Info** and **Log payload** includes **Body**, the GraphQL logging processor assembles JSON for [GraphQL Sender](../../01__Chains/1__Graph/1__Elements_Library/7__Senders/7__GraphQL_Sender/readme.md) and [GraphQL Service Call](../../01__Chains/1__Graph/1__Elements_Library/7__Senders/6__Service_Call/readme.md) request logs.

The assembled body contains `query`, `operationName`, and `variables`. The processor runs before the route applies the configured **Variables JSON**, so the logged `variables` can differ from the variables the request sends. In most cases the log records `"variables": {}`.

The same processor assembles the body for [session logging](#session-logs).

#### Auto-Retry

When [Service Call](../../01__Chains/1__Graph/1__Elements_Library/7__Senders/6__Service_Call/readme.md) fails and there are retries configured for it, system attempt to make these retries accordingly. All attempts are properly logged, when logging is on.

Sample:

```text
[2026-09-04T11:20:02.088] [WARN ] [request_id=a3e9c5b17d2f4608b4d1e7a0c6f3892b] [x_channel_request_id=-] [tenant_id=00000000-0000-0000-0000-000000000000] [thread=.0-8080-exec-10] [class=o.q.i.platform.engine.service.debugger.logging.ChainLogger  ] [traceId=-               ] [spanId=-               ] [originating_bi_id=-                                   ] [business_identifiers=-                                   ] [method=warn                          ] [log_type=int] [session_id=24f27b8c-fb28-4058-a118-9f111df95c54] [chain_id=349d27bd-a78b-4fe9-8057-0044505e4037] [chain=myChainName                   ] [chain_element_id=74d903fa-a7f7-4c0d-acf5-42ddd3c76757] [chain_element=Service Call   ] Request failed and will be retried after 5000ms delay (retries left: 2): HTTP operation failed invoking http://host.docker.internal:8092/system/74d903fa-a7f7-4c0d-acf5-42ddd3c76757/d73108b16614c919c6a03b3f87884e4ce4e19b5d/pet/findByTags with statusCode: 503
[2026-09-04T11:20:02.089] [INFO ] [request_id=a3e9c5b17d2f4608b4d1e7a0c6f3892b] [x_channel_request_id=-] [tenant_id=00000000-0000-0000-0000-000000000000] [thread=.0-8080-exec-10] [class=o.q.i.platform.engine.service.debugger.logging.ChainLogger  ] [traceId=-               ] [spanId=-               ] [originating_bi_id=-                                   ] [business_identifiers=-                                   ] [method=info                          ] [log_type=int] [session_id=24f27b8c-fb28-4058-a118-9f111df95c54] [chain_id=349d27bd-a78b-4fe9-8057-0044505e4037] [chain=myChainName                   ] [chain_element_id=74d903fa-a7f7-4c0d-acf5-42ddd3c76757] [chain_element=Service Call   ] Request attempt: 2 (max 4).
```

### Session Logs

The engine records session details in OpenSearch according to the chain's **Session level**.
The engine setting `SESSION_SAMPLER_PROBABILISTIC` controls the probability of recording a session.
The default value of `1` selects every session for which logging is enabled.

> ℹ️ **Notes:**
>
> - You can configure a dedicated Kafka topic to buffer session records before writing them to OpenSearch.
> - The HTTP header `TraceMe: true` requests **Debug** session detail for one call. Session sampling still applies. See [Logging](../../01__Chains/5__Logging/readme.md).

****Message format:****

The tables describe a session in the form that the Sessions API returns and the export file stores. In OpenSearch, the engine writes each session element as a separate flat document that repeats the session fields, and the Sessions service assembles the session from these documents.

Datetime values are ISO-8601 local date-times of the engine, written without a time zone. The fraction of a second has up to nine digits (nanoseconds) and is written in groups of three, so `.095473000` is written as `.095473`.

*Session object*

| Parameter            | Data Type                                   | Description                                                                                                                                                                                        |
|:---------------------|:--------------------------------------------|:---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| started              | String                                      | Contains datetime of session start in a format of yyyy-mm-ddThh:mm:ss.nnnnnnnnn. <br/> Example: 2026-08-18T12:10:40.095473218                                                                      |
| finished             | String                                      | Contains datetime of session finish in a format of yyyy-mm-ddThh:mm:ss.nnnnnnnnn. <br/> Example: 2026-08-18T12:10:40.516770905                                                                     |
| duration             | Number                                      | Session duration in milliseconds.                                                                                                                                                                  |
| syncDuration         | Number                                      | Synchronous session duration in milliseconds.                                                                                                                                                      |
| importedSession      | Boolean                                     | Indicates that session has been imported.                                                                                                                                                          |
| externalSessionCipId | String                                      | External session id, generated by external component. Used to link CIP session id and any other service's session id. <br/> Source for this parameter shall be **header**: external-session-cip-id |
| executionStatus      | String                                      | Session execution status. E.g. "COMPLETED\_NORMALLY".                                                                                                                                              |
| id                   | String                                      | Session identifier in UUID format.                                                                                                                                                                 |
| chainId              | String                                      | Chain identifier in UUID format.                                                                                                                                                                   |
| chainName            | String                                      | Chain name, specified during chain creation.                                                                                                                                                       |
| domain               | String                                      | Domain name.                                                                                                                                                                                       |
| domainType           | String                                      | Type of the domain, on which chain was executed. E.g. "CLASSIC" or "MICRO".                                                                                                                        |
| engineAddress        | String                                      | Engine ip address                                                                                                                                                                                  |
| loggingLevel         | String                                      | Settled logging level.                                                                                                                                                                             |
| snapshotName         | String                                      | Snapshot name.                                                                                                                                                                                     |
| correlationId        | String                                      | Correlation id, utilized to logically connect multiple session on UI.                                                                                                                              |
| parentSessionId      | String                                      | Id of the parent session. It is set when the current session was started by a retry from a checkpoint, and holds the id of the session that retry was started for.                                 |
| sessionElements      | Array of Objects (*Session Element object)* | Contains list of exact elements within the session.                                                                                                                                                |

> ℹ️ While [endpoint mocking](../../01__Chains/8__Testing/readme.md#endpoint-mocking) is on, an HTTP Trigger request with the `external-session-cip-id` header starts a test case run, so its outbound calls go to endpoint mocks.

*Session Element object*

| Parameters           | Data type                                         | Description                                                                                                                                                                                                                                                                                                                                                                                                                                          |
|:---------------------|:--------------------------------------------------|:-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| started              | String                                            | Contains datetime of element start in a format of yyyy-mm-ddThh:mm:ss.nnnnnnnnn. <br/> Example: 2026-08-18T12:10:40.095473218                                                                                                                                                                                                                                                                                                                        |
| finished             | String                                            | Contains datetime of element finish in a format of yyyy-mm-ddThh:mm:ss.nnnnnnnnn. <br/> Example: 2026-08-18T12:10:40.516770905                                                                                                                                                                                                                                                                                                                       |
| duration             | Number                                            | Element duration in milliseconds.                                                                                                                                                                                                                                                                                                                                                                                                                    |
| syncDuration         | Number                                            | Not set for session elements, so it is always 0.                                                                                                                                                                                                                                                                                                                                                                                                     |
| executionStatus      | String                                            | Element execution status. E.g. "COMPLETED\_NORMALLY".                                                                                                                                                                                                                                                                                                                                                                                                |
| elementId            | String                                            | Session element identifier in UUID format.                                                                                                                                                                                                                                                                                                                                                                                                           |
| sessionId            | String                                            | Related session identifier in UUID format.                                                                                                                                                                                                                                                                                                                                                                                                           |
| chainElementId       | String                                            | Chain element identifier in UUID format.                                                                                                                                                                                                                                                                                                                                                                                                             |
| actualElementChainId | String                                            | In the **Classic Engine**: <ul><li>each [Chain Call](../../01__Chains/1__Graph/1__Elements_Library/1__Routing/6__Chain_Call/readme.md) records the target chain's ID, even in nested calls. (If A calls B and B calls C, the Chain Call in B records C's ID.)</li><li>Other elements record the ID of the chain they run in, or `null` in the original chain.</li> </ul>The **Micro-Engine** records the ID of the chain that contains each element. |
| parentElement        | String                                            | Parent element identifier in UUID format. Relation "parentElement" → "elementId"                                                                                                                                                                                                                                                                                                                                                                     |
| previousElement      | String                                            | Identifier of the element, that placed before the current one. Relation "previousElement" → "elementId". The engine does not set it, so it is null in sessions that the engine records.                                                                                                                                                                                                                                                              |
| elementName          | String                                            | Current element name.                                                                                                                                                                                                                                                                                                                                                                                                                                |
| camelName            | String                                            | Camel name, that corresponds to the element. E.g. "try-catch-finally"                                                                                                                                                                                                                                                                                                                                                                                |
| bodyBefore           | String                                            | Body that element consumed, as text. Null when the message has no body.                                                                                                                                                                                                                                                                                                                                                                              |
| bodyAfter            | String                                            | Body that element passes, as text. Null when the message has no body.                                                                                                                                                                                                                                                                                                                                                                                |
| headersBefore        | JSON Object                                       | JSON object, that contains the headers that element consumed.                                                                                                                                                                                                                                                                                                                                                                                        |
| headersAfter         | JSON Object                                       | JSON object, that contains the headers that element passes.                                                                                                                                                                                                                                                                                                                                                                                          |
| propertiesBefore     | JSON Object                                       | JSON object, that contains set of properties that element consumed.                                                                                                                                                                                                                                                                                                                                                                                  |
| propertiesAfter      | JSON Object                                       | JSON object, that contains set of properties that element passes.                                                                                                                                                                                                                                                                                                                                                                                    |
| contextBefore        | JSON Object                                       | JSON object, that contains set of context properties that element consumed.                                                                                                                                                                                                                                                                                                                                                                          |
| contextAfter         | JSON Object                                       | JSON object, that contains set of context properties that element passes.                                                                                                                                                                                                                                                                                                                                                                            |
| children             | Array of Objects <br/> (*Session Element object)* | Array of child elements.                                                                                                                                                                                                                                                                                                                                                                                                                             |
| exceptionInfo        | Object <br/> (*Exception info)*                   | JSON object that contains exception information.                                                                                                                                                                                                                                                                                                                                                                                                     |

*Exception info*

| Parameter  | Data type | Description                                                                                               |
|:-----------|:----------|:----------------------------------------------------------------------------------------------------------|
| message    | String    | usually, user-friendly message, highlighting the exception. <br/> E.g.: HTTP operation failed invoking %% |
| stackTrace | String    | Full stacktrace, received as the result of the exception.                                                 |

Message sample:

<details>
<summary>Click here to expand...</summary>

```json
[
    {
        "started": "2026-08-18T09:36:35.859438120",
        "finished": "2026-08-18T09:36:37.083412907",
        "duration": 1223,
        "syncDuration": 1223,
        "executionStatus": "COMPLETED_NORMALLY",
        "id": "3f1eef68-58ea-4b43-bb9d-798e1b2fb1b3",
        "importedSession": false,
        "externalSessionCipId": "ext-session-1808",
        "chainId": "adab82d7-dcd1-43e0-b78b-8fae12a08391",
        "chainName": "chain 1",
        "domain": "default",
        "domainType": "CLASSIC",
        "engineAddress": "10.128.14.178",
        "loggingLevel": "DEBUG",
        "snapshotName": "V1",
        "correlationId": "cor",
        "parentSessionId": null,
        "sessionElements": [
            {
                "started": "2026-08-18T09:36:36.923332418",
                "finished": "2026-08-18T09:36:36.924728051",
                "duration": 1,
                "syncDuration": 0,
                "executionStatus": "COMPLETED_NORMALLY",
                "elementId": "8f55d498-354d-4196-a8f9-3dfb2f956d9b",
                "sessionId": "3f1eef68-58ea-4b43-bb9d-798e1b2fb1b3",
                "chainElementId": "49918347-2385-431f-a7b4-39a86d51b2f6",
                "actualElementChainId": null,
                "parentElement": null,
                "previousElement": null,
                "elementName": "HTTP Trigger",
                "camelName": "http-trigger",
                "bodyBefore": "",
                "bodyAfter": "",
                "headersBefore": {
                    "postman-token": "00000000-0000-0000-0000-000000000000",
                    "cor": "cor",
                    "x-forwarded-port": "80",
                    "x-envoy-original-path": "/cip-routes/demo1808",
                    "authorization": "Bearer ...uhnGZn9lXQJHTQSlcw",
                    "Tenant": "9e1b240a-7d5c-49b9-b025-79e12bec8140",
                    "x-forwarded-host": "public-gateway.example.com",
                    "CamelHttpMethod": "GET",
                    "CamelServletContextPath": "/demo1808",
                    "host": "cloud-integration-platform-engine-v1:8080",
                    "CamelHttpQuery": "",
                    "x-envoy-internal": "true",
                    "x-request-id": "40227f0140b3ee6dcef133efd92a7b2e",
                    "CamelHttpUrl": "http://public-gateway.example.com/routes/demo1808",
                    "x-forwarded-proto": "http",
                    "CamelHttpCharacterEncoding": "UTF-8",
                    "CamelHttpServletRequest": "SecurityContextHolderAwareRequestWrapper[ org.springframework.security.web.header.HeaderWriterFilter$HeaderWriterRequest@8d26db]",
                    "accept": "*/*",
                    "x-real-ip": "10.236.151.139",
                    "CamelHttpServletResponse": "org.springframework.security.web.header.HeaderWriterFilter$HeaderWriterResponse@85f546",
                    "x-forwarded-scheme": "http",
                    "x-envoy-expected-rq-timeout-ms": "120000",
                    "x-scheme": "http",
                    "CamelHttpUri": "/routes/demo1808",
                    "accept-encoding": "gzip, deflate, br",
                    "CamelHttpPath": "",
                    "user-agent": "PostmanRuntime/7.29.2",
                    "external-session-cip-id": "ext-session-1808"
                },
                "headersAfter": {
                    "x-envoy-internal": "true",
                    "x-request-id": "40227f0140b3ee6dcef133efd92a7b2e",
                    "x-forwarded-proto": "http",
                    "postman-token": "00000000-0000-0000-0000-000000000000",
                    "CamelHttpCharacterEncoding": "UTF-8",
                    "cor": "cor",
                    "x-forwarded-port": "80",
                    "CamelHttpServletRequest": "SecurityContextHolderAwareRequestWrapper[ org.springframework.security.web.header.HeaderWriterFilter$HeaderWriterRequest@8d26db]",
                    "accept": "*/*",
                    "x-envoy-original-path": "/cip-routes/demo1808",
                    "authorization": "Bearer ...uhnGZn9lXQJHTQSlcw",
                    "x-real-ip": "10.236.151.139",
                    "CamelHttpServletResponse": "org.springframework.security.web.header.HeaderWriterFilter$HeaderWriterResponse@85f546",
                    "x-forwarded-scheme": "http",
                    "Tenant": "9e1b240a-7d5c-49b9-b025-79e12bec8140",
                    "x-forwarded-host": "public-gateway.example.com",
                    "CamelHttpMethod": "GET",
                    "CamelServletContextPath": "/demo1808",
                    "host": "cloud-integration-platform-engine-v1:8080",
                    "CamelHttpQuery": "",
                    "x-envoy-expected-rq-timeout-ms": "120000",
                    "x-scheme": "http",
                    "accept-encoding": "gzip, deflate, br",
                    "user-agent": "PostmanRuntime/7.29.2",
                    "external-session-cip-id": "ext-session-1808"
                },
                "propertiesBefore": {},
                "propertiesAfter": {
                    "x-property-1": {
                        "type": "java.lang.String",
                        "value": "prop_value_1"
                    }
                },
                "contextBefore": {},
                "contextAfter": {},
                "children": [],
                "exceptionInfo": null
            }
        ]
    }
]
```

</details>

### DPT Logs

This type of logs are being produced only if specific option selected on "[Logging](../../01__Chains/5__Logging/readme.md)" tab for Chains. The purpose of this type of log is to track session start, finish and intermediate state (checkpoint).

**Message format:**

Headers

| Parameter         | Mandatory   | Data Type   | Description                                                                                                                                                                                                                                                                                                                         |
|:------------------|:------------|:------------|:------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| x-version         | O           | String      | X-Version value, required for blue-green deployment.                                                                                                                                                                                                                                                                                |
| x-version-name    | O           | String      | X-version name of application that produces the event in blue-green deployment scenario.                                                                                                                                                                                                                                            |
| x-idempotency-key | O           | String      | UUID generated unique key used to identify DPT events for idempotency. <br/>⚠️ The Time-to-Live (TTL) for the x-idempotency-key is determined through the environment parameter **`SESSIONS_CHECKPOINTS_CLEANUP_INTERVAL`**, i.e., calculated by adding the parameter value *(default is set to 1 month)* to the current timestamp. |

Body

| Parameter |                     | Data type                        | Mandatory | Description                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                  |
|:----------|:--------------------|:---------------------------------|:----------|:---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| source    |                     | Object                           | M         | Technical object, contains type of the event.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                |
|           | type                | String                           | M         | Type of the event: <br/>- **SESSION\_STARTED** - session started. <br>- **SESSION\_CHECKPOINT\_PASSED** - there was a checkpoint in the chain, and it has been passed.<br>- **SESSION\_FINISHED** - session finished and its details are available in "after" object.<br>- **SESSION\_HANDLING\_FAILURE** - only used for retries, triggered by [Retry events from DPT (via Kafka)](../../05__How_To/6__Retry_Events_From_DPT_Via_Kafka/readme.md). This type means that event can't be processed at all and even chain can't be started.    |
| op        |                     | String                           | M         | Default: "c"                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                 |
| after     |                     | Object                           | M         | Technical object, contains session details.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                  |
|           | sessionId           | String                           | M         | Primary key. Generated value for each new session.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                           |
|           | finishStatus        | String                           | C         | Mandatory for SESSION\_FINISHED events. Shows the status of finished session: <br/>- COMPLETED\_NORMALLY<br>- COMPLETED\_WITH\_WARNINGS<br>- COMPLETED\_WITH\_ERRORS                                                                                                                                                                                                                                                                                                                                                                         |
|           | originalSessionId   | String                           | O         | When session is retried, this parameter will hold the original session id. Each new session, that is generated during re-try will have an identical originalSessionId.                                                                                                                                                                                                                                                                                                                                                                       |
|           | parentSessionId     | String                           | O         | When session is retried, this parameter will hold parent session id. Value is taken from sessionId of the session, retry is started for.                                                                                                                                                                                                                                                                                                                                                                                                     |
|           | chainId             | String                           | O         | Chain identifier in UUID format.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                             |
|           | chainName           | String                           | O         | Chain name.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                  |
|           | elementId           | String                           | O         | Chain's element identifier in UUID format.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                   |
|           | snapshotId          | String                           | O         | Chain's snapshot identifier in UUID format.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                  |
|           | deploymentId        | String                           | O         | Chain's deployment identifier in UUID format.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                |
|           | tenant              | String                           | O         | Tenant identifier.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                           |
|           | eventDate           | Number                           | M         | Datetime of the event in Unix format.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                        |
|           | enginesDomain       | String                           | O         | Engine domain name.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                          |
|           | requestId           | String                           | O         | Holds value of "x-request-id" header, if available.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                          |
|           | originatingBiId     | String                           | O         | Holds value of "originating-bi-id" header, if available.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                     |
|           | businessIdentifiers | Object <br/> (string-string map) | O         | Holds value of "business\_identifiers" exchange property if specified within a chain.                                                                                                                                                                                                                                                                                                                                                                                                                                                        |
|           | extendedParameters  | Object <br/> (string-object map) | O         | Holds value of "extended\_parameters" exchange property if specified within a chain.                                                                                                                                                                                                                                                                                                                                                                                                                                                         |
|           | errorCode           | String                           | O         | Standard HTTP error code. Available for errors only.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                         |
|           | errorMessage        | String                           | O         | Error message. Available for errors only.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                    |
|           | stackTrace          | String                           | O         | Full stack trace. Available for errors only.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                 |

**Message sample (session started):**

Headers
```json
{
    "x-version": "v2",
    "x-version-name": "active",
    "x-idempotency-key": "00000000-0000-0000-0000-000000000000"
}
```
Body

```json
{
  "source": {
    "type": "SESSION_STARTED"
  },
  "op": "c",
  "after": {
    "sessionId": "fca94b81-2ecc-466c-af1e-432901e90123",
    "chainId": "fca94b81-2ecc-466c-af1e-432901e90669",
    "chainName": "Chain 1",
    "elementId": "fca94b81-2ecc-466c-af1e-432901e90663",
    "snapshotId": "f993945b-8158-4a88-92c5-5ca3beae967d",
    "deploymentId": "fca94b81-2ecc-466c-af1e-432901e90661",
    "tenant": "Tenant Name",
    "eventDate": 1787045795861,
    "enginesDomain": "default"
  }
}
```

**Message sample (checkpoint passed):**

Headers
```json
{
    "x-version": "v2",
    "x-version-name": "active",
    "x-idempotency-key": "00000000-0000-0000-0000-000000000000"
}
```

Body
```json
{
  "source": {
    "type": "SESSION_CHECKPOINT_PASSED"
  },
  "op": "c",
  "after": {
    "sessionId": "84732b05-d476-46b9-ac9f-9ea530ad24fd",
    "chainId": "eeb55fd5-c1db-4da8-88dd-8d5963ae8147",
    "chainName": "Test01",
    "snapshotId": "3325a60d-ea30-4795-aac1-ec3d3ed1bbb7",
    "deploymentId": "ad8a37cd-6e8c-4652-9f20-7b000ac4ef37",
    "eventDate": 1787045796412,
    "enginesDomain": "default",
    "requestId": "20b7d2fb121a043992eb3508b1277c9c"
  }
}
```

**Message sample (session finished):**

Headers
```json
{
    "x-version": "v3",
    "x-version-name": "candidate",
    "x-idempotency-key": "00000000-0000-0000-0000-000000000000"
}
```
Body
```json
{
    "source": {
        "type": "SESSION_FINISHED"
    },
    "op": "c",
    "after": {
        "sessionId": "fca94b81-2ecc-466c-af1e-432901e90555",
        "originalSessionId": "56056b12-4188-43d7-98e4-a3086032b4cd",
        "parentSessionId": "0642ac3b-62c1-4254-9427-fca483fb67f3",
        "finishStatus": "COMPLETED_NORMALLY",
        "chainId": "fca94b81-2ecc-466c-af1e-432901e90669",
        "chainName": "Chain 1",
        "elementId": "fca94b81-2ecc-466c-af1e-432901e90663",
        "snapshotId": "f993945b-8158-4a88-92c5-5ca3beae967d",
        "deploymentId": "fca94b81-2ecc-466c-af1e-432901e90661",
        "tenant": "Tenant Name",
        "businessIdentifiers": {
            "quotaId": "3b24b4ad-a04a-4472-bb67-8f7ab7e4b077",
            "taskId": "adab30dd-4a8f-4602-b5fc-7a4ba778d95b"
        },
        "extendedParameters": {
            "taskParams": {
                "name": "task #199",
                "dateStart": "1787040908"
            },
            "order": {
                "name": "order #1",
                "orderNum": 1,
                "id": "8b861d20-fc38-4ad5-90e9-2087f458e7b5"
            }
        },
        "eventDate": 1787045797085,
        "enginesDomain": "default"
    }
}
```

**Message sample (retry failed):**


Headers

```json
{
    "x-version": "v2",
    "x-version-name": "active",
    "x-idempotency-key": "00000000-0000-0000-0000-000000000000"
}
```

Body

```json
{
    "source": {
        "type": "SESSION_HANDLING_FAILURE"
    },
    "op": "c",
    "after": {
        "sessionId": "fca94b81-2ecc-466c-af1e-432901e90555",
        "eventDate": 1787047331730,
        "errorMessage": "Retry operation failed"
    }
}
```

### Audit Logs

Audit logs are being collected from Catalog and also being sent to Graylog. Logs are presented on **"Audit"** tab, under Admin Tools section. Please refer to main article: [Audit](../../03__Admin_Tools/3__Audit/readme.md) for more details about window capability.

**Message format (for CIP microservices storage):**

| Parameter   | Description                                                                                                                                                                                                                                                                                                                                                |
|:------------|:-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| Action time | Datetime of the action. The **Audit** table shows it in the browser time zone in 24-hour format without seconds, for example `Aug 18, 2026, 17:11`. The Excel export writes it in the server time zone as `yyyy-MM-dd HH:mm:ss a z`, for example `2026-08-18 17:11:27 PM UTC`. The REST API returns it as epoch milliseconds, for example `1787073087190`. |
| Operation   | Type of the operation.                                                                                                                                                                                                                                                                                                                                     |
| Initiator   | Name of the user who performed the operation.                                                                                                                                                                                                                                                                                                              |
| Entity type | Type of entity (e.g. CHAIN, ELEMENT, FOLDER, etc.).                                                                                                                                                                                                                                                                                                        |
| Entity Id   | Object identifier in UUID format.                                                                                                                                                                                                                                                                                                                          |
| Entity name | Object name.                                                                                                                                                                                                                                                                                                                                               |
| Parent Id   | Parent object identifier in UUID format.                                                                                                                                                                                                                                                                                                                   |
| Parent name | Parent object name.                                                                                                                                                                                                                                                                                                                                        |
| Request Id  | Identifier of the request in which the action was performed. Actions of one bulk operation share it.                                                                                                                                                                                                                                                       |

**Message format (for Graylog):**

| Parameter  | Description                                                  |
|:-----------|:-------------------------------------------------------------|
| ActionType | Type of the operation (e.g. **CREATE, UPDATE, DELETE** etc.) |
| EntityType | Type of the entity (e.g. **CHAIN, ELEMENT, FOLDER,** etc.).  |
| EntityName | Name of the entity object.                                   |
| UserName   | Name of the user who performed the operation.                |
| UserID     | UUID of the user who performed the operation.                |
| EntityID   | Object identifier in UUID format.                            |
| ParentType | Type of the parent entity (e.g. **CHAIN, FOLDER,** etc.).    |
| ParentName | Name of the parent entity object.                            |
| ParentID   | Parent object identifier in UUID format.                     |

**Log structure (without parameters in square brackets):**

```text
Action <ActionType (CREATE|UPDATE|DELETE etc.)> for <EntityType(CHAIN|ELEMENT etc.)> with name <EntityName> with id: <EntityID> under parent entity <ParentType> with name <ParentName> with id: <ParentID> performed by user <UserName> with id: <UserID>
```

**Message sample for Graylog:**

```text
[2026-01-25T14:02:32.684] [DEBUG] [request_id=0ae6b915cfa041f4bd2b6aa9870b8be3] [tenant_id=-                                   ] [thread=0.0-8080-exec-6] [class=o.q.i.platform.runtime.catalog.service.ActionsLogService    ] [traceId=-               ] [spanId=-               ] [originating_bi_id=-                                   ] [business_identifiers=-                                   ] [method=consoleLogAction              ] [error_code=-               ] [log_type=audit] - Action CREATE for ELEMENT with name File Write with id: 5a1c9e47-3b6d-4f82-9c0e-7d2b8a4f1e63 under parent entity CHAIN with name New Chain with id: 8f4d2b19-6c7a-4e35-b1f0-93a5c7e2d841 performed by user cip-admin with id: 4c774d22-5e91-4356-9c51-baade82df512
```

> According to [Graylog Development guide for audit logs] the flag **`[log_type=audit]`** was configured (for quick search in Graylog). The audit line is written at DEBUG level, so Runtime Catalog prints it only when its logging level is DEBUG.

### Tracing

Tracing is the specific instrument that allows tracking the whole tree of sequential processes, see their sequence and timing, that gives best visibility on any potential architectural issues.

**Message format:**

| Parameter                        | Description                                                                                                                                                                                                    |
|:---------------------------------|:---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `sessionId`                      | Unique identifier of the session.                                                                                                                                                                              |
| `chainId`                        | Unique identifier of the exact chain within Cloud Integration Platform.                                                                                                                                        |
| `chainName`                      | Name of the exact chain within Cloud Integration Platform.                                                                                                                                                     |
| `X-Request-Id`                   | Request identifier: the value of the `X-Request-ID` header of the incoming request, or a UUID the service generates when the header is absent. The tag is left out when the logging context has no request id. |
| `elementName`                    | Name of the chain element that the span belongs to.                                                                                                                                                            |
| `elementType`                    | Type of the chain element that the span belongs to.                                                                                                                                                            |
| %*Camel - generated parameters*% | Message might contain more parameters, generated by Camel itself, that is not controlled by CIP.                                                                                                               |

## Process Initialization

---

If configured properly and appropriate event happens (e.g. error, warning, etc.) Cloud Integration Platform will publish logs automatically, according to the configured logging level.

## User Interface

---

Logging options and level for ***microservice logs,*** ***session logs*** *and* ***DPT logs*** could be configured by the user via [Deployments](../../01__Chains/3__Deployments/readme.md) tab, there is no specific UI available for Tracing or Action log configuration (although Action logs could still be viewed via specific screen in CIP). To get more details about viewing logs via UI components, please refer to [Sessions](../../01__Chains/4__Sessions/readme.md) and [Audit](../../03__Admin_Tools/3__Audit/readme.md) articles.

## Data Storage

---

According to the requirements and contracts, Cloud Integration Platform handles logs depending on their type:

- ***microservice messages*** are being produced in a **stdout** (standard output), hence not stored by CIP.
- **Session logs** are being produces to the **OpenSearch** and stored there, according to the retention setting (controled by variables SESSIONS\_RETENTION\_CLEANUP\_CRON, SESSIONS\_RETENTION\_CLEANUP\_INTERVAL) and probability settings (controlled by SESSION\_SAMPLER\_PROBABILISTIC variable)
- **Action logs** are being written to the CIP **Database.** There is a possibility to set up a retention policy with ACTION\_LOG\_CLEANUP\_INTERVAL and ACTION\_LOG\_CLEANUP\_CRON variables during the CIP installation.
- **DPT logs** are being produced and pushed to the DPT via Kafka, hence, although there is no intention to store such logs, they could be still available for some time in the Kafka topic during the processing.
- No data is intended to be stored while **Tracing** is ON.

## Configuration

---

Chain-specific log level can be settled during the [chain deployment](../../01__Chains/3__Deployments/readme.md). For Tracing parameters, global settings (including retention and log probabilistic variables), please refer to the Installation guide.

Microservice logs are configured with the parameters below:

| Environment Parameter     | Mandatory | Default Value | Description                                                                                                                                                                                                                                                                                                                                             | Sample  |
|:--------------------------|:----------|:--------------|:--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|:--------|
| LOG\_FORMAT               | O         | json          | Format of the microservice logs for the Engine, Micro-Engine, Runtime Catalog, and Sessions Management: `json` or `text`. See [Microservice Logs](#microservice-logs) for the differences between the formats.<br><br>ℹ️ For the Micro-Engine, set `LOG_FORMAT` to the intended value when building the application, and use the same value at runtime. | `text`  |
| CIP\_TESTING\_LOG\_FORMAT | O         | json          | Testing service log format: `json` or `text`. Overrides `log.format` in the configuration file, `application.yaml` by default.                                                                                                                                                                                                                          | `text`  |
| LOG\_FIELDS\_MAX\_SIZE    | O         | 4096          | Maximum number of characters kept from the logged exchange body, headers, and properties in the Engine and Micro-Engine. See [Value Length and Padding](#value-length-and-padding) for scope and exceptions. A value longer than this number plus 3 characters is cut to this length and followed by `...`. A negative value turns the limit off.       | `16384` |
