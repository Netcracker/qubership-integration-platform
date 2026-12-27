# Chain Call
## Description

---
**Chain Call** element allows to continue integration flow by synchronously invoking another chain, specified as a target one in the settings of the element. Target chain must have [Chain Trigger](../../6__Triggers/2__Chain_Trigger/readme.md) in it to be available for connection.

## User Interface

---
### "Parameters" Tab
| Parameter     | Mandatory | Data Type | Description                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                   | Sample                        |
|---------------|:----------|:----------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|-------------------------------|
| Chain trigger | M         | List      | Dropdown list, that contains all [Chain Triggers](../../6__Triggers/2__Chain_Trigger/readme.md) elements available for linking, each shown with its chain name (formatted as a tag) and trigger name. It is possible to link only **one** chain.<br/><br/> The list filters as you type; the query matches the chain name or the trigger name separately and case-insensitively, and does not match text that spans both names.<br><br>ℹ️ To open selected chain in a new tab, click the ![Go to chain](img/send.svg) button. | Start customer onboarding     |
| Timeout (ms)  | O         | Number    | Timeout for communication between the chains, linked via "Chain Call" + "Chain Trigger" elements. If timeout is reached, system will fail the session. When left blank, default value will be applied.<br>**Default value:** 30000                                                                                                                                                                                                                                                                                            | 30000                         |
| Name          | M         | String    | Name of the element.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                          | Chain Call                    |
| Description   | O         | String    | Free text field for element description.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                      | Call customer onboarding flow |

## Constraints

---

An exchange property set in a parent chain remains in that chain's exchange when a sub-chain removes it. Set the property's value in the sub-chain to update it in the parent chain's exchange.
