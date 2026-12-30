# Sessions

> ⛔️ This functionality is not available via the VS Code Extension.

## Description

---
In order to have a full picture of processed sessions, the Cloud Integration Platform provides a specialized window **"Sessions"**. By operating with the window, user or admin are able to view every logged session and search for the specific one.

## Process Initialization

---

Functionality is available by navigating to **Admin Tools → Sessions** window. Only logged session are going to be available for user. Please ensure that all [logging configuration steps](../../01__Chains/5__Logging/readme.md) are done, if it is expected to use this window.

## User Interface

---
> ⚠️ If the Engine passes session data to OpenSearch through an in-memory queue instead of Kafka, the page shows the alert _**"In-memory sessions queue is configured in this environment. Please configure kafka sessions streaming."**_ above the table. The [Sessions](../../01__Chains/4__Sessions/readme.md) tab of a chain does not show this alert.
>
> To switch to Kafka, follow the steps in [Configuration](#configuration).

### Sessions Table View
Table contains sessions, aggregated by correlation identifier, if it is available, and by parent session identifier for retry cases. Next columns and elements are available for the table:
- **ID** - generated session UUID. The parameter value is clickable.
- **Chain** - reference to the related chain.
- **Status** - status of the session completing. Possible values:
  - 🟢 _**Completed Normally**_ - session has been completed without issues.
  - 🔴 _**Completed with Errors**_ - session failed. Error details are available on tab "Errors" under failed session element.
  - 🟡 _**Completed With Warnings**_ - session has been completed with warnings or exceptions, successfully handled within proper elements, such as try-catch-finally, etc. Error details are also available on tab "Errors" under failed session element.
  - 🔵 _**In Progress**_ - session is in progress. Finalized status will be available in some time.
  - ⚫ _**Cancelled Or Unknown**_ - session processing has been interrupted by chain itself. For example, this status might indicate that one of the Split element branches failed while this element has option "Stop On Exception" selected, which caused interruption of all other branches.
- **Start Time** - start datetime of the session.
- **Finish Time** - finish datetime of the session.
- **Session level** - shows level of logging for specific session.
- **Duration** - shows 2 time values: 1st one is a duration of synchronous main session thread, 2nd one (in brackets) is summary duration of all synchronous and asynchronous threads. In case value is more than 1 second, it will be displayed in seconds, otherwise in milliseconds.
- **Snapshot** - snapshot version of deployment.
- **Engine** - name of the session engine domain with pod address (without port) in parentheses.

**Status** values already stored before an engine upgrade remain unchanged. The engine does not recalculate them.

**Control panel**

At the top of the table the following options are available:
  - **Search sessions** - search box, provides ability to find a session by its exact ID, or session(s) by text in the body, headers, exchange properties, or technical context.
  > ℹ️ When searching for long or complex entity name, please consider specifying its **full name** or **first part of the name** for proper search result.
  - ![filter](img/filter.svg) - opens the **Filter** dialog. You can filter sessions by **Chain**, **Status**, **Start Time**, **Finish Time**, and **Engine**.
  - ![Settings|20](img/setting.svg)- opens pop-up with table properties that allows to adjust visibility and sequence of columns except **ID**.
  - ![Delete|20](img/delete.svg) - deletes selected session(s).
  - ![Download|20](img/cloud-download.svg) - exports selected sessions.
  - ![Upload|20](img/cloud-upload.svg) - opens pop-up for session import.
  - ![Refresh|20](img/sync.svg) - refreshes session table.

> ℹ️ Imported sessions will be highlighted in the table. For such sessions, references to the chain and chain elements won't be available.

### Session View
Click **Session ID value** in the respective row of sessions table to see the list of logged chain's elements, that are related to the same session. To expand or collapse compound element simply click the element itself or use ![20](img/right.svg) button to expand/collapse all elements at once. Next columns and elements are available for the table:
- **Element Name** - name of the element, participated in the processing. Click ![Link|20](img/link.svg) to open chain element and respective tab in the chain graph. Reference to the [Chain Call](../../01__Chains/1__Graph/1__Elements_Library/1__Routing/6__Chain_Call/readme.md) will open related chain graph instead of chain element.
- **Status** - processing status.
- **Duration** - processing duration in milliseconds.
- **Start Time** - processing start datetime.
- **Finish Time** - processing end datetime.
- **Element Type** - type of the element, according to the library of elements.

**Control panel**
- **Search session elements** - search box, provides ability to find particular session element by body/header/property field name or value.
- ![Settings|20](img/setting.svg)- opens pop-up with table properties that allows to adjust visibility and sequence of columns except **ID**.
- ![column-height](img/column-height.svg) - expand all session elements.
- ![vertical-align-middle](img/vertical-align-middle.svg) - collapse all session elements.
- ![Download|20](img/cloud-download.svg) - exports selected sessions.

### Session's element view
Click element's name to open additional window with detailed element's information, including its state before and after it has been executed. For convenient navigation between elements, use "**Next**" and "**Previous**" buttons.
Next information is available, when element's name clicked and window with its details presented:
- **Name** - full name of the session element or its sub-operation. Click ![Link|20](img/link.svg) to open chain element and respective tab in the chain graph. Reference to the [Chain Call](../../01__Chains/1__Graph/1__Elements_Library/1__Routing/6__Chain_Call/readme.md) will open related chain graph instead of chain element.
- **Previous/Next** buttons - navigation buttons, that allow to open previous or next session element.
- **Body** tab - contains before/after states of request body, participated in the processing.  Slider **"View diff"** highlights payloads differences.
- **Headers** tab - contains the list of headers and their before/after values.
    > ℹ️ For **HTTP Sender** and **Service Call** header **"CamelHttpUri"** will contain full URI, with resource and query parameters in it.
- **Exchange properties** tab - contains list of exchange properties. There are specific properties, available for failed elements in sessions, please refer to the [Building Logic Around Failed Elements](../../05__How_To/1__Build_Logic_Around_Failed_Elements/readme.md) article for more details.
- **Technical context** tab - contains the list of context headers, that has been received by the chain.

There is also "**Only modified**" switch, available for "**Headers**", "**Exchange properties**" and "**Technical context**" tabs, that could be used to only show records that were modified during the processing.

### Retry Session
To retry any session, find it in the table and click retry ![Redo|20](img/redo.svg) button. Retry can only be performed if at least one [Checkpoint](../../01__Chains/1__Graph/1__Elements_Library/3__Composite_Triggers/1__Checkpoint/readme.md) element was configured in the chain at the time of session failure.

### Export Session(s)
To export session(s) to a **JSON** file, please mark all required sessions via checkbox and click **Export** button ![Download](img/cloud-download.svg). Export is also possible from sessions details window, where all session's steps are presented.

### Import Session(s)
To import session(s), please click ![Upload|20](img/cloud-upload.svg). Imported sessions will be available for view in read-only mode without ability to navigate to the exact elements.

### Delete Session(s)
To delete sessions, select their checkboxes, click **Delete** ![Delete|20](img/delete.svg), and confirm. CIP deletes only the selected sessions, then reloads the table and clears the selection. The checkbox in the table header selects only the sessions loaded so far, not those that load as you scroll further.

> ⚠️ Changing the search or filters doesn't clear the selection, so **Delete** and **Export** can include sessions that the table no longer shows. To clear the selection, click **Refresh** ![Refresh|20](img/sync.svg).

## Data Storage

---

For how session logs are stored, see [Platform Logging](../../06__Observability/1__Platform_Logging/readme.md#data-storage).

## Configuration

---

Session logs are being captured as per [logging settings](../../01__Chains/5__Logging/readme.md).

**Kafka streaming of sessions** is switched on in the Engine and Micro-Engine with the parameters below. The Engine reads these parameters at startup. The Micro-Engine reads `OPENSEARCH_KAFKA_ENABLED` when the application is built. The broker and topic settings apply to standalone session writers; a standalone Micro-Engine also requires the channel configuration shown below.

| Environment Parameter                 | Mandatory | Default Value | Description                                                                                                                                                                                                                                                                           |
|:--------------------------------------|:----------|:--------------|:--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| OPENSEARCH\_KAFKA\_ENABLED            | O         | false         | When `true`, the Engine sends session elements to the Kafka topic instead of writing them to OpenSearch. When `false`, the Engine writes them to OpenSearch directly, through an in-memory queue.<br><br>ℹ️ For the Micro-Engine, `OPENSEARCH_KAFKA_ENABLED` is a build-time setting. |
| OPENSEARCH\_KAFKA\_BOOTSTRAP\_SERVERS | O         | kafka:9092    | Kafka bootstrap servers for the standalone session writer.                                                                                                                                                                                                                            |
| OPENSEARCH\_KAFKA\_TOPIC              | O         | elements      | Kafka topic that receives session data from the standalone session writer.                                                                                                                                                                                                            |

**For a standalone Micro-Engine in production**, configure the outgoing `sessions` channel in the application configuration. The following example uses `application.properties` format and binds the channel to the broker and topic parameters above:

```properties
mp.messaging.outgoing.sessions.enabled=true
mp.messaging.outgoing.sessions.connector=smallrye-kafka
mp.messaging.outgoing.sessions.bootstrap.servers=${cip.opensearch.kafka-client.bootstrap-servers}
mp.messaging.outgoing.sessions.topic=${cip.opensearch.kafka-client.topic}
mp.messaging.outgoing.sessions.value.serializer=io.quarkus.kafka.client.serialization.ObjectMapperSerializer
```

The built-in broker and topic bindings exist only in `application-development.yml`. Setting `OPENSEARCH_KAFKA_BOOTSTRAP_SERVERS` and `OPENSEARCH_KAFKA_TOPIC` alone does not configure the production channel.

**For MaaS-backed session writers**, identify the destination through MaaS before enabling streaming:

- **Engine:** inspect the MaaS producer definition selected by `cip.opensearch.kafka-client.maas-producer-name` (default `opensearch-kafka-producer`) to identify its broker and topic.
- **Micro-Engine:** resolve the topic through MaaS using the configured classifier. Its name is set by `OPENSEARCH_KAFKA_MAAS_CLASSIFIER_NAME` (default `opensearch.sessions.queue`), and its namespace comes from `cloud.microservice.namespace`. When `OPENSEARCH_KAFKA_MAAS_CLASSIFIER_IS_TENANT=true`, the classifier also includes `tenant.default.id`. Use the broker connection and physical topic name returned by MaaS.

> ⚠️ With Kafka streaming enabled, the Engine and Micro-Engine send session elements to Kafka instead of writing them to OpenSearch. The **Sessions** pages read sessions only from OpenSearch. Before enabling streaming, make sure that:
>
> - a consumer reads from the same broker and topic as the session writer and indexes session elements into OpenSearch (CIP does not include one);
> - the destination topic exists in Kafka (standalone session writers do not create it).
>
> For MaaS-backed writers, use the resolved MaaS destination for these checks; `OPENSEARCH_KAFKA_TOPIC` does not select that destination.
>
> Without the consumer, new sessions do not appear on the **Sessions** pages.

To stream sessions through Kafka and remove the warning from the **Sessions** page:

1. Set `OPENSEARCH_KAFKA_ENABLED` to `true`.
2. Set `opensearchKafkaEnabled` to `true` in the UI configuration, in one of these places:
   - the `config.json` file served with the UI;
   - the `window.CIP_UI_CONFIG` object;
   - the `VITE_OPENSEARCH_KAFKA_ENABLED=true` variable when the UI is built.

> ℹ️ Step 2 is always needed. The UI does not take the value from the Engine, so with only step 1 done the warning is still shown.
