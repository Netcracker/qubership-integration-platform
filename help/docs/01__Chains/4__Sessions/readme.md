# Sessions

> ⛔️ This functionality is not available via the VS Code Extension.

## Description

---
Session represents chain processing step by step. Chain session is being created when the chain was triggered successfully.

### Async Request & Callback Linkage in Sessions
There are technical specifics available for asynchronous integrations, that can cause losing linkage between request and callback.
Due to the fact that callback for such integration type is being provided with a significant delay, it leads to the challenges related to identifying the original request.
To deal with this challenge, Cloud Integration Platform links request and callbacks with correlation id.
This also gives an ability to group up sessions with the same id on the table **"Sessions"**, available for each chain.

Correlation id can be passed by the following chain modules:
- [HTTP Trigger](../1__Graph/1__Elements_Library/6__Triggers/1__HTTP_Trigger/readme.md)
- [Service Call](../1__Graph/1__Elements_Library/7__Senders/6__Service_Call/readme.md)
- [HTTP Sender](../1__Graph/1__Elements_Library/7__Senders/4__HTTP_Sender/readme.md)
- [GraphQL Sender](../1__Graph/1__Elements_Library/7__Senders/7__GraphQL_Sender/readme.md)

In case of asynchronous request during chain design time user has to configure correlation id source and its name (key).

> ℹ️ Correlation id will be added to the list of camel exchange properties in Runtime.

## Process Initialization

---

Sessions are available for user on **"Sessions"** tab under the chain. Session records are going to be populated to the table during chain processing, according to the settled logging level.

## User Interface

---

### Sessions Table View
Table contains current chain's sessions, aggregated by correlation identifier, if it is available, and by parent session identifier for retry cases. Next columns and elements are available for the table:

- **ID** - generated session UUID. The parameter value is clickable.
- **Status** - status of the session. Possible values:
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
    > ℹ️ **After manual [snapshot](../2__Snapshots/readme.md) renaming, current parameter's value will not be updated automatically (even for the new sessions)**. To see updated snapshot name, it is required to redeploy the chain.
- **Engine** - name of the session engine domain with pod address (without port) in parentheses.

**Status** values already stored before an engine upgrade remain unchanged. The engine does not recalculate them.

**Control panel**

Placed on top of the table. Provides next capabilities:
  - **Search sessions** - search box, provides ability to find a session by its exact ID, or session(s) by text in the body, headers, exchange properties, or technical context.
  - ![filter](img/filter.svg) - opens the **Filter** dialog. You can filter sessions by **Status**, **Start Time**, **Finish Time**, and **Engine**. Text matching for **Engine** is case-insensitive.
    > ℹ️ When searching for long or complex entity name, please consider specifying its **full name** or **first part of the name** for proper search result.
  - ![delete](img/delete.svg) - deletes selected session(s).
  - ![cloud-download](img/cloud-download.svg) - exports the session.
  - ![Refresh](img/sync.svg) - refreshes session table.
  - ![setting](img/setting.svg) - opens pop-up with table properties that allows adjusting visibility and order of the columns.

### Session view
Click **Session ID value** in the respective row of sessions table to see the list of logged chain's elements, that are related to the same session. To expand or collapse compound element simply click the element itself or use ![right](img/right.svg)/ ![down](img/down.svg) button to expand/collapse all elements at once. Next columns and elements are available for the table:
- **Element Name** - name of the element, participated in the processing. Click ![link](img/link.svg) to open chain element in the graph. Reference to the [Chain Call](../1__Graph/1__Elements_Library/1__Routing/6__Chain_Call/readme.md) will open the entire graph instead of chain element.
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

To return to the session list, click **Sessions** in the breadcrumbs. The back button beside the chain name leaves the chain instead; see [Navigating from a Chain](../readme.md#navigating-from-a-chain).

### Session's element view
Under each element it is possible to get additional information including its state before and after it has been executed. Click on ![right](img/right.svg) to expand.

Next information is available, when element's name clicked and window with its details presented:
- **Previous/Next** buttons - navigation buttons, that allow to open previous or next session element.
- **Body** tab - contains before/after states of request body, participated in the processing.  Slider **"View diff"** highlights payloads differences.
- **Headers** tab - contains the list of headers and their before/after values.
    > ℹ️ For **HTTP Sender** and **Service Call** header **"CamelHttpUri"** will contain full URI, with resource and query parameters in it.
- **Exchange properties** tab - contains list of exchange properties. There are specific properties, available for failed elements in sessions, please refer to the [Building Logic Around Failed Elements](../../05__How_To/1__Build_Logic_Around_Failed_Elements/readme.md) article for more details.
- **Technical context** tab - contains the list of context headers, that have been received by the chain.

There is also "**Only modified**" switch, available for "**Headers**", "**Exchange properties**" and "**Technical context**" tabs, that could be used to only show records that were modified during the processing.

### Retry Failed Session
To retry failed session, find it in the table and click retry ![Redo|20](img/redo.svg) button. Retry can only be performed if at least one [Checkpoint](../1__Graph/1__Elements_Library/3__Composite_Triggers/1__Checkpoint/readme.md) element was configured in the chain at the time of session failure.

### Export Sessions
To export session(s) to a **JSON** file, please mark all required sessions via checkbox and click **Export** button ![Download|20](img/cloud-download.svg). Export is also possible from sessions details window, where all session's steps are presented.

### Delete Sessions
To delete sessions, select their checkboxes, click **Delete** ![delete](img/delete.svg), and confirm. CIP deletes only the selected sessions, then reloads the table and clears the selection. The checkbox in the table header selects only the sessions loaded so far, not those that load as you scroll further.

> ⚠️ Changing the search or filters doesn't clear the selection, so **Delete** and **Export** can include sessions that the table no longer shows. To clear the selection, click **Refresh** ![Refresh](img/sync.svg).

## Data Storage

---

For how session logs are stored, see [Platform Logging](../../06__Observability/1__Platform_Logging/readme.md#data-storage).

## Configuration

---

To configure session logs for a chain, see [Logging](../5__Logging/readme.md). For how long sessions are kept, see [Sessions Retention](../../08__Features/3__Retention_Settings/readme.md#sessions-retention).
