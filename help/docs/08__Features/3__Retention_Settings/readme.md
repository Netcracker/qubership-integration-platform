# Retention Settings

## Description

---

### Overview

To avoid extreme space consumptions and be able to follow customer-specific retention policies,Cloud Integration Platform provides instruments to properly configure cleanup actions for next data:

- Sessions
- Action Logs
- Checkpoints
- Snapshots
- Context Records
- Idempotency Records
- Import Sessions

Settings must be specified for configuring either via Consul or via Environment parameters. Please refer to the specialized section below for parameters details.

> ℹ️ The Consul parameters of the engine start with `cip.`. The engine still reads a Consul key that starts with the former `qip.` prefix, for example `qip.opensearch.rollover.min_index_age`.

### Sessions Retention

---

[**Sessions**](../../03__Admin_Tools/5__Sessions/readme.md) data is managed via [Index State Management (ISM)](https://docs.opensearch.org/latest/im-plugin/ism/index/) policy (specifically via "[opensearch-index-management](https://docs.opensearch.org/latest/install-and-configure/plugins/)" plugin). Policy start is being controlled by [plugins.index\_state\_management.job\_interval](https://docs.opensearch.org/latest/im-plugin/ism/settings/) parameter, also provided as OOB OpenSearch functionality.

![Sessions retention policy](img/sessions_policy.svg)

> ℹ️ The engine updates the session index template at startup. OpenSearch cannot change the mapping of an existing index, so older indices keep their previous mapping until the retention policy rotates them out and deletes them. Searches that depend on a newer mapping can miss documents in older indices.

Please refer to the detailed description of parameters, involved in session index control:

| Consul Parameter                                       | Mandatory | CIP Microservice                  | Default Value | Description                                                                                                                                                                                                                                                                                                                                                                                                                                                                  | Sample |
|:-------------------------------------------------------|:----------|:----------------------------------|:--------------|:-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|:-------|
| cip.opensearch.rollover.min\_index\_age                | O         | cloud-integration-platform-engine | 1d            | Index will be rotated, when current age (period between index creation and current moment) of it meets specified value. <br/> Supported units: <br/>- d (days),<br>- h (hours),<br>- m (minutes),<br>- s (seconds),<br>- ms (milliseconds)<br>- micros (microseconds) When left blank or not specified - default value is going to be applied. <br/> OpenSearch parameter: [min\_index\_age](https://docs.opensearch.org/latest/im-plugin/ism/policies-operations/#rollover) | 12h    |
| cip.opensearch.rollover.min\_index\_size               | O         | cloud-integration-platform-engine |               | Index will be rotated, when current total size of it meets specified value. <br/> Supported units: <br/>- kb (kilobytes),<br>- mb (megabytes),<br>- gb (gigabytes),<br>- tb (terabytes),<br>- pb (petabytes) OpenSearch parameter: [min\_size](https://docs.opensearch.org/latest/im-plugin/ism/policies-operations/#rollover)                                                                                                                                               | 1gb    |
| cip.opensearch.rollover.min\_rollover\_age\_to\_delete | O         | cloud-integration-platform-engine | 14d           | Previous (rotated) indices will be cleared out, when their age (period between rotation and current moment) meets specified value. <br/> When left blank or not specified - default value is going to be applied. <br/> OpenSearch parameter: [min\_rollover\_age](https://docs.opensearch.org/latest/im-plugin/ism/policies/#transitions)                                                                                                                                   | 7d     |

> ℹ️ Please pay attention to the value, specified for "plugins.index\_state\_management.job\_interval" parameter, as it might collide with the settings above (e.g. if job interval value is higher than "OPENSEARCH\_ROLLOVER\_MIN\_INDEX\_AGE" or "OPENSEARCH\_ROLLOVER\_MIN\_AGE\_TO\_DELETE", then it will lead to the policy logic delay).

### Checkpoint Retention

---

Cloud integration platform allows to configure proper retention logic for [**Checkpoints**](../../01__Chains/1__Graph/1__Elements_Library/3__Composite_Triggers/1__Checkpoint/readme.md) via next parameters, that shall be specified during deployment:

| Consul Parameter                          | Mandatory   | CIP Microservice                  | Default Value   | Description                                                               | Sample                                                                                |
|:------------------------------------------|:------------|:----------------------------------|:----------------|:--------------------------------------------------------------------------|:--------------------------------------------------------------------------------------|
| cip.sessions.checkpoints.cleanup.interval | O           | cloud-integration-platform-engine | 14 days         | Checkpoints sessions and checkpoints older than interval will be deleted. | **Days**:  ```7 days``` <br/>  **Years, Months, Days**:  ```2 years 3 month 2 days``` |
| cip.sessions.checkpoints.cleanup.cron     | O           | cloud-integration-platform-engine | 0 0 0 ? \* SAT  | When to run the checkpoint cleanup task. Accepts quartz cron expression.  | **Run at 10:00 each Friday**:  ```java<br/>0 0 10 ? * SAT<br/>```                     |

### Action Logs Retention

---

Cloud integration platform allows to configure proper retention logic for [**Action Logs**](../../03__Admin_Tools/3__Audit/readme.md) via next parameters, that shall be specified during deployment:

| Consul Parameter                 | Mandatory | CIP Microservice                   | Default Value  | Description                                                                                                   | Sample                                                                                |
|:---------------------------------|:----------|:-----------------------------------|:---------------|:--------------------------------------------------------------------------------------------------------------|:--------------------------------------------------------------------------------------|
| cip.actions-log.cleanup.interval | O         | cloud-integration-platform-catalog | 14 days        | Action logs (audit) older than interval will be deleted. Shall contain combination of years, months and days. | **Days**:  ```7 days``` <br/>  **Years, Months, Days**:  ```2 years 3 month 2 days``` |
| cip.actions-log.cleanup.cron     | O         | cloud-integration-platform-catalog | 0 0 0 ? \* SAT | When to run action logs (audit) cleanup task. Accepts quartz cron expression.                                 | **Run at 10:00 each Friday**: ```0 0 10 ? * SAT```                                    |

### DPT Kafka Topics Retention

Cloud integration platform allows to configure proper retention logic forKafka topics,related to [DPT events](../../06__Observability/1__Platform_Logging/readme.md#dpt-logs) and [Retry events from DPT (via Kafka)](../../05__How_To/6__Retry_Events_From_DPT_Via_Kafka/readme.md). Retention is controlled via next parameters, that shall be specified during deployment:

| Environment Parameter                       | Mandatory | Default Value | Description                                                                                                                                                                                                                                                                                                                         |    Sample |
|:--------------------------------------------|:----------|--------------:|:------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|----------:|
| CIP\_TOPIC\_CIP\_DPT\_EVENTS\_RETENTION\_MS | O         |     604800000 | Controls amount of time (in milliseconds), until data is deleted from Kafka topics, related to DPT events (from CIP to DPT). <br/> If parameter is missing - default value of 604800000ms will be utilized by system. <br/> If parameter specified, its value **must not** be empty, as it will lead to deployment failure.         | 604800000 |
| CIP\_TOPIC\_CIP\_DPT\_RETRY\_RETENTION\_MS  | O         |     604800000 | Controls amount of time (in milliseconds), until data is deleted from Kafka topics, related to DPT retry requests (from DPT to CIP). <br/> If parameter is missing - default value of 604800000ms will be utilized by system. <br/> If parameter specified, its value **must not** be empty, as it will lead to deployment failure. | 604800000 |

### Snapshots Retention

Cloud integration Platform allows to configure proper retention logic for [**Snapshots**](../../01__Chains/2__Snapshots/readme.md) of chains. Retention is controlled via next parameters, that shall be specified at the time of deployment:

| Environment Parameter        | Consul Parameter               | CIP Microservice                   | Mandatory | Default Value  | Description                                                      | Sample                                                                         |
|:-----------------------------|:-------------------------------|:-----------------------------------|:----------|:---------------|:-----------------------------------------------------------------|:-------------------------------------------------------------------------------|
| SNAPSHOTS\_CLEANUP\_INTERVAL | cip.snapshots.cleanup.interval | cloud-integration-platform-catalog | O         | 14 days        | Snapshots older than the interval will be deleted.               | **Days**:  ```7 days```  **Years, Months, Days**: ```2 years 3 month 2 days``` |
| SNAPSHOTS\_CLEANUP\_CRON     | cip.snapshots.cleanup.cron     | cloud-integration-platform-catalog | O         | 0 0 0 ? \* SAT | Cleanup task schedule for snapshots older than cleanup interval. | **Run at 10:00 each Friday**: ```0 0 10 ? * SAT```                             |

### Context Records Retention

Cloud integration Platform allows to configure proper retention logic for context records generated when [**Context Storage**](../../01__Chains/1__Graph/1__Elements_Library/4__Services/1__Context_Storage/readme.md) element is utilized within chains. Retention is controlled via next parameter, that shall be specified at the time of deployment:

| Environment Parameter           | Consul Parameter                 | CIP Microservice                  | Mandatory | Default Value  | Description                                                            | Sample                                              |
|:--------------------------------|:---------------------------------|:----------------------------------|:----------|:---------------|:-----------------------------------------------------------------------|:----------------------------------------------------|
| CONTEXT\_RECORDS\_CLEANUP\_CRON | cip.context-service.cleanup.cron | cloud-integration-platform-engine | O         | 0 0 0 ? \* SAT | Defines date and time of regular context storage records cleanup task. | **Run at 10:00 each Friday**:  ```0 0 10 ? * SAT``` |

### Idempotency Records Retention

Cloud integration Platform allows to configure proper retention logic for idempotency records created in cases where **"Idempotency"** feature is enabled in applicable triggers within the chain *(refer to the [**Idempotency**](../../01__Chains/1__Graph/1__Elements_Library/6__Triggers/1__HTTP_Trigger/readme.md#idempotency-tab) tab of the HTTP Trigger page for more details)*. Retention is controlled via next parameter, that shall be specified at the time of deployment:

| Environment Parameter               | Consul Param                                 | CIP Microservice                  | Mandatory | Default Value  | Description                                   | Sample                                             |
|:------------------------------------|:---------------------------------------------|:----------------------------------|:----------|:---------------|:----------------------------------------------|:---------------------------------------------------|
| IDEMPOTENCY\_RECORDS\_CLEANUP\_CRON | cip.idempotency.expired-records-cleanup-cron | cloud-integration-platform-engine | O         | 0 0 0 ? \* SAT | When to run idempotency records cleanup task. | **Run at 10:00 each Friday**: ```0 0 10 ? * SAT``` |

### Import Sessions Retention

Cloud integration Platform stores the metadata of each import session, such as its progress and result, in the catalog database. The **Entity ID** of the **Import** record that a chain import adds to the [Audit](../../03__Admin_Tools/3__Audit/readme.md) log is the ID of that session. Retention is controlled via next parameter, that shall be specified at the time of deployment:

| Environment Parameter          | CIP Microservice                   | Mandatory | Default Value  | Description                                                                                                                     | Sample                     |
|:-------------------------------|:-----------------------------------|:----------|:---------------|:--------------------------------------------------------------------------------------------------------------------------------|:---------------------------|
| IMPORT\_LOG\_LIFETIME\_MINUTES | cloud-integration-platform-catalog | O         | 10080 (7 days) | Time in minutes that import session metadata is stored. Sessions older than this value are deleted when the next import starts. | **Three days**: ```4320``` |

> ℹ️ Once a session is deleted, its ID stays in the Audit log, but the import result for that ID is no longer available. Before this setting was introduced, the lifetime was fixed at 300 minutes (5 hours).

## Process Initialization

---

Process of cleanup will start as per configuration, performed during deployment.
