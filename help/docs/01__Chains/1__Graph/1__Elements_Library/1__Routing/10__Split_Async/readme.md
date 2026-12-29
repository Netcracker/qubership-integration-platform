# Split Async
## Description

---
**Split Async** allows to route message to one or more separate **asynchronous flows** without result aggregation. Each Async Split Element starts parallel chain flow asynchronously.

## User Interface

---
### "Parameters" Tab (Split Async)
| Parameter   | Mandatory | Data Type | Description                                | Sample                                             |
|-------------|:----------|:----------|--------------------------------------------|----------------------------------------------------|
| Name        | M         | String    | Name of the Split Async container element. | Container of async branches                        |
| Description | O         | String    | Free text field for element description.   | Split Async container with multiple split branches |

### "Parameters" Tab (Async Split Element)

| Parameter   | Mandatory | Data Type | Description                              | Sample                       |
|-------------|:----------|:----------|------------------------------------------|------------------------------|
| Name        | M         | String    | Name of the Split Async element.         | Split Async branch           |
| Description | O         | String    | Free text field for element description. | Async flow for notifications |

## Constraints

---
**Async Split Element** should be used at least once in **Split Async** module.

## Troubleshoot a missing branch

A successful main flow does not guarantee that every branch finished. The branch records in the engine logs show which branches did not complete.

### Enable INFO logging

Set **Log level** to **Info** on the chain's **Logging** tab. The engine's global service log level must also allow `INFO`; the chain setting cannot override it. If the global level filters out `INFO`, ask your system administrator to enable it. See [Logging settings](../../../../5__Logging/readme.md).

### Compare the branch records

Run the chain again. In the engine logs, find the session ID and compare the branch IDs in the start and finish messages:

```text
Scheduling Split Async branch (thread 'main', unfinished flows: 2).
Split Async branch 'notify' started (thread 'worker-1', unfinished flows: 2).
Split Async branch 'notify' finished with status COMPLETED NORMALLY (thread 'worker-1', unfinished flows: 1).
```

The engine logs each scheduling attempt before it submits the branch to Camel. This message has no branch ID and does not confirm that Camel accepted the task.

The unfinished flow count includes the main flow until it finishes and each branch from its scheduling attempt until completion. Queued branches count even while they wait for a worker.

### Look for the cause

- If a branch has no start message, check the engine logs around its scheduling attempt.
- If a branch started but has no finish message, check the engine logs after the start time.
- Look for an `ERROR` such as `Uncaught failure in Camel async task on thread 'worker-1'`. Check the thread name, timestamp, and stack trace to determine whether the failure affected the branch.
