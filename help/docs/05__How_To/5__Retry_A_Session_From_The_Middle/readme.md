# Retry Session from the Middle

## Description

---

### Overview

Cloud integration Platform provides an ability to restart integration flow from predefined point (point should be defined in design time). Restart is available only if chain session was not completed normally. Process details are illustrated on the diagrams below.

### Normal Flow

![Normal Flow](img/retry_nornal_flow.svg)

The 1st diagram shows the case when the session of CIP chain *xyz* was completed without errors. There are 2 configured places of restart, or [Checkpoint](../../01__Chains/1__Graph/1__Elements_Library/3__Composite_Triggers/1__Checkpoint/readme.md)s (*Checkpoint 123* and *Checkpoint 456*) from which chain session can be restarted. When the chain session passing any checkpoint:

- session context (headers, body, properties) will be saved to Engine domain database - **Persistent layer.**
- In case of payload logging is enabled, the event about passing the safe point will be logged to Graylog - **Logging layer**.
- In case of producing DPT event is enabled for chain, the "checkpoint passed" event will be sent to **DPT.**

### Error Happened

![Error Happened](img/error_happened.svg)

The 2nd diagram shows the failed chain processing in the middle. For this case except the mentioned actions from the 1st diagram CIP perform:

- logging of error with the last passed checkpoint URL
- In case of enabled producing DPT - sending the **"error happened"** event to DPT.

### Restart Flow

![Restart Flow](img/retry_flow.svg)

The 3rd diagram shows process of session retry by support team from *Checkpoint 123*. The session context will be restored and used for the further steps of retry flow.

> ℹ️
> Constraints
>
> - While retrying failed synchronous calls, resulted chain response won't go to the system that initially made a request, as the system has already received synchronous response when initial session failed.
> - Checkpoint data for completed sessions is not needed anymore and will be removed.
> - Checkpoint data for failed sessions should be stored according to configurable policy.
> - Retry session in case of successful completion will remove original session checkpoint data to minimize storage size.
> - Checkpoint shouldn't be placed in alternative branches (routing) because CIP is not able to store full context in this case.
> - In case checkpoint have more than one input flow only the session context from lastly added one will be stored.
> - Header ***TraceMe*** (allows full logging of session data regardless of deployment configuration)is available for checkpoint triggering endpoint.
> - Triggering of checkpoints is available only for consumers with the **`ROLE_CIP_SESSION_RETRY`** or **`ROLE_M2M`** access role.
> - When the retry will be initiated, new exchange property ***checkpointOriginalSessionId*** with id of failed session will be created.
> - Checkpoint cannot be processed within the sub-chain (chain with start element [Chain Trigger](../../01__Chains/1__Graph/1__Elements_Library/6__Triggers/2__Chain_Trigger/readme.md)).
> - Checkpoint cannot be processed within the [Loop](../../01__Chains/1__Graph/1__Elements_Library/1__Routing/8__Loop/readme.md) element.
> - Retry mechanism restores objects of the original classes if these classes implement **serializable interface**, for example: public class **ObjectNode** implements **java.io.Serializable** {...}.
> - Properties of object type won't be restored as part of Retry process, if the classes for such properties were defined via scripts.
> - An engine domain accepts a retry request only for a chain that is deployed on that domain. Otherwise it responds with HTTP 404 and the message `Chain <chainId> is not deployed on this engine; can't retry session with id: <sessionId>` The micro-engine applies this check to retry from the last checkpoint and to retry from a specific checkpoint, while the classic engine applies it to retry from the last checkpoint only.

## Process Initialization

---

Retry session from the middle can be triggered by event to dedicated Kafka topic (see [Retry events from DPT (via Kafka)](../6__Retry_Events_From_DPT_Via_Kafka/readme.md)) the particular endpoint or via session tab (under the [chain](../../01__Chains/4__Sessions/readme.md), and [Sessions](../../03__Admin_Tools/5__Sessions/readme.md)).

> ℹ️ When retrying a failed session (via  [Retry events from DPT (via Kafka)](../6__Retry_Events_From_DPT_Via_Kafka/readme.md)) or a specific HTTP endpoint, you can ensure idempotent behavior by using the `"x-idempotency-key"` header. A retry request with a unique header value will be logged (processed) under the original session in the UI. Any duplicate retry request that carries an identical `"x-idempotency-key"` will not be processes.

## User Interface

---

In the chain [Graph](../../01__Chains/1__Graph/readme.md) user can configure safe point by adding to the chain graph [Checkpoint](../../01__Chains/1__Graph/1__Elements_Library/3__Composite_Triggers/1__Checkpoint/readme.md) element.

## Data Storage

---

CIP operates with the next data types:

- session context of the last element for checkpoint (headers, body, properties) is stored to PostgreSQL.

## Configuration

---

To configure the retry session in the middle, the next steps should be done:

1. Set environment variables before CIP installation to configure cleanup policy for checkpoints and error session. Details are available in [Retention setting](../../08__Features/3__Retention_Settings/readme.md).
2. After CIP installation add [Checkpoint](../../01__Chains/1__Graph/1__Elements_Library/3__Composite_Triggers/1__Checkpoint/readme.md) to the chain graph and deploy chain.
3. Set access role **ROLE\_CIP\_SESSION\_RETRY** for the API consumer.
