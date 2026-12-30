# PubSub Trigger

## Description

---
**Google PubSub** element allows to integrate the chain with **Cloud Pub/Sub Infrastructure** via utilizing **Google Cloud Java Client** and read the messages from the specified subscription.

> ℹ️ According to **Apache Camel** framework, when chain is triggered, system creates **Exchange Object**, that handles input data following the logic, described in respective article: [Apache Camel Context Concept](../../../../../00__Overview/1__Apache_Camel_Context_Concept/readme.md).

### Streaming subscriber recovery

When the streaming subscriber of a deployed Pub/Sub trigger fails, the engine logs an error with the subscription name and the retry delay in milliseconds. The engine then waits 10 seconds before creating a new subscriber. The chain stays deployed. If the subscription was deleted, recreate it in Google Cloud Pub/Sub; the next successful attempt resumes consuming messages. Stopping the chain interrupts the wait.

## User Interface

---
### "Idempotency" Tab
This tab allows setting idempotent behavior in order to avoid processing of the same message by one consumer (especially relevant for Blue-Green deployment approach). The Exchange which has the same idempotency key is regarded as a duplicate. Duplication check is performed on the full idempotency key, which has the following structure:

```text
<idempotency-key> = <context-expression>:<key-expression>
```

where ```<context-expression>``` and ```<key-expression>``` are fully configurable parts (see the table with parameters description below).

> ℹ️ The `<context-expression>` and `<key-expression>` values can be retrieved via system properties **`systemProperty_idempotencyContext`** and **`systemProperty_idempotencyKey`**, respectively.

The following parameters are available on the tab:
- **Enabled** checkbox - main parameter, which defines whether idempotency will be applied (checked) for trigger or not. Default value: unchecked. If checked, the following set of parameters becomes editable:

| Parameter                     | Mandatory | Data Type | Description                                                                                                                                                                                                                                                                                                                                                                                                             | Sample                        |
|-------------------------------|:----------|:----------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|-------------------------------|
| Context expression            | M         | String    | Field should contain some meaningful value that is unique across all the other chains. Supports Camel Simple language. For example, you may use `<project id> + <destination name>`.                                                                                                                                                                                                                                    | sandbox-subscriptionName      |
| Key expression                | M         | String    | Free text field that supports Camel Simple language. Key examples:<ul><li>From message header: `${header.header_name}`</li><li>From message body part: `${jq('.field_name')}`, `${jsonpath('$.field_name')}`, `${xpath('/root/field_name/text()')}`</li></ul>                                                                                                                                                           | `${jsonpath('$.id')}`         |
| Key expiration time (seconds) | O         | String    | Specifies time in seconds after which idempotency key will be expired<br>**Default value:** 600<br><br>ℹ️ The Key expiration time (seconds) value can be retrieved via system property **`systemProperty_keyExpiry`**.                                                                                                                                                                                                  | 600                           |
| Action on duplicate           | M         | List      | Defines action that should be performed in case of key duplication detected. Possible values:<ul><li>*Ignore* - stop session and do not process the call</li><li>*Throw exception* - raise exception and stop call processing</li><li>*Execute subchain* - call selected chain via Chain Trigger. In case this option has been chosen, two more parameters (below in the table) becomes visible and editable.</li></ul> | Throw exception               |
| Chain trigger                 | C         | List      | Dropdown list, that contains all chains with [Chain Trigger](../../6__Triggers/2__Chain_Trigger/readme.md) elements. Select one which has to be triggered in case of idempotency key duplication.<br><br>Visible only if **"Action on duplicate"** is *"Execute subchain"*.                                                                                                                                             | Idempotency handling subchain |
| Chain call timeout (ms)       | C         | String    | Timeout in milliseconds for calling the chain with [Chain Trigger](../../6__Triggers/2__Chain_Trigger/readme.md) element. If timeout is reached, session will fail. When left blank, default value will be applied.<br>**Default value:** 30000<br><br>Visible only if **"Action on duplicate"** is *"Execute subchain"*.                                                                                               | 30000                         |

### "Parameters" Tab
| Parameter             | Mandatory | Data Type | Description                                                                                                                                                                                                                                                                                                                           | Sample                                                            |
|-----------------------|-----------|-----------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|-------------------------------------------------------------------|
| Project id            | M         | String    | Google Cloud PubSub Project Identifier.                                                                                                                                                                                                                                                                                               | sandbox                                                           |
| Destination name      | M         | String    | Specifies the name of the source subscription.                                                                                                                                                                                                                                                                                        | subscriptionName                                                  |
| Service account key   | M         | String    | Specifies the service account key used as credentials for the PubSub subscriber.<br><br>ℹ️ The value must be a base64-encoded JSON file.                                                                                                                                                                                              | #{pubsub_key}                                                     |
| Max messages per poll | O         | String    | Specifies the maximum number of messages to receive from the server in a single synchronous pull request.<br>**Default:** 1                                                                                                                                                                                                           | 1                                                                 |
| Retryable error codes | O         | List      | Error codes to retry on a synchronous pull, in addition to the ones that the Pub/Sub client library already retries (`ABORTED`, `UNAVAILABLE`, and `UNKNOWN`). Possible values: <ul><li>ABORTED</li><li>CANCELLED</li><li>DEADLINE_EXCEEDED</li><li>INTERNAL</li><li>RESOURCE_EXHAUSTED</li><li>UNKNOWN</li><li>UNAVAILABLE</li></ul> | CANCELLED                                                         |
| Ack mode              | M         | List      | Possible values:<ul><li>AUTO  - Exchange gets ack’ed/nack’ed on completion.</li><li>NONE - Downstream process has to ack/nack explicitly.</li></ul>**Default:** AUTO                                                                                                                                                                  | AUTO                                                              |
| Name                  | M         | String    | Name of the element.                                                                                                                                                                                                                                                                                                                  | PubSub Trigger                                                    |
| Description           | O         | String    | Free text field, that contains description of the element.                                                                                                                                                                                                                                                                            | Triggers the chain when message is received from the subscription |

> ℹ️ **Notes:**
>
> - The chain does not create the Pub/Sub subscription. Create the subscription in Google Cloud Pub/Sub before you deploy the chain; the [predeploy check](../../../../../07__Troubleshooting/1__Error_Reference/readme.md#deployment-errors-cip) verifies that it exists.
> - The trigger uses streaming pull. **Max messages per poll** and **Retryable error codes** apply only to synchronous pull and do not affect streaming consumption.

## Constraints

---
Can't set input dependency to element.
