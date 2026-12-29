# Error Reference

## Description

---

### Overview

Cloud Integration Platform exposes its capabilities to external consumers through synchronous
REST APIs and asynchronous messaging. Errors can happen at different levels, and CIP reports them
in different formats:

- A request to a deployed chain returns a chain error response with a `CIP-xxxx` code.
- CIP internal REST APIs return a service error object with `serviceName`, `errorMessage`, and
  `errorDate`.
- A deployment reports its failure through the engine deployment state and logs.

Users can configure their own error handling rules and error formats in a chain. This section
describes only CIP-specific error handling.

For REST APIs exposed through a gateway, the gateway handles some errors before the request reaches
CIP, so those errors are not described here.

![Error handling](img/error_handling_logic.svg)

Errors that surface in the CIP user interface are covered separately in
[Troubleshooting](../readme.md).

### General Logic

Chain HTTP errors use a JSON response built by the engine error handler. The response contains an
error code, a fixed reason, a message, and optional extra values. Chain error codes use the
`CIP-` prefix.

> ⚠️ CIP returns technical error data to the calling system. Changing that data for a business user
> is the responsibility of the chain owner or the calling system.

#### Error Structure

CIP returns a JSON response with `Content-Type: application/json`.

| Name    | Type   | Mandatory | Description                                                                                                                                                                                                   |
|:--------|:-------|:----------|:--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| code    | String | Yes       | Error code in the `CIP-xxxx` format, where `xxxx` is the numeric code identifier.                                                                                                                             |
| reason  | String | Yes       | Fixed error title in plain text. It does not change between error instances and does not contain request context or secure information. Markdown and AsciiDoc syntax are not allowed.                         |
| message | String | Yes       | Error description for the code in plain text. For codes with placeholders, such as `${httpMethod}`, the engine replaces the placeholder with the request value. Markdown and AsciiDoc syntax are not allowed. |
| extra   | Object | No        | Map of additional values for the error instance. The response includes `extra` as an object, and it is empty when there are no extra values. Null fields are omitted from the JSON response.                  |

The `extra` map can contain these parameters depending on the error:

| Name              | Type   | Description                                                                                                                                       |
|:------------------|:-------|:--------------------------------------------------------------------------------------------------------------------------------------------------|
| validationResult  | String | Validation error details for `CIP-0100` (a `ValidationException`) and `CIP-0112`.                                                                 |
| sessionId         | String | Failed session identifier when the error is returned by the chain execution handler.                                                              |
| failedElementId   | String | Failed chain element identifier when the error is returned by the chain execution handler.                                                        |
| httpMethod        | String | Rejected HTTP method for `CIP-0108`.                                                                                                              |
| sdsJobExecutionId | String | Defined for the reserved SDS codes `CIP-0109`, `CIP-0110`, and `CIP-0111`.                                                                        |

#### Error Sample

```json
{
  "code": "CIP-0100",
  "reason": "Chain failed during request validation.",
  "message": "Request has not passed input validations, configured within requested chain",
  "extra": {
    "validationResult": "Message body is empty",
    "sessionId": "b702f2b9-58fa-4f24-8ccb-f7c9a59ad329",
    "failedElementId": "f3cb0439-bf26-4038-97f0-3d2e82cc2411"
  }
}
```

#### CIP Chains Errors

These codes can be returned in an HTTP response from a deployed chain. The `Reason` and `Message`
columns show the values defined by the engine.

| CIP Code | HTTP status | Reason                                                                       | Message                                                                                           | Returned when                                                                                                                                                                                                                                       | What to check                                                                                                                                                                                                                                                                                                                                                                                        |
|:---------|------------:|:-----------------------------------------------------------------------------|:--------------------------------------------------------------------------------------------------|:----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|:-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| CIP-0001 |         500 | Unexpected Business error                                                    | Chain execution failed due to unexpected business error                                           | The engine exception handler has no specific mapping for the exception, or a chain route returns an error status that the engine error controller does not map to `CIP-0106` or `CIP-0108`.                                                         | Review the failed session and engine logs. Check the chain configuration, the elements marked as invalid, and whether the request matches the chain expectations.                                                                                                                                                                                                                                    |
| CIP-0100 |         400 | Chain failed during request validation.                                      | Request has not passed input validations, configured within requested chain                       | The request fails a `ValidationException` check, including request body or content type validation, or the request body cannot be parsed as the expected protocol buffer. For `ValidationException`, `extra.validationResult` contains the details. | Check `extra.validationResult`, the chain's validation settings on the [HTTP Trigger](../../01__Chains/1__Graph/1__Elements_Library/6__Triggers/1__HTTP_Trigger/readme.md), and the request body and content type.                                                                                                                                                                                   |
| CIP-0101 |         500 | Chain execution failed due to requesting missing endpoint                    | Endpoint specified within a chain not found                                                       | A call fails because the hostname cannot be resolved (`UnknownHostException`).                                                                                                                                                                      | Check the URI of the sender element that failed, including the hostname, protocol, and any unexpected prefix or suffix. Check DNS and network connectivity from the engine.                                                                                                                                                                                                                          |
| CIP-0102 |         500 | Chain execution failed due to reaching maximum number of iterations          | Maximum number of iterations reached for 'Loop' element type                                      | A Loop element reaches its configured iteration limit.                                                                                                                                                                                              | Increase the Loop iteration limit if the workload needs it, or check why the loop does not finish.                                                                                                                                                                                                                                                                                                   |
| CIP-0103 |         500 | Chain execution failed due to reaching the timeout for the requested service | Endpoint specified within a chain timed out                                                       | A sender call times out with a socket timeout, or a called service returns HTTP `504`. A `504` response is remapped from `CIP-0104` to this code.                                                                                                   | Check the sender connection and response timeout settings, and the availability of the called service. Check the failed session and logs for the endpoint and timeout value.                                                                                                                                                                                                                         |
| CIP-0104 |         500 | Chain execution failed after receiving the error from service                | Service returned error                                                                            | A sender call fails with an HTTP error response from the called service, except HTTP `504`, which returns `CIP-0103`.                                                                                                                               | Check the failed session and logs for the response from the service. Check the sender path, query parameters, request body, and any configured [service mocks](../../01__Chains/8__Testing/readme.md). Check the service configuration and credentials.                                                                                                                                              |
| CIP-0105 |         500 | Chain execution failed due to inability to reach Kafka                       | Unable to reach Kafka broker or topic                                                             | A Kafka operation fails with a Kafka timeout.                                                                                                                                                                                                       | Check that the Kafka broker and topic are available and reachable from the engine. Check the broker address and Kafka sender or trigger configuration.                                                                                                                                                                                                                                               |
| CIP-0106 |         404 | Chain request was rejected due to missing endpoint                           | Endpoint not found                                                                                | The requested chain route does not exist, or a Chain Call reaches a chain that is not available (`ChainConsumerNotAvailableException`).                                                                                                             | Check the called endpoint and the HTTP Trigger URI and method. Check that the chain is deployed on the engine that received the request. For a Chain Call, check that the target chain is deployed.                                                                                                                                                                                                  |
| CIP-0107 |         403 | Chain request was rejected due to access denial                              | Request has not passed chain's access control settings                                            | A request fails the RBAC or ABAC settings of the chain's HTTP Trigger.                                                                                                                                                                              | Check the **Access Control** tab of the HTTP Trigger and the calling system's roles or attributes. For RBAC, compare the required and provided roles. For ABAC, check the resource identifier and the matching policy in [Access Control](../../03__Admin_Tools/6__Access_Control/readme.md) and [Access Control setup](../../05__How_To/2__Set_Up_Chain_Availability_Via_Access_Control/readme.md). |
| CIP-0108 |         405 | Chain request was rejected due to invalid method                             | Request method `${httpMethod}` is not supported                                                   | A request uses an HTTP method that the chain route does not allow. `extra.httpMethod` contains the rejected method.                                                                                                                                 | Check the allowed HTTP methods on the HTTP Trigger and the method used by the caller.                                                                                                                                                                                                                                                                                                                |
| CIP-0109 |           - | SDS task execution failed due to inability to pass finish notification       | Unable to notify SDS regarding job instance finished for Job execution id: `${sdsJobExecutionId}` | Defined for an SDS job finish notification failure. No current HTTP handler maps an exception to this code, and the code has no assigned HTTP status.                                                                                               | Check the scheduling service and the connectivity between CIP and that service. This code is not returned by the current HTTP handlers.                                                                                                                                                                                                                                                              |
| CIP-0110 |           - | SDS task execution failed due to internal error                              | SDS Job `${sdsJobExecutionId}` execution failed                                                   | Defined for an internal SDS job execution failure. No current HTTP handler maps an exception to this code, and the code has no assigned HTTP status.                                                                                                | Check that the chain associated with the SDS job is deployed and that the chain elements are configured. This code is not returned by the current HTTP handlers.                                                                                                                                                                                                                                     |
| CIP-0111 |           - | SDS task execution failed due to missing jobId                               | SDS Job `${sdsJobExecutionId}` execution failed. No deployed chains with specified jobId          | Defined for an SDS request that has no deployed chain for the job ID. No current HTTP handler maps an exception to this code, and the code has no assigned HTTP status.                                                                             | Check that the chain associated with the SDS job exists and is deployed. This code is not returned by the current HTTP handlers.                                                                                                                                                                                                                                                                     |
| CIP-0112 |         500 | Chain failed due to receiving unexpected response from service               | Response captured by one of the service calls has not passed configured validations               | A Service Call response fails a response validation rule. `extra.validationResult` contains the validation error details.                                                                                                                           | Check the **Validation** settings of the Service Call, and check that the service response matches the configured schema or rules.                                                                                                                                                                                                                                                                   |
| CIP-0113 |         500 | Chain execution failed due to reaching execution timeout                     | Chain timeout reached                                                                             | A chain execution exceeds its configured execution timeout.                                                                                                                                                                                         | Check the failed session for slow or heavy calls and elements. Check the chain execution timeout and the timeout settings of its elements.                                                                                                                                                                                                                                                           |
| CIP-0114 |         500 | Chain execution was stopped manually                                         | Chain session was shut down                                                                       | An exchange is terminated from [Live Exchanges](../../03__Admin_Tools/8__Live_Exchanges/readme.md).                                                                                                                                                 | Check which exchange was terminated and whether the caller can repeat the request.                                                                                                                                                                                                                                                                                                                   |

The engine writes the formatted `CIP-xxxx` code to chain logs and application logs according to the
configured logging level and session level.

### CIP Internal REST API

CIP internal REST APIs exposed for use by other cloud services do not return the `CIP-xxxx` chain
error codes described above. Most errors return a service-specific JSON error object, while some
Catalog not-found endpoints return HTTP `404` with an empty body. A request to a deployed chain
continues to use the chain error format.

#### Error Structure

| Field        | Applies to                           | Description                                                                                                                                                                        |
|:-------------|:-------------------------------------|:-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| serviceName  | Catalog, Sessions Management, Engine | Service that produced the error. Catalog uses `Catalog`, Sessions Management uses `Session Management`, and the classic and micro engines use `Engine`.                            |
| errorMessage | Catalog, Sessions Management, Engine | Error message. It can be a business message, a validation message, or a technical exception message.                                                                               |
| errorDate    | Catalog, Sessions Management, Engine | Error timestamp in the `yyyy-MM-dd HH:mm:ss.SSS` format, for example `2026-12-22 10:15:30.123`.                                                                                    |
| stacktrace   | Sessions Management, Engine          | Full exception stack trace when available. When no stack trace is available, it contains `No Stacktrace Available`. Catalog error responses do not include a stack trace field.    |
| details      | Catalog                              | Optional object with additional context. Catalog adds `chainId`, `elementId`, and `elementName` for snapshot creation and template instantiation errors when the element is known. |

The error JSON omits null fields. Catalog uses its primary Jackson mapper with null values excluded,
so `details` is absent when it has no value.

#### Error Sample

Sessions Management error:

```json
{
    "serviceName": "Session Management",
    "errorMessage": "Can't find session by external id adeb82d2-abc1-41e0-b28b-8fae12a06157",
    "stacktrace": "No Stacktrace Available",
    "errorDate": "2023-01-10 06:08:57.168"
}
```

Catalog error:

```json
{
    "serviceName": "Catalog",
    "errorMessage": "Service type is not specified. Expected one of: [INTERNAL, EXTERNAL, IMPLEMENTED]",
    "errorDate": "2026-12-22 10:15:30.123"
}
```

#### Technical Headers

Consider technical headers when you configure a chain, especially when you work with [Headers Modification](../../01__Chains/1__Graph/1__Elements_Library/5__Transformation/3__Headers_Modification/readme.md),
[Mapper](../../01__Chains/1__Graph/1__Elements_Library/5__Transformation/2__Mapper/readme.md),
[Script](../../01__Chains/1__Graph/1__Elements_Library/5__Transformation/1__Script/readme.md), and
[sender elements](../../01__Chains/1__Graph/readme.md#choosing-an-element). Technical headers are
stored in the context and can be restored through the **Propagate context** option on sender
elements that support it.

Values of technical headers can be overridden only in sender elements (except elements that do not
support headers at all) and are not available for modification in transformation elements. When
updating the values, pay attention to the order of elements in the chain and the **Propagate
context** flag. For example, when the option is selected, propagated values in
[Service Call](../../01__Chains/1__Graph/1__Elements_Library/7__Senders/6__Service_Call/readme.md)
override values configured in previous elements, even if those headers were requested to be
removed.

[Retry Session from the Middle](../../05__How_To/5__Retry_A_Session_From_The_Middle/readme.md)
uses the original values of technical headers and passes only those original values during retries.

The list of technical headers is available in the
[core context propagation article](https://github.com/Netcracker/qubership-core-java-libs/blob/main/core-context-propagation/README.md#framework-contexts).

Chain elements can read the incoming `X-Channel-Request-Id` with outbound propagation on or off.
The engine records it in chain logs as `x_channel_request_id`. By default, Core blocks outbound
propagation of `X-Channel-Request-Id`. Core reads the optional header list from the engine's
application configuration at startup. Camel checks the resulting restriction before forwarding the
header. To allow the header, add it to the comma-separated list for that engine and enable
**Propagate context** in the sender.

- Classic engine uses `context.propagation.headers.enable.optional`.
- Micro engine uses `quarkus.context.propagation.headers.enable.optional`.

Remove the header from the effective list to disable outbound propagation. Restart each affected
engine after changing the list.

##### Configure propagation through Consul

Classic engine imports application properties through Spring Cloud Consul. Micro engine imports
them through the Core Consul configuration extension. To set the Core property for one engine, use
its `NAMESPACE` in the Consul KV key and store the list as the key's value. Use
`X-Channel-Request-Id` if you only need to enable this header.

- Classic engine uses `config/<NAMESPACE>/<MICROSERVICE_NAME>/context/propagation/headers/enable/optional`.
  `MICROSERVICE_NAME` defaults to `cip-engine`.
- Micro engine uses `config/<NAMESPACE>/<CLOUD_SERVICE_NAME>/quarkus/context/propagation/headers/enable/optional`.
  Use the `CLOUD_SERVICE_NAME` from the engine's environment.

Use `application` in the service name segment of the key to share a value across a namespace. A
service-specific value takes precedence over the shared value for the same property.

To manage one list for both engine types in a namespace, create the two entries below. Store the
expression as the literal value of the Quarkus key. Quarkus resolves it to the shared list at
startup.

```text
config/<NAMESPACE>/application/context/propagation/headers/enable/optional = X-Channel-Request-Id
config/<NAMESPACE>/application/quarkus/context/propagation/headers/enable/optional = ${context.propagation.headers.enable.optional:}
```

#### Rest API Errors

CIP internal REST APIs do not return the `CIP-xxxx` chain error codes. Most errors return a
service-specific error JSON object and HTTP status.

| Service                    | HTTP status | Typical causes                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                               |
|:---------------------------|------------:|:---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| Catalog                    |         400 | Request validation, bad request or business rule violation, snapshot creation or template instantiation error, deployment processing error, import or environment setup error, import instructions validation error, or a Kube API error. Bean validation errors use `errorMessage` in the form `Invalid request content: [<field> <message>, ...]`.                                                                                                                                                                                                                                         |
| Catalog                    |         403 | The domain type is disabled.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                 |
| Catalog                    |         404 | A service, specification, secured variable, comparison entity, or another requested Catalog entity is not found.<br/><br/> ⚠️ The following Catalog not-found endpoints return HTTP `404` with an empty body instead of the error object: `GET /v1/library/{name}`, `GET /v2/import/{importId}`, `GET /v2/import/status/{importId}`, `GET /v2/import/preview/{importId}/status`, `GET /v3/import/{importId}`, `GET /v1/chains/find-by-element/{elementId}`, `DELETE /v1/chains/{chainId}`, `GET /v1/catalog/mcp-system/{id}`, and `POST /v1/models/deprecated` for an unknown specification. |
| Catalog                    |         409 | An entity already exists, a specification import has a different protocol, or a diagnostic validation is already in progress.                                                                                                                                                                                                                                                                                                                                                                                                                                                                |
| Catalog                    |         410 | The default secret is gone.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                  |
| Catalog                    |         500 | An unexpected internal error, export error, Consul error, secured variables error, or detailed design generation error.                                                                                                                                                                                                                                                                                                                                                                                                                                                                      |
| Catalog                    |         200 | A specification import produces a warning. The warning message is returned in the error body with HTTP `200`.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                |
| Sessions Management        |         400 | Invalid session search or sort request (`SearchException`) or a session import error (`ImportException`).                                                                                                                                                                                                                                                                                                                                                                                                                                                                                    |
| Sessions Management        |         404 | The requested session or element is not found (`SessionsNotFoundException`).                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                 |
| Sessions Management        |         409 | Session import finds duplicate sessions (`ImportConflictException`).                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                         |
| Sessions Management        |         500 | An unexpected error while searching, reading, exporting, or deleting sessions.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                               |
| Engine (classic and micro) |         400 | A constraint violation, Kube API error, or logging masking error on an Engine REST endpoint.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                 |
| Engine (classic and micro) |         404 | The requested entity or chain deployment is not found on the calling engine. For example, a session retry on an engine where the chain is not deployed returns `Engine` error body with `errorMessage`: `Chain <chainId> is not deployed on this engine; can't retry session with id: <sessionId>`.                                                                                                                                                                                                                                                                                          |
| Engine (classic and micro) |         500 | An unexpected error while handling an Engine REST request.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                   |

For example, `POST /api/v1/cip/systems-catalog/systems` without a `type` field returns HTTP `400`
with `serviceName: "Catalog"` and `errorMessage`:

```text
Service type is not specified. Expected one of: [INTERNAL, EXTERNAL, IMPLEMENTED]
```

A search through `POST /v1/catalog/chains/access-control` or `POST /v2/catalog/actions-log` also returns
HTTP `400` when a filter condition is not supported for its column. The `errorMessage` lists the
conditions that the column supports.

Rollout import (`PUT /v3/rollout-import/{snapshotId}`) returns HTTP `202` before the asynchronous
import starts. When the request includes an `X-Callback-Url` header, Catalog sends the final result
to that URL. A failed result has status `Rollout Failed` and an `errors` array whose entries use
these codes:

- `QCP-0000` for an unexpected rollout import error.
- `QCP-0001` for a failed import, including import errors reported for individual chains, services,
  or context services.
- `QCP-0002` for an empty or invalid configuration package.

### Deployment Errors CIP

Deployment errors are reported through the engine deployment state: `status`, `errorMessage`, and
`chainStatusCode`. Log entries use the `CIP-` prefix, while `chainStatusCode` stores the code
without the prefix, for example `7103` or `1500`. The classic engine and micro engine handle
deployment failures differently.

> ℹ️ Predeploy checks verify connectivity and topology before routes start. Runtime Kafka,
> RabbitMQ, and other sender errors follow the chain error rules above.

#### Classic engine

| Code     | Deployment status | Behavior                                                                                                                                                                                       | Typical causes                                                                                                                                                                                                                                                                                                                                                                                                                                                                                         |
|:---------|:------------------|:-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|:---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| CIP-7103 | `PROCESSING`      | The deployment stays in the retry queue, keeps status `PROCESSING`, and stores the latest error in `errorMessage`. The engine retries it at the interval configured by `cip.deployments.retry-delay` (default `30000` ms). Logs contain `CIP-7103`. | A retriable predeploy check failed, a variable could not be resolved, MaaS parameter resolution failed, Groovy script compilation failed because an imported class could not be resolved, the scheduler database was unavailable, the SDS scheduling service was unavailable, or control plane route registration failed.                                                                                                                                                                          |
| CIP-1500 | `FAILED`          | The deployment is marked `FAILED`, stores the error message, and is not retried automatically. Logs contain `CIP-1500`.                                                                     | A non-retriable predeploy check failed, or another exception occurred while processing the deployment. Examples include missing Pub/Sub topic or subscription, missing or invalid mandatory AMQP parameters, a Groovy compilation error other than a class resolution error, or an unexpected deployment error. A `KubeApiException` also marks the deployment `FAILED` and stores `errorMessage`, without assigning a `CIP-` code. |
| CIP-1501 | `FAILED`          | The engine logs `CIP-1501` when it fails to start stored routes during pod startup and sets the deployment status to `FAILED` with `errorMessage` beginning with `Deployment wasn't initialized correctly during pod startup`.                             | The engine failed to resume a deployment after pod startup. Check the engine logs for the startup exception and redeploy the affected chain.                                                                                                                                                                                                                                                                                                                                                           |

Predeploy checks in the classic engine:

| Check                       | Retriable   | Result and checks                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                             |
|:----------------------------|:------------|:--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| Kafka topics and connection | Yes         | The check lists Kafka topics and compares them with the element topics. Messages include `Kafka topics (<topics>) not found, check if this topics exists in kafka` and `Kafka predeploy check is failed. Connection configuration is invalid, topics not found or broker is unavailable`. If listing topics fails with `AuthorizationException`, the engine logs a warning and skips the check. The check is controlled by `cip.camel.component.kafka.predeploy-check-enabled` (default `true`).                                                                                                                                                                                                                                                                                                                                                                                                              |
| RabbitMQ topology           | Yes         | The check runs for every AMQP element regardless of its connection source, **Manual** included, and for the deprecated v1 RabbitMQ Trigger. It opens an AMQP connection and passively checks the exchange for a producer (except the `default` exchange) or each queue for a consumer. A missing exchange or queue produces `AMQP exchange <name> not found, check configuration` or `AMQP queue '<name>' not found, check configuration`; a connection failure produces `Connection configuration is invalid or broker is unavailable`. Queue names are split on commas without trimming, so a space becomes part of the next name. The chain does not create the exchange or queue. Create the missing resource on the broker or through MaaS, and the next retry deploys the chain without a redeploy. The check is controlled by `cip.camel.component.rabbitmq.predeploy-check-enabled` (default `true`). |
| RabbitMQ parameters         | No          | The check rejects missing mandatory parameters with `AMQP mandatory parameters are missing, check configuration` and an invalid address list with `AMQP addresses has invalid format, check configuration`. The missing-parameters error occurs, for example, when `Addresses` or a consumer element's `Queue(s) Name` resolves to an empty value. A snapshot keeps the variable reference, so the element passes the mandatory field check, and the engine substitutes the empty value at deployment. Set the variable in [Variables](../../03__Admin_Tools/2__Variables/readme.md) or replace the reference with a value, then redeploy; the deployment is not retried. These errors mark the deployment `FAILED` with `CIP-1500`. The engine logs `AMQP predeploy check is failed` at error level.                                                                                                         |
| Google Cloud Pub/Sub        | No          | The check verifies the subscription for a Pub/Sub trigger and the topic for a Pub/Sub sender. A failure marks the deployment `FAILED` with `CIP-1500` and the message `Deployment is failed because PubSub predeploy check is failed, subscription or topic is not found in Google Cloud PubSub`. The check is controlled by `cip.camel.component.pubsub.predeploy-check-enabled` (default `true`).                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                           |
| Scheduler database          | Yes         | For a chain with scheduler elements, the check verifies that the Quartz datasource is available. A failure produces `Failed to obtain DB connection for scheduler`.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                           |
| SDS jobs                    | Yes         | When an `SdsService` is available and a chain has an SDS trigger, the check reads the job metadata. A failure produces `Sds trigger predeploy check failed. Please check scheduling-service`.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                 |
| Groovy scripts              | Conditional | A Groovy compilation error whose message contains `unable to resolve class` throws a retriable error with `Failed to compile groovy script.`. Other Groovy compilation errors produce the same message as a non-retriable error and mark the deployment `FAILED` with `CIP-1500`. Check Script imports, shared libraries, and sequential redeployment.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                        |
| MaaS parameters             | Yes         | MaaS resolution errors such as `Failed to get classifier <name> from MaaS.`, `Failed to resolve MaaS parameters: ...`, and `Failed to get rabbitmq vHost from MaaS` are retriable. Check the classifier, namespace, virtual host, and MaaS availability.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                      |
| Variables and routes        | Yes         | An unresolved variable in a chain configuration throws `Couldn't resolve variables. #{<variable>} variable doesn't exist`. A control plane route registration failure is also retriable. Check common and secured variables, the route settings, and control plane availability.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                              |

#### Micro engine

The micro engine runs predeploy checks after route sources load and before the routes start. If a
check fails, `PredeployCheckListener` logs `Predeploy check failed. The engine will not start.` and
aborts engine startup. Kubernetes restarts the pod, and the checks run again. The micro engine does
not keep the deployment in a retry queue with the `PROCESSING` status for a predeploy failure.

The micro engine checks only endpoints named by the route definitions, including `toD` endpoints
whose URI has no `${...}` expression. It applies these checks:

| Check             | Scheme                  | Result and messages                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                             |
|:------------------|:------------------------|:----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| Kafka topics      | `kafka`, `kafka-custom` | Skipped for a topic pattern (`topicIsPattern`). Missing topics produce `Kafka topics (<topics>) not found on brokers <brokers>. Create the topics or change the element.`. Connection or configuration errors produce `Kafka predeploy check failed for brokers <brokers>: connection configuration is invalid or the broker is unavailable. Check the brokers and the security settings of the element.`. If the broker refuses to list topics, the engine logs `Kafka predeploy check skipped: brokers <brokers> refused to list topics` and skips the check. |
| AMQP topology     | `rabbitmq-custom`       | Passively checks each queue for a consumer or the exchange for a producer when the exchange is not the default exchange. Missing resources produce `AMQP queue '<queue>' not found. Declare the queue or change the element.` or `AMQP exchange '<exchange>' not found. Declare the exchange or change the element.`.                                                                                                                                                                                                                                           |
| Pub/Sub resources | `google-pubsub`         | Checks the subscription for a consumer or the topic for a producer. A missing resource produces `Pub/Sub <subscription or topic> '<name>' not found in project '<project>'. Create it or change the element.`. When permission is denied, the engine logs a warning with `Pub/Sub predeploy check skipped: no permission to read` and skips the check.                                                                                                                                                                                                          |

The Kafka, RabbitMQ, and Pub/Sub checks can be disabled with
`CAMEL_KAFKA_PREDEPLOY_CHECK_ENABLED`, `CAMEL_AMQP_PREDEPLOY_CHECK_ENABLED`, and
`CAMEL_PUBSUB_PREDEPLOY_CHECK_ENABLED`.

If a route source fails to load, the micro engine reports the deployment with status `FAILED`,
`chainStatusCode` `1500`, and the source load exception message in `errorMessage`.

## Process Initialization

---

Error details are returned when the API call or deployed chain is invoked. Deployment errors are
available in the engine deployment state and logs.

## Data Storage

---

Errors are recorded in session logs and platform logs according to the chain logging settings and
session level. For details, see [Sessions](../../01__Chains/4__Sessions/readme.md) and
[Platform Logging](../../06__Observability/1__Platform_Logging/readme.md).
