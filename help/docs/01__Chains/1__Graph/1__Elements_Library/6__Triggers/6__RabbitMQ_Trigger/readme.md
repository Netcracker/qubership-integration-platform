# RabbitMQ Trigger
## Description

---
**RabbitMQ Trigger** element allows to integrate the chain with RabbitMQ instance and setup messages consumption from specific queue and exchange.

> ℹ️ According to **Apache Camel** framework, when chain is triggered, system creates **Exchange Object**, that handles input data following the logic, described in respective article: [Apache Camel Context Concept](../../../../../00__Overview/1__Apache_Camel_Context_Concept/readme.md).

## User Interface

---
### "Idempotency" Tab
This tab allows setting idempotent behavior in order to avoid processing of the same message by one consumer (especially relevant for Blue-Green deployment approach). The Exchange which has the same idempotency key is regarded as a duplicate. Duplication check is performing on full idempotency key, which has the following structure:

```text
<idempotency-key> = dupcheck:<context-expression>:<key-expression>
```

where ```<context-expression>``` and ```<key-expression>``` are fully configurable parts (see the table with parameters description below).

> ℹ️ The `<context-expression>` and `<key-expression>` values can be retrieved via system properties **`systemProperty_idempotencyContext`** and **`systemProperty_idempotencyKey`**, respectively.

The following parameters are available on the tab:
- **Enabled** checkbox - main parameter, which defines whether idempotency will be applied (checked) for trigger or not. Default value: unchecked. If checked, the following set of parameters becomes editable:

| Parameter                     | Mandatory | Data Type | Description                                                                                                                                                                                                                                                                                                                                                                                                             | Sample                        |
|-------------------------------|:----------|:----------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|-------------------------------|
| Context expression            | M         | String    | Field should contain some meaningful value that is unique across all the other chains. Supports Camel Simple language. For example, you may use: <ul><li>`<queue>`</li><li>`<classifier> + <queue>`, etc.</li></ul>                                                                                                                                                                                                     | command.queue                 |
| Key expression                | M         | String    | Free text field that supports Camel Simple language. Key examples:<ul><li>From message header: `${header.header_name}`</li><li>From message body part: `${jq('.field_name')}`, `${jsonpath('$.field_name')}`, `${xpath('/root/field_name/text()')}`</li></ul>                                                                                                                                                           | `${jsonpath('$.id')}`         |
| Key expiration time (seconds) | O         | String    | Specifies time in seconds after which idempotency key will be expired<br>**Default value:** 600<br><br>ℹ️ The Key expiration time (seconds) value can be retrieved via system property **`systemProperty_keyExpiry`**.                                                                                                                                                                                                  | 600                           |
| Action on duplicate           | M         | List      | Defines action that should be performed in case of key duplication detected. Possible values:<ul><li>*Ignore* - stop session and do not process the call</li><li>*Throw exception* - raise exception and stop call processing</li><li>*Execute subchain* - call selected chain via Chain Trigger. In case this option has been chosen, two more parameters (below in the table) becomes visible and editable.</li></ul> | Throw exception               |
| Chain trigger                 | C         | List      | Dropdown list, that contains all chains with [Chain Trigger](../../6__Triggers/2__Chain_Trigger/readme.md) elements. Select one which has to be triggered in case of idempotency key duplication.<br><br>Visible only if **"Action on duplicate"** is *"Execute subchain"*.                                                                                                                                             | Idempotency handling subchain |
| Chain call timeout (ms)       | C         | String    | Timeout in milliseconds for calling the chain with [Chain Trigger](../../6__Triggers/2__Chain_Trigger/readme.md) element. If timeout is reached, session will fail. When left blank, default value will be applied.<br>**Default value:** 30000<br><br>Visible only if **"Action on duplicate"** is *"Execute subchain"*.                                                                                               | 30000                         |

### "Parameters" Tab
- **"Manual"** connection source type

| Parameter     | Mandatory | Data Type | Description                                                                                                                                                             | Sample                           |
|---------------|:----------|:----------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------|----------------------------------|
| Queue(s) Name | M         | String    | Name of the queue(s), from where system will consume messages. Separate multiple queues with a comma and no spaces: a space becomes part of the queue name.              | command.queue                    |
| Addresses     | M         | String    | Use the RabbitMQ broker address and AMQP port reachable from the engine.                                                                                                | `<broker-host>:<messaging-port>` |
| Username      | O         | String    | Username value, required for authenticated access. To avoid security issues, suggest utilizing a reference to respective secured variable, that holds a username value. | N/A                              |
| Password      | O         | String    | Password value, required for authenticated access. To avoid security issues, suggest utilizing a reference to respective secured variable, that holds a password value. | N/A                              |
| Virtual host  | O         | String    | The RabbitMQ virtual host to connect to.<br>**Default value:** /                                                                                                        | /                                |
| SSL protocol  | O         | String    | The TLS protocol for the broker connection. Enter `true` to use the client's default protocol. Leave the field blank to connect without TLS.                            | TLSv1.2                          |
| Exchange Name | M         | String    | The exchange the queue is bound to. Messages are consumed from **Queue(s) Name**.<br>**Default value:** default                                                         | logs                             |
| Routing Key   | O         | String    | The routing key that binds the queue to the exchange.                                                                                                                   | rkey-1                           |

- **"MaaS"** connection source type

| Parameter                  | Mandatory | Data Type | Description                                                                                                                                                                                                                                                        | Sample        |
|----------------------------|:----------|:----------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|---------------|
| Vhost MaaS Classifier Name | M         | String    | Vhost classifier name.<br>**Default value:** public.                                                                                                                                                                                                               | public        |
| Classifier Namespace       | O         | String    | Specifies classifier namespace, that shall be used instead of default one. If left empty, default namespace will be utilized. Only works, when MaaS has a security permission rule to access a different namespace.                                                | newNamespace  |
| Exchange Name              | M         | String    | The exchange the queue is bound to. Messages are consumed from **Queue(s) Name**.<br>**Default value:** default                                                                                                                                                    | logs          |
| Queue(s) Name              | M         | String    | Name of the queue(s), from where system will consume messages. When entered data is missing in MaaS, system shows warning icon with respective "tip" message. Separate multiple queues with a comma and no spaces: a space becomes part of the queue name.         | command.queue |
| Routing Key                | O         | String    | The routing key that binds the queue to the exchange.                                                                                                                                                                                                              | rkey1         |

The following parameters are common for all cases:

| Parameter                 | Mandatory | Data Type | Description                                                                                                                                                                                                                                                                                                                                                                               | Sample                                                |
|---------------------------|:----------|:----------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|-------------------------------------------------------|
| Acknowledge Mode          | M         | List      | Controls the way the acknowledge is being sent. <ul><li>NONE - no acknowledgment will be sent.</li><li>MANUAL - system will send an acknowledgment (ack) or negative acknowledgment (nack) immediately after receiving the message.</li><li>AUTO - normal or negative acknowledgment will be sent only when chain finishes and system operates normally.</li></ul>**Default value:** AUTO | N/A                                                   |
| Exchange Type             | O         | List      | The type the exchange is declared with, such as direct or topic. Enum values: <ul><li>direct</li><li>fanout</li><li>headers</li><li>topic</li></ul>**Default value:** direct                                                                                                                                                                                                              | direct                                                |
| Dead Letter Exchange      | O         | String    | The exchange rejected messages are routed to.                                                                                                                                                                                                                                                                                                                                             | x-dead-letter-exchange                                |
| Dead Letter Exchange Type | O         | List      | The type the dead letter exchange is declared with. Enum values:<ul><li>direct</li><li>fanout</li><li>headers</li><li>topic</li></ul>**Default value:** direct                                                                                                                                                                                                                            | direct                                                |
| Dead Letter Queue         | O         | String    | The queue rejected messages are routed to.                                                                                                                                                                                                                                                                                                                                                | basic.queue                                           |
| Dead Letter Routing Key   | O         | String    | The routing key that binds the dead letter queue to the dead letter exchange.                                                                                                                                                                                                                                                                                                             | dlrkey1                                               |
| Name                      | M         | String    | Name of the element.                                                                                                                                                                                                                                                                                                                                                                      | RabbitMQ Trigger                                      |
| Description               | O         | String    | Free text field, that contains description of the element.                                                                                                                                                                                                                                                                                                                                | Trigger consumes notification requests from the queue |

> ℹ️ **Notes:**
>
> - The chain does not create the exchange, the queue, or their bindings. **Exchange Name**, **Routing Key**, **Exchange Type**, and the four **Dead Letter** parameters describe a topology that MaaS or a broker administrator declares, and the chain applies none of them to the broker.
> - Dead lettering is an argument of the queue. To dead-letter rejected messages, declare the queue with it through MaaS or on the broker.
> - Before deploying, the engine checks that each queue in **Queue(s) Name** exists. A deployment whose queue is missing stays in **Progressing** and is retried until the queue appears.

## Constraints

---
Can't set input dependency to this element.
