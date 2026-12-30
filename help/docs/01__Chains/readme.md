# Chains
## Description

---
Chain is an integration configuration that consists of Apache Camel (or customized) modules. Each chain is intended to perform a particular integration task.
A chain can be triggered by any external consumer, so chain configuration starts with a trigger (HTTP Trigger, MCP Trigger, Kafka Trigger, etc.).
When the chain configuration is complete, it should be deployed on at least one [Engine Domain](../03__Admin_Tools/1__Domains/readme.md) (otherwise, the chain cannot be triggered).

## Process Initialization

---

- In CIP UI: after logging in to the Web UI, user is navigated directly to "Chains" page to start working with the related functionality.
- In CIP VSCode Extension: once the extension is launched, user should expand 'CIP' section (available on the left side of the window) and then locate "Chains" subsection to start working with all the related functionalities.

## User Interface

---
### Chains and Folders View
<ins>Web UI</ins>

The screen shows a table of chains (marked with icon ![chain](img/chain.svg)) and chain folders (marked with icon ![folder](img/folder.svg)). To see all the chains and folders under a particular folder, click the ![right](img/right.svg) icon next to the folder name. The following control elements are available at the top of the table:
- Use **Search** ![Search](img/search.svg) on the right side of the toolbar to find chains and folders. The search matches the following fields without regard to case.
  - Chain fields:
    - Chain name
    - Chain ID
    - Chain description
  - Chain elements in [graph](1__Graph/readme.md):
    - Path ([HTTP Trigger](1__Graph/1__Elements_Library/6__Triggers/1__HTTP_Trigger/readme.md), [Service Call](1__Graph/1__Elements_Library/7__Senders/6__Service_Call/readme.md))
    - Method ([HTTP Trigger](1__Graph/1__Elements_Library/6__Triggers/1__HTTP_Trigger/readme.md), [Service Call](1__Graph/1__Elements_Library/7__Senders/6__Service_Call/readme.md))
    - Identifier ([MCP Trigger](1__Graph/1__Elements_Library/6__Triggers/10__MCP_Trigger/readme.md))
    - Topic ([Kafka Trigger](1__Graph/1__Elements_Library/6__Triggers/8__Kafka_Trigger/readme.md), [Kafka Sender](1__Graph/1__Elements_Library/7__Senders/2__Kafka_Sender/readme.md),
    [AsyncAPI Trigger](1__Graph/1__Elements_Library/6__Triggers/3__AsyncAPI_Trigger/readme.md), [Service Call](1__Graph/1__Elements_Library/7__Senders/6__Service_Call/readme.md))
    - Exchange ([RabbitMQ Trigger](1__Graph/1__Elements_Library/6__Triggers/6__RabbitMQ_Trigger/readme.md), [RabbitMQ Sender](1__Graph/1__Elements_Library/7__Senders/1__RabbitMQ_Sender/readme.md),
    [AsyncAPI Trigger](1__Graph/1__Elements_Library/6__Triggers/3__AsyncAPI_Trigger/readme.md), [Service Call](1__Graph/1__Elements_Library/7__Senders/6__Service_Call/readme.md))
    - Queue ([RabbitMQ Trigger](1__Graph/1__Elements_Library/6__Triggers/6__RabbitMQ_Trigger/readme.md), [RabbitMQ Sender](1__Graph/1__Elements_Library/7__Senders/1__RabbitMQ_Sender/readme.md),
    [AsyncAPI Trigger](1__Graph/1__Elements_Library/6__Triggers/3__AsyncAPI_Trigger/readme.md), [Service Call](1__Graph/1__Elements_Library/7__Senders/6__Service_Call/readme.md))
  - Folder name - if search query matches, all content (chains and child folders) under the folder will be shown.
- ![refresh](img/sync.svg) - reloads the current folder without reloading the page. Column settings, sorting, and filters stay active.
- ![filter](img/filter.svg) - opens filter pop-up.
- ![setting](img/setting.svg) - opens pop-up with table properties that allows adjusting visibility and order of the columns except **Name**.
- ![difference](img/diff.svg) - compares selected chains.
- ![carry-out](img/carry-out.svg) - pastes chain/folder.
- ![send](img/send.svg) - opens pop-up for chains redeploy.
- ![cloud-download](img/cloud-download.svg) - exports the chain(s).
- ![cloud-upload](img/cloud-upload.svg) - opens a pop-up for chain import. As part of the upload/import operation, the user can additionally select an option to create a snapshot for the imported chain or even deploy it to the selected engine as soon as the import is successfully completed.
- ![delete](img/delete.svg) - deletes selected chains or folders.

Table settings are restored when the table is reopened; see [Table Settings](../00__Overview/2__General_Functions/readme.md#table-settings) for the full list of saved settings and reset options. For example, enable **Created At** in **Column settings** and sort that column in descending order to keep newer chains at the top.

Each **chain** contains the following parameters in the table:
- **Name** - chain name, which is clickable reference to the chain [graph](1__Graph/readme.md).
- **Description** - user description of the chain.
- **Status** - shows chain's deployment status. Possible values:
  - ⚫ **_Draft_** - default chain status, that indicates that chain is not deployed yet.
  - 🔵 **_Progressing_** - chain deployment is in progress on one or multiple engines. If status stays for long period of time, it may indicate that system awaits crucial data, specified within a chain (e.g. classifiers in MaaS).
  - 🔴 **_Failed_** - chain deployment failed on one or multiple engines.
  - 🟢 **_Deployed_** - chain is successfully deployed on all requested engines.
- **Labels** - list of chain labels shown as tags, unique within particular chain. It might contain **custom** labels, entered on the chain by user on the <ins>Web UI</ins> or **technical** labels, populated as part of the deployment via Samples Repository. **Technical** labels cannot be updated manually.
- **Modified At** - date of last chain modification.
- **Modified By** - name of the user who modified the chain last.
- **Actions menu** - list of operations accessed via the menu icon ![more](img/more.svg):
  - **_Copy link_** - copies chain link to clipboard.
  - _**Edit**_ - opens pop-up to update chain name, description, **custom** labels and additional data, required for DDS generation.
  - _**Export**_ - exports chain from CIP.
  - _**Generate DDS**_ - generates integration design document, based on the chain data.
  - _**Cut**_ - cuts the chain. To paste it, click "paste" ![carry-out](img/carry-out.svg) button, available on top of the screen.
  - _**Copy**_ - copies chain (whole object). To paste copied chain, click "paste" ![carry-out](img/carry-out.svg) button, available on top of the screen.
  - _**Duplicate**_ - creates a copy of the chain in the same folder, as described in [Duplicate Chain](#duplicate-chain).
  - _**Delete**_ - deletes chain.

Each **folder** contains the following parameters in the table:
- **Name** - clickable reference to the page with folder content.
- **Actions menu** - list of operations accessed via the menu icon ![more](img/more.svg):
  - **_Create New Folder_** - opens pop-up to add new folder under this one.
  - **_Create New Chain_** - opens pop-up to create chain under the folder.
  - **_Expand All_** - expands the current folder and all folders nested under it.
  - **_Collapse All_** - collapses the current folder and all folders nested under it.
  - **_Copy link_** - copies folder link to clipboard. Following the link, you will open the same "**Chains**" page with expanded and highlighted folder.
  - **_Edit_** - opens pop-up to update the folder name.
  - **_Export_** - exports all the chains under the folder.
  - **_Cut_** - cuts the chain folder (with all folder content). To paste folder, click "paste" ![carry-out](img/carry-out.svg) icon button, available on top of the screen.
  - **_Paste_** - pastes copied chain/folder.
  - _**Delete**_ - deletes folder with all content under it.

> ℹ️ There is no uniqueness validation for folder/chain names. It is possible that multiple chains (or folders) have the same name.

<ins>VS Code Extension</ins>

All chains configured using VS Code Extension appears under the "Chains" section, which is located by expanding "CIP" in the left bottom. Under "Chains" section, a list of created chains is available. Expand the chain to view a list of included elements.

### Navigating from a Chain
**`⛔ Not available via the VS Code extension`**

When you open a chain, the header above its tabs shows:

- **Breadcrumbs** - the path to the chain, starting with **Chains**. Click **Chains** to open the root of the chain list, or click a folder name to open that folder.
- **Chain name** - the name of the open chain.
- Back button ![Back](img/arrow-left.svg) - located beside the chain name. **Back to folder** opens the folder that contains the chain. For a chain outside any folder, the button is **Back to Chains** and opens the root of the chain list. The button leaves the chain from any tab, including an open session.

### Chain Details Side Panel
**`⛔ Not available via the VS Code extension`**

The **Chain Details** side panel on the right shows more information about a chain in read-only mode. To open it, click anywhere in the chain row except the checkbox, the actions menu, and the chain name, which opens the [graph](1__Graph/readme.md).

The panel groups the information as follows:

- **General info**
  - **ID** - chain identifier, with a copy button.
  - **Name** - chain name (same as in the table).
  - **Description** - detailed description of the chain, if entered during creation.
  - **Labels** - list of chain labels (same as in the table).
- **Status & deployment**
  - **Status** - same as in the table.
  - **Deployments** - the **Domain** and **Active Engines** of each chain deployment, or **Not deployed**.
- **Logging settings** - the settings that apply to the chain, described in [Logging](5__Logging/readme.md).
  - **Settings Source** - Default (Consul), Custom, or Default (Fallback).
  - **Sessions Level** - level of logs for chain sessions: Off, Error, Info, or Debug.
  - **Session Log Details** - session entries written to JSON service logs: Off, Senders, or Full.
  - **Log Level** - application log level: Error, Warning, or Info.
  - **Log Payload** - message parts included in application logs: Headers, Properties, and Body.
  - **DPT Events** - whether the chain produces DPT events.
  - **Masking** - whether logging masking is enabled for the chain.
- **Audit**
  - **Created** - date, time, and username of the chain creator.
  - **Modified** - date, time, and username of the last chain modification.

### Create New Chain or Folder
<ins>Web UI</ins>

To create a new chain or a folder, click button **"Create"** on the top right of the screen and select either **"New chain"** or **"New folder"** from the list menu.

A dialog opens. Fill in the following fields:

For a new folder:
- **Name** - mandatory field for the folder name. The name must not contain any of the following characters: `/ : * ? " < > | , ; \`.
- At the bottom, users can choose to open the newly created folder immediately after submitting it by selecting **Open folder**. Alternatively, they can opt to open it in a **new tab**. If neither option is selected, the system simply returns to the list of chains.

For a new chain:
- In the **"General Info"** tab:
  - **Name** - enter a name for the new chain.
  - **Labels** - customizable list of chain labels. To add a label, specify its value and press **`Enter`**.
  - **Description** - enter a detailed description for the new chain.
  - At the bottom, users can choose to open the newly created chain immediately after submitting it by selecting **Open chain**. Alternatively, they can opt to open it in a **new tab**. If neither option is selected, the system simply returns to the list of chains.

- In the **"Extended Description"** tab (all the following fields are optional):
  - **Business Description** - non-tech description for better understanding.
  - **Assumptions** - allowances that must be true for this chain to work.
  - **Out of Scope** - statements that are not covered by the chain.

When all necessary parameters are filled, click **"Submit"** button or use the combination of **`Ctrl+Enter`**.

<ins>VS Code Extension</ins>

To create a chain using VS Code Extension, follow the steps outlined below:
1. Open "VS Code Extension" in Visual Studio Code.
2. In the left bottom find CIP section and expand it.
3. Next to the "Chains" section, click the **"CIP Create a chain in the current directory"** button.
4. At the top of Visual Studio Code enter the name of the chain and click `Enter`. Next, it opens the CIP Extension UI with the "blueprint-like" environment on the "Graph" tab to design and configure the chain logic.

### Duplicate Chain

Duplicating a chain gives the copy and each of its elements new IDs. Connections and references within the chain point to the copied elements. Calls to triggers in other chains keep their original targets. The copy has no snapshots or deployments.

Both clients use the first available name in the sequence `<name> (1)`, `<name> (2)`, and so on.

<ins>Web UI</ins>

In the **Chains and Folders View**, open the chain's actions menu ![More](img/more.svg) and select **Duplicate**. The web UI checks names in the source folder and creates the copy there.

<ins>VS Code Extension</ins>

In **CIP**, expand **Chains**, right-click the chain, and select **Duplicate Chain**. A notification shows the name of the copy. The extension preserves the chain's **Group** and checks names within that group in the same workspace folder.

> ℹ️ The duplicated chain has [**Deploy Action**](7__Properties/readme.md) set to **None**, regardless of the source chain's setting.

The extension saves the copy as `<id>/<id>.chain.cip.yaml`, where `<id>` is the new chain ID.

### Move Chain or Folder
**`⛔ Not available via the VS Code extension`**

To move a chain or folder, drag it onto the target folder. To move it to the root directory, drop it on the **Chains** breadcrumb above the table.

### Import Chain(s)
**`⛔ Not available via the VS Code extension`**

To upload the chain(s), click the icon ![cloud-upload](img/cloud-upload.svg), drag and drop **.zip** or **.yaml** file into import area or click on this area, select the file and click "Next" at the bottom right. The second step allows to specify actions. There are four tabs under one.

#### Chains Tab
This tab contains all chains that are going to be imported.

The first element is a switcher **"Validate By Hash"**. This option can reduce the import time by comparing the hash of each chain. If the hash matches, the system skips importing that chain.

> ℹ️ Importing a service whose active environment parameters (any of them) differ from the stored ones resets the hash of every chain that uses the service and marks those chains with the "Unsaved changes" label. A chain that already has this label, for example after an import with the **None** action, keeps its hash, so **Validate By Hash** can still skip it on the next import.

Under this option there is a table of chains with the following parameters:
* Name - name of the imported chain. If a chain with the same ID already exists in the system, a ![diff](img/diff.svg) icon appears next to the name — click it to open the **Chain compare** dialog and preview the differences between the existing chain and the version being imported before proceeding with the import;
* ID - ID of the imported chain;
* Domain - the selected domain for deployment;
* Instruction Action - shows the exact instruction for the particular chain. Available only on preview before import process is completed. Possible values:
  - **Ignore** - means that specified entity is going to be ignored during import process.
  - **Override** - means that the chain is going to be overridden by another one.
* Action - allows to select preferable deployment option for imported chain. Possible values:
  - **None** - neither snapshot nor deployment will be created for the chain, but the chain will get all the data from archive and be marked with "Unsaved changes" label.
  - **Snapshot** - imported data is merged and saved under the new snapshot.
  - **Deploy** - imported data is merged and saved under the new snapshot with sequential deployment creation.
* Status - this field is available only after finishing import process and shows the status of imported chain. Available status:
  * **Created** - new chain is successfully imported.
  - **Updated** - imported data from archive is successfully merged with existing one for particular chain with matched ID.
  - **Error** - chain import failed.

#### Services Tab
This tab contains all services that are going to be imported.

On this tab there is a table with the following data:
* Name - name of the service;
* ID - ID of the service;
* Status - this field is available only after finishing import process and shows the status of imported services. Available status:
  * **Created** - new service is successfully imported.
  - **Updated** - imported data from archive is successfully merged with existing one for particular service with matched ID.
  - **Error** - service import failed.
  - **No action** - import is skipped for particular service that has been unchecked via checkboxes.

#### Common Variables Tab
This tab contains all common variables that are going to be imported.

The following information is available:
* Name - name of the common variable;
* Value - value of the common variable;
* Current Value - existing value of the common variable;
* Status - this field is available only after finishing import process and shows the status of imported common variables. Available status:
  * **Created** - new common variable is successfully imported.
  - **Updated** - imported data from archive was successfully merged with existing one for particular common variable with matched name.
  - **Error** - common variable import failed.
  - **No action** - import is skipped for particular common variable that has been unchecked via checkboxes.

#### Import Instructions Tab
The tab contains the full list of entities that will be managed via Import Instructions.
There is a table with the following columns:
* ID - ID of the instruction;
* Action - describes the exact instruction given to the specific entity;
* Overridden By - contains ID of the chain that overrides the current one;
* Labels - list of technical labels shown as tags;
* Status - this field is available only after finishing import process and shows the status of imported entities. Available status:
  * **Ignored** - entity is ignored during the import.
  - **Overridden** - chain is successfully overridden by another one.
  - **Deleted** - entity is successfully removed.
  - **Error on Delete** - entity removal failed.
  - **Error on Override** - override process failed.
  - **No action** - specified instruction has not applied during the import.

After configuring all actions, click **Import** at the bottom right. Wait for the process to complete.

The final step shows the import results. In each tab, the **Status** field is populated with the outcome, as described at the end of each table.

### Export Chain(s)
**`⛔ Not available via the VS Code extension`**

To export the chain(s), simply select respective rows in the table with checkboxes (use checkbox in table heading if you need to select all/filtered chains) and ![cloud-download](img/cloud-download.svg).
If no chains are selected, clicking the button exports all chains after confirmation.
During export, you can adjust the data to be downloaded using the following checkboxes in the dialog window. All checkboxes are unchecked by default:

- **Export related sub-chains** - if selected, the system also exports the whole tree of chains, that are connected via [Chain Call](1__Graph/1__Elements_Library/1__Routing/6__Chain_Call/readme.md) and [Chain Trigger](1__Graph/1__Elements_Library/6__Triggers/2__Chain_Trigger/readme.md) elements,
sub-chains selected as failure handling option on "Failure Response Mapping" tab for [HTTP Trigger](1__Graph/1__Elements_Library/6__Triggers/1__HTTP_Trigger/readme.md)
and sub-chains selected as the handler for duplicate idempotency keys on the "Idempotency" tab of the relevant trigger.
- **Export related services** - if selected, the system also exports services and specifications, utilized within chains.
- **Export all common variables** - if selected, the system also exports all common variables, utilized within chains.

### Deploy Chain(s)
**`⛔ Not available via the VS Code extension`**

To deploy desired chains, mark them via checkboxes (use checkbox in table heading if you need to select all/filtered chains) and click ![send](img/send.svg).
To deploy chains in a folder, select its checkbox. The UI loads the folder contents and selects chains that match the current search and filters, including chains in nested folders, without requiring you to expand it. The **Deploy selected chains** button becomes available after loading finishes if at least one chain matches.
If no chains are selected, clicking the button deploys all available chains.
In both cases, a pop-up opens requesting additional data:

- **Engine Domains** - one or more engine domains the selected chains will be deployed on. Choose from the list of existing domains, or type a name that does not exist yet to deploy on a new **Micro** domain. Availability of each domain type depends on configuration — see [Domains](../03__Admin_Tools/1__Domains/readme.md).
- **Snapshot Action** - defines if new snapshot must be deployed. There are two actions available:
  - **Create new** - system will attempt to redeploy the chain with new snapshot.
  - **Reuse latest, otherwise create new** - system will attempt to reuse latest snapshot. If it does not exist - redeploy will be attempted with newly created snapshot.

Confirm the selected options and click "**Deploy**". The system deploys the selected chains and shows a result window at the end of the operation. The window contains the following columns:

- **Chain ID** - contains the unique identifiers of the chains, requested to be deployed.
- **Chain Name** - contains the names of the chains, requested to be deployed.
- **Domain** - the engine domain the chain was deployed on. Domains of **Micro** type display a **`micro`** tag next to the name.
- **Status** - contains operation status:
  - **Snapshot error** - operation failed while operating with snapshot.
  - **Deployment error** - operation failed while attempting to create a deployment.
  - **Deployment queued** - deploy operation has been successfully queued to processing.
  - **Deployment ignored** - operation can't be performed for overridden chains.
- **Message** - contains additional message for failed operations.

### Delete Chain(s) and Folder(s)
<ins>Web UI</ins>

From the Chains and Folders View, click the action menu for the entity (folder or chain) to be deleted. Next, from the available options, click "Delete" ![delete](img/delete.svg). Or mark all entities to be deleted and click on "Delete" button ![delete](img/delete.svg) above the table on the right corner. The screen displays a user confirmation prompt to proceed with deletion. Click "Yes" to delete or "No" to cancel operation.
If a folder is deleted, all chains grouped under that folder will also be deleted.

<ins>VS Code Extension</ins>

Under "Chains" folder, right-click on the chain name you want to delete. From the available options, click "Delete Chain". A notification appears in the bottom-right corner of the screen to confirm deletion is successful.

> ℹ️ The extension removes resource files that the chain references, whether they are in the chain directory or its `resources` folder. This includes `.groovy` files that store Script element code and `.json` files that store Mapper configurations, scripts and mappings used in a Service Call's Before or After processing. If the `resources` folder is empty after cleanup, the extension removes it (as well as chain configuration parent folder).

### Compare Chains
<ins>Web UI</ins>

Select two chains using the checkboxes and click ![diff](img/diff.svg) to open the **Chain compare** dialog. Above each comparison area, a chain name link and a version selector are shown; use the version selector to switch that side between the chain's **Current** (unsaved) state and any of its snapshots. The following controls are available:

- **Graph/Table/Text** switcher - switches between the three comparison views.
- **![caret-up](img/caret-up.svg) (Previous change)** and **![caret-down](img/caret-down.svg) (Next change)** - navigate to the previous or next detected difference. The corresponding element and its changed property are highlighted in the comparison areas, and property details are displayed above the graphs.
- ![arrows-alt](img/arrows-alt.svg) ![shrink](img/shrink.svg) - opens the dialog in full screen and collapses it back.

> ℹ️ The comparison feature is designed for two **similar** chains. It provides little value when comparing two completely different chains.

You can view the comparison in three modes, switchable at any time:

- **Graph View** - the default view. Each comparison area shows the chain's chain graph. The following tools are available:
  - ![plus](img/plus.svg) ![minus](img/minus.svg) - zoom in/out the graph.
  - ![expand](img/expand.svg) - fit view.
  - ![rotate-right](img/rotate-right.svg) - toggles the graph orientation between vertical and horizontal.
  - ![compass](img/compass.svg) - hides or shows the minimap (visible by default) in that comparison area.

  Elements are color-coded by their comparison state:
  - **Identical (grey)** - no differences found in the element or its connections.
  - **Changed (yellow)** - the element exists in both chains, but its properties differ.
  - **Removed (red)** - shown in the left comparison area; the element or connection does not exist in the right chain.
  - **Created (green)** - shown in the right comparison area; the element or connection does not exist in the left chain.

- **Table View** - select **Table** in the switcher to display differences as a table. Each row represents one detected difference and contains the following columns:

  - **Type** - the type of the changed entity: `element`, `element property`, `chain property`, or `connection`.
  - Two columns named after the compared chains — each shows the change data from the corresponding chain version.

  Select a row using the radio button to focus on a particular difference. Use **Previous change** and **Next change** to navigate between differences.

- **Text View** - select **Text** in the switcher to display a side-by-side YAML representation of both chains. Per-line differences are highlighted:

  - **Red** - the line exists only in the left chain version.
  - **Green** - the line exists only in the right chain version.

<ins>VS Code Extension</ins>

Chain comparison is available from a chain's Git history: use any Visual Studio Code action that opens a diff for a `*.chain.cip.yaml` file (for example, **Open Changes** or **Compare with...** in the Source Control view). By default, the CIP visual diff opens in place of the built-in text diff and shows the same **Graph** and **Table** views described above, with the **Previous change**/**Next change** controls. The **Text** view is not available, since it duplicates the built-in text diff.

> ℹ️ To compare `*.chain.cip.yaml` files with the built-in text diff instead, enable the **"Integration Designer: Use Default Diff View"** VS Code setting.

Because the two compared versions are fixed by Git, there is no chain/snapshot selector above the comparison areas. Clicking a chain or element link in either comparison area opens it in a new editor tab within Visual Studio Code instead of a browser tab.

## Data Storage

---

- In CIP UI: during the process of chain creation, both chain and its configuration are stored in the CIP Catalog database. The chains are available for export from UI.
- In CIP VSCode Extension: chains created via CIP VS Code Extension are stored locally under a project folder or workspace directory configured by user on file system of respective machine. Each chain is a `*.chain.cip.yaml` file, and the extension opens only files with the `.cip.yaml` extension.

## Configuration

---

- When chain is being exported with the marked "**Export related services**" checkbox, system reads environment parameter CIP\_EXPORT\_REMOVE\_UNUSED\_SPECS to decide if it shall export every service's specification or only the ones, that are utilized within the chain and sub-chains.
- While chain is being exported, system reads environment parameter CIP_EXPORT_LEGACY_FORMAT to decide if it shall export the configuration in new export format _(with revised folder structure)_ or legacy export format.
- While chains, services, and import instructions are being exported, system reads environment parameter CIP_EXPORT_MINIMIZE_QUOTES (property `cip.export.minimize-quotes`, default `false`) to decide if it shall quote only the strings that need quotes or every string. The setting is read at startup, so a change takes effect after a restart.

## Constraints

---
**Technical** chain labels cannot be imported via UI or exported.
