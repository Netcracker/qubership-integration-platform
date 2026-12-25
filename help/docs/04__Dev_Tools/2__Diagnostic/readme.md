# Diagnostic

> ⛔️ This functionality is not available via the VS Code Extension.

## Description

---
The **Diagnostic** page runs validations that find common configuration issues in chains and deployments. It lists the issues each validation finds and gives a hint on how to fix them. Cloud Integration Platform ships a set of built-in validations, and you can add custom ones through a smartplug.

## Process Initialization

---

Open **Dev Tools** and select **Diagnostic**.

## User Interface

---
### View Diagnostic Rules

The page shows a table with the results of the last diagnostic run. An information banner below the toolbar states that the page is intended for test environments and that data created on it is not exported with the chains.

The table has the following columns:

- **Title**: the name of a validation, chain, or chain element. The icon beside it shows the row type: ![Validation](img/bar-chart.svg) for a validation, ![Chain](img/node-index.svg) for a chain, and the element type icon for a chain element. Hover over a validation name to see its description.
- **Status**: the state of the validation's last run:
  - ⚫ **Not Started**: the validation has never run.
  - 🔵 **In Progress**: the validation is running.
  - 🔴 **Failed**: the validation stopped with an unexpected error, so its results are not updated.
  - 🟢 **Finished**: the validation completed. Any issues it found are counted in **Alerts**.
- **Alerts**: the number of issues found, shown as an outlined chip. On a chain row, the chip counts the chain elements with issues. If a validation reports an issue on the chain itself rather than on its elements, the chain row has no chip. The chip color shows the severity:
  - ![Errors](img/alerts-error.svg) **Red**: errors, which must be fixed promptly.
  - ![Warnings](img/alerts-warning.svg) **Gold**: warnings, which may affect chain processing but do not need immediate action.
  - ![No issues](img/alerts-none.svg) **Neutral**: no issues found. This chip always shows `0`.
- **Hint**: hover over ![Hint](img/bulb.svg) to see the likely cause of the issues and a recommended fix.
- **Start Time**: the time the validation last started.

**Toolbar**

The toolbar above the table has the following controls:

- **Search validations**: shows validations whose name, or the name or type of an affected chain or chain element, contains the entered text.
- ![Filter](img/filter.svg): opens the filter pop-up. You can filter by chain ID, chain name, chain element ID, chain element name, chain element type, and validation severity.
- ![Settings](img/setting.svg): opens the column settings, where you can show, hide, and reorder every column except **Title**.
- **Run Diagnostic**: runs the selected validations, as described in **Run Validations** below.

### View Validation Details

Click a validation name or its row to open the **Validation Details** side panel. It contains the following information:

- **ID**: the unique identifier of the validation.
- **Name**: the validation name, as shown in the table.
- **Description**: what the validation checks.
- **Hint**: how to resolve the issues the validation finds.
- **Source**: **Built-in** for a validation shipped with the platform, **Custom** for one added through a smartplug.
- **Severity**: **Error** or **Warning**, which applies to every issue the validation finds.
- **Alerts**: the number of issues found in the last run.
- **Parameters**: the thresholds and settings the validation uses, if it has any.

### View Diagnostic Results

A validation that found issues has the ![Expand](img/right.svg) icon beside its name. Click it to list the affected chains. A chain whose issues are in specific elements expands the same way to list those elements. Click a chain or chain element name to open it in a new browser tab.

### Run Validations

1. Open **Dev Tools** and select **Diagnostic**.
2. Select the validations to run with the checkboxes. To run all validations, leave every checkbox clear.
3. Click **Run Diagnostic**.

The platform shows a **Diagnostic started** notification, and each selected validation changes to **In Progress**. The table refreshes until every validation completes, then the platform shows a **Diagnostic finished** notification. **Run Diagnostic** is unavailable while a diagnostic is running.

The following built-in validations are available:

| Validation                                                      | Severity | What it finds                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                         |
|-----------------------------------------------------------------|----------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **Access control settings are not specified for HTTP Triggers** | Error    | HTTP Triggers that have no RBAC or ABAC settings.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                     |
| **Chain reference has no target sub-chain**                     | Error    | Chain references that point to no target sub-chain.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                   |
| **Deployment has excessive logging settings**                   | Warning  | Chains whose [custom logging settings](../../01__Chains/5__Logging/readme.md) set **Session level** to `DEBUG`, whether or not the chains are deployed. Chains that use the default settings are not checked.                                                                                                                                                                                                                                                                                                                                                                                                                         |
| **Deprecated elements found in the chain**                      | Error    | Chains that contain deprecated elements.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                              |
| **Large number of snapshots**                                   | Warning  | Chains with 50 or more snapshots older than 7 days. The **Parameters** section of the validation shows both thresholds.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                               |
| **Multiple async consumers found in the chain**                 | Warning  | Two or more triggers that consume from the same source, in the same chain or in different chains.<br><br>ℹ️ Two triggers are duplicates when the following properties are equal:<br>- Kafka Trigger with a manual connection: *Topics* and *Group ID*.<br>- Kafka Trigger with a MaaS connection: *Topic Classifier Name*, *Classifier Namespace*, and *Group ID*.<br>- RabbitMQ Trigger with either connection type: *Vhost MaaS Classifier Name*, *Classifier Namespace*, and *Queue(s) Name*.<br>- AsyncAPI Trigger: the MaaS classifier name and namespace, plus the topic and *Group ID* for Kafka, or the queue names for AMQP. |
| **Scripting found in the chain**                                | Warning  | Chains and chain elements that contain scripts.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                       |
| **Sub-chain is used by single chain or not used at all**        | Error    | Sub-chains that fewer than two chains reference.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                      |
| **Timeout is empty**                                            | Error    | Chain elements with an empty timeout value.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                           |
| **Unsupported elements found in the chain**                     | Error    | Chains with elements that the platform no longer supports.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                            |

> ℹ️ Built-in validations that report issues on chain elements (all except the ***Large number of snapshots*** and ***Deployment has excessive logging settings*** validations) read the current design-time chain configuration. Chain snapshots and deployments do not affect their results.

## Data Storage

---

Validation results are stored in the CIP DB.

## Configuration

---

The built-in validations are delivered with the platform. Custom validations can be added through a smartplug.
