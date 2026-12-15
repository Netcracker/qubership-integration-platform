# Graph
## Description

---
**Graph** is a work environment, presented in a "blueprint-like" way, that provides ability to connect multiple chain elements in particular order to form an integration chain and solve specific integration task.

## Process Initialization

---

- In CIP UI: click on any particular chain (to open its detailed configuration).
- In CIP VSCode Extension: once the extension is launched, expand 'CIP' section (available on the left side of the window), then expand "Chains" and further click on any particular chain to open Graph.

## User Interface

---
On the "**Graph**" tab user can view and edit a particular chain by adding, updating and removing the elements and connections between them.

> ℹ️ When graph is opened, system reviews the chain to detect deprecated elements:
> - If **only simple (non-container) deprecated elements are detected**, the system displays a warning message stating they may be removed in future releases.
> - If **deprecated container elements (the presence of deprecated simple elements has no impact) are detected** in the chain, the system recommends migrating them to their latest versions.
> After confirmation, the system first attempts to save the current chain state as a new snapshot and then updates the chain with the latest versions of container elements. A notification message will indicate the migration process results.
> - If **unsupported elements are detected** in the chain, they appear on the canvas highlighted in red and labeled **Unknown**. Opening an unsupported element shows an error message, disables the form, and prevents saving. The chain continues to run as expected.
> - If **overridden chain** is opened, the system displays notification panel explaining that the current chain can't be deployed with a reference to the chain that overrides it.

### Ask Rocky about the platform

Rocky can search the product documentation and read the relevant sections when answering platform questions.
Source links in an answer open the corresponding pages in the product help.
For example, ask how an HTTP Trigger restricts access or how a Service Call handles a response.
Rocky also has access to element property schemas for configuration details.

Long sections can be read in parts. When the documentation is unavailable or does not answer the question,
Rocky is instructed to state that limitation. A manual describes expected behavior; it does not establish
whether a chain is deployed or healthy in the current environment.

### Tool Panel

Please find the description for all available tools below:

- ![plus](img/plus.svg) - zoom in chain graph.
- ![minus](img/minus.svg) - zoom out chain graph.
- ![expand](img/expand.svg) - fit view.
- ![rotate-right](img/rotate-right.svg) - change graph orientation (vertical/horizontal).
- ![arrows-alt](img/arrows-alt.svg) - expand all existing containers in graph.
- ![shrink](img/shrink.svg) - collapse all existing containers in graph.
- ![insert-row-right](img/insert-row-right.svg) - expand/hide right panel. The panel is indented to edit chain graph by its text representation.
- ![insert-row-left](img/insert-row-left.svg) - expand/hide left panel.
- ![fullscreen](img/fullscreen.svg) ![Exit full screen icon](img/fullscreen-exit.svg) - switch between full screen and collapsed process view. **`⛔ Not available via the VS Code extension`**
- ![compass](img/compass.svg) - hides or shows the minimap in the upper-right corner of the graph.

### General Actions
The next actions are available upper right corner:

#### <ins>Web UI</ins>
* ![column-width](img/column-width.svg) - show sequence diagram based on the chain.
* ![file](img/file.svg) - generate DDS.
* ![cloud-download](img/cloud-download.svg) - export chain. During export, you can adjust the data to be downloaded using the following checkboxes in the dialog window. All checkboxes are unchecked by default:
  - **Export related sub-chains** - if selected, system will also export the whole tree of chains, that are connected via [Chain Call](1__Elements_Library/1__Routing/6__Chain_Call/readme.md) and [Chain Trigger](1__Elements_Library/6__Triggers/2__Chain_Trigger/readme.md) elements,
  sub-chains selected as failure handling option on "Failure Response Mapping" tab for [HTTP Trigger](1__Elements_Library/6__Triggers/1__HTTP_Trigger/readme.md) and sub-chains selected as the handler for duplicate idempotency keys on the "Idempotency" tab of the relevant trigger.
  - **Export related services** - if selected, system will also export services and specifications, utilized within chains.
  - **Export all common variables** - if selected, system will also export all common variables, utilized within chains.
* **Save and Deploy** - creates a snapshot of the chain and deploys it. See [Save and Deploy](#save-and-deploy).
* Label "**Unsaved changes**" - appears above the **Save and Deploy** button only if there are changes, that are not saved in a snapshot.
* **Overridden By** - expandable parameter, that contains a reference to the chain that overrides it.

#### <ins>VS Code Extension</ins>
* ![column-width](img/column-width.svg) - show sequence diagram based on the chain.

### Add Element to the Graph
To add a new element, find the suitable one from the left (elements library) panel and then drag it to the graph space.

To add the element and connect it to an existing one in a single step, drop it on that element. The new element is created in the same swimlane as the element it was dropped on, and a connection from the existing element to the new one is added. See [Connect Elements](#connect-elements) for when a drop connects and when it nests.

### Place Element to the Containers
To put the element into containers (e.g. [swimlanes](1__Elements_Library/8__Grouping/1__Swimlane/readme.md) and container-like element as [Loop](1__Elements_Library/1__Routing/8__Loop/readme.md), [Split](1__Elements_Library/1__Routing/4__Split/readme.md), etc.), simply drag the element from the graph or element table to the container.

### Connect Elements
To connect the elements:
- simply drop one element on another one
- or hover the mouse on the white dot (placed on the right border of the one element), click it and drag the connection line to the target element.

A drop connects the elements instead of nesting them when the (target) element it lands on cannot hold the dropped one:

- The target is not a container.
- The target is a container whose allowed children do not include the dropped element type.

>⚠️ **Preventing errors in elements connection**
>
> - Every connection of a moved element must lead to an element that is selected and dragged together with it. Otherwise the drop is rejected with an error. For example, in the chain **HTTP Trigger → Script → Service Call**, dragging only **Script** onto a non-container element is rejected, because **Script** is connected to **HTTP Trigger** and **Service Call**, which are not dragged with it.
> - A moved element that already has an incoming connection keeps it, and no second connection is added.
> - A moved element that is not allowed inside containers, or that has its input disabled, is rejected with an error when dropped on an element that cannot hold it.

### Edit Element
To edit a particular element, either double-click the element or choose "**Edit**" option from the context menu, that could be requested via right-click on the element. It is also possible to control element's window size with ![arrows-alt](img/arrows-alt.svg) and ![shrink](img/shrink.svg) buttons.

>ℹ️ **In‑place element name editing**
>
>To quickly change an element's name without switching tabs on the configuration window: hover over the name area (![edit](img/edit.svg) appears), click it, edit the name, and then click outside the input field.

### Copy Element
To copy a particular element, right-click it and choose "**Copy**" option from context menu. Then click right mouse on the space area and choose "**Paste**".

### Delete Element or Connection
To delete elements or connections from the chain graph, select them via lift-click, optionally holding [**Ctrl**] button for multiple selection, and press [**Delete**] keyboard button.
Elements may also be deleted with the "**Delete**" option from the context menu, accessed by right-clicking the element.
For container-type elements, that have multiple elements in them, system will request to confirm delete process via dialog menu.

In VS Code, you can rename a Script or Mapper resource in **Explorer**. The extension updates
the reference in the chain YAML and removes the renamed file when you delete the element.
If the chain YAML has unsaved edits, save it before deleting the element.

If VS Code finds a missing resource file when you open a chain, choose a recovery action.

- Choose **Find Resource** to select an existing file under the chain folder. Choose **Relink Resource**
  to update the file reference in the chain YAML.
- Choose **Recreate Resource** to create a blank replacement using the file name in the chain YAML.
- Choose **Delete Element** to remove the element that references the missing file and its connections.

### View Table with Added Elements
To see all elements, currently added to the chain graph, click ![insert-row-right](img/insert-row-right.svg) - opens right panel with tab displaying list of elements used within the chain. Clicking the element in the list will immediately show it on the graph. Double-click will open this element in edit mode.

### View Table with Exchange Properties
To open window with a table, that contains all utilized exchange properties in the current chain, click ![insert-row-right](img/insert-row-right.svg) to open right panel and then click ![menu-unfold](img/menu-unfold.svg)tab. Each property in the list will have numeric indicator of elements, where this property is being utilized, type (if available) and labels, which help to identify property origin:
- P - common property, added via script, mapper, etc.
- H - property, built from header or query parameters.

When property record is expanded, it shows related element's information as well as property usage (e.g. Set or Get). Clicking the element in the list will show it on the graph. Double-click will open this element in edit mode on respective tab. Search and filter functionality are also available for this table to quickly find respective data.

> ℹ️ Please note, that this view might not contain property usage record when property participates in complex scenarios (e.g. when property is declared and then fetched via "GET" as a variable).

### Open Chain's Text View
**`⛔ Not available via the VS Code extension`**

Chain is also available in a text view, that could be used to compare one chain with another, find specific data or debugging. To open text view, simply click ![insert-row-right](img/insert-row-right.svg) to open right panel and then select respective tab with ![file](img/file.svg) icon.

### Generate Document by Template
**`⛔ Not available via the VS Code extension`**

To initiate document generation, click ![file](img/file.svg) **"Generate DDS"** on control panel, select desired template from the list, specify document name and click "**Generate**". System will show preview screen, where it is possible to get familiar with the finalized view of the document. Click "**Download**" to get the archive, that contains design document in .md format and other supplementary files, like pictures, etc. Data from the archive can be further processed by Markdown editors or processors to build proper human-readable document, presented on preview step.

### Save and Deploy
**`⛔ Not available via the VS Code extension`**

To create a snapshot of the current graph and deploy it in one step, click **Save and Deploy** in the upper right corner. The **Save and Deploy** dialog contains:

- **Domains** - one or more engine domains to deploy the snapshot on. The field is mandatory and is prefilled with the domains the chain is already deployed on.
- **Snapshot name** - name of the new snapshot, up to 255 characters. The field is optional. If you leave it blank, the platform names the snapshot automatically with the next number in the sequence (**V1**, **V2**, **V3**, etc.).

Click **Deploy**. The platform creates the snapshot, then deploys it to each selected domain and shows a notification for each step. **Deploy** stays disabled until you select at least one valid domain.

> ℹ️ You can rename a snapshot later in the table on the [Snapshots](../2__Snapshots/readme.md) tab.

## Data Storage

---

- In CIP UI: chain configuration is being saved in the CIP catalog database in a real-time manner.
- In CIP VSCode Extension: chain configurations in VS Code are saved locally under a project folder or workspace directory configured by the user on file system of respective machine.

## Configuration

---

Please refer to UI elements and tools described above.
