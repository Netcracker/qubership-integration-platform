# Scheduler
## Description

---
**Scheduler Trigger** element allows to set the chain start cycle by specifying proper Cron Expression.

> ℹ️ According to **Apache Camel** framework, when chain is triggered, system creates **Exchange Object**, that handles input data following the logic, described in respective article: [Apache Camel Context Concept](../../../../../00__Overview/1__Apache_Camel_Context_Concept/readme.md).

## User Interface

---
### "Parameters" Tab
| Parameter       | Mandatory | Data Type | Description                                                | Sample                                         |
|-----------------|:----------|:----------|------------------------------------------------------------|------------------------------------------------|
| Cron expression | M         | String    | Specifies a time interval via Quartz cron syntax.          | `0/50 ** ** ?`                                 |
| Name            | M         | String    | Name of the element.                                       | Scheduler                                      |
| Description     | O         | String    | Free text field, that contains description of the element. | Scheduler is used for planned order submission |

## Constraints

---
Can't set input dependency to element.

On a micro domain, pods start new scheduled executions only while their blue-green state is `ACTIVE`.
When a pod leaves `ACTIVE`, Quartz releases triggers it acquired but has yet to fire so an active instance can pick them up.
Any execution that Quartz already accepted can finish.
