# MCP Services
## Description

---
**MCP Services** define services that expose chains as tools through the **Model Context Protocol (MCP)**. MCP services are used in [MCP Trigger](../../01__Chains/1__Graph/1__Elements_Library/6__Triggers/10__MCP_Trigger/readme.md) elements to group and publish configured MCP tools for MCP clients.

Each MCP service has a unique identifier, common metadata, labels, and instructions that describe how the service should be used by MCP clients.

## User Interface

---

### View MCP Services
<ins>Web UI</ins>

Table with MCP services is accessible by navigating to **Services** -> **MCP** tab. Next columns and elements are available for the table:

- **Name** - clickable name of the MCP service. When clicked, system navigates to respective entity.
- **Identifier** - unique identifier of the MCP service.
- **Labels** - list of labels shown as tags of the MCP service, unique within particular entity. Click the cell to add or remove **custom** labels. Press **`Enter`** or click outside the cell to save. **Technical** labels cannot be updated manually.
- **Used by** - list of chains where the MCP service is used.
- **Created At** - datetime of entity creation (hidden by default).
- **Created By** - shows the user, who created an entity (hidden by default).
- **Modified At** - datetime of entity modifying (hidden by default).
- **Modified By** - shows the user, who modified an entity (hidden by default).
- **Actions menu** - list of operations, accessed via ![more](img/more.svg) menu under each service. Contains next operations:
  - **Delete** - deletes entity.
  - **Export** - allows to export the entity.

**Control panel**

At the top of the table the following options are available:
  - **Search services** - search box, provides ability to find respective data in the table.
  - ![refresh](img/sync.svg) - reloads the table.
  - ![filter](img/filter.svg) - opens filter pop-up.
  - ![setting](img/setting.svg) - opens pop-up with table properties that allows to adjust visibility and sequence of columns except **Name**.
  - ![cloud-download](img/cloud-download.svg) - exports the service.
  - ![cloud-upload](img/cloud-upload.svg) - opens pop-up for service import.
  - ![plus](img/plus.svg) - provides ability to add new service.

<ins>VS Code Extension</ins>

Any MCP service created using VS Code Extension appears under "Services" folder. This folder can be located by expanding "CIP" folder in the left bottom.

### Add MCP Service
<ins>Web UI</ins>

To add new MCP service, click **"Create service"** button at the top right of the screen. Fill in the following fields on the newly opened pop-up and click **"Create"** button:

- **Name** - mandatory service name.
- **Identifier** - mandatory unique identifier of the MCP service.
- **Description** - optional description of the service.

System opens new window with **Common Parameters** section.

<ins>VS Code Extension</ins>

To create any service using VS Code Extension, follow the steps outlined below:

1. Open "VS Code Extension" in Visual Studio Code.
2. In the left bottom find CIP section and expand it.
3. Near the "Services" folder click on appearing button "CIP Create service".
4. At the top of Visual Studio Code enter the name of the chain, select the type of the service, enter the identifier, enter some description and click Enter. Next, it opens "Common Parameters" tab of the created service.

### View Parameters
Parameters tab contains the following information:
- **Name** - mandatory service name.
- **Description** - description of service.
- **Labels** - list of labels shown as tags of the service, specification group or specification, unique within particular entity of each type.
  It might contain **custom** labels, entered by user via Cloud Integration Platform UI or **technical** labels,
  populated as part of the **deployment via Samples Repository**. Custom labels can be added or removed clicking on the field.
  **Technical** labels cannot be updated manually.
- **Identifier** - unique identifier of the MCP service. This identifier is used when selecting MCP services in [MCP Trigger](../../01__Chains/1__Graph/1__Elements_Library/6__Triggers/10__MCP_Trigger/readme.md).
- **Instructions** - Instructions that describe how MCP clients should use this service.

For <ins>Web UI</ins> there is some additional information:

- **Created** - datetime of entity creation.
- **Modified** - datetime of entity modifying.

Specify the required fields and click **"Save"**. Notification about successful saving means that MCP service is added to the list of MCP services.

### Import MCP Service(s)

**`⛔ Not available via the VS Code extension`**

To import the service(s), click the icon ![cloud-upload](img/cloud-upload.svg), drag and drop **.zip** file into import area
or click **"browse"** link and select **single** file with respective format from the explorer menu.
When appropriate file is added to the window, click **"Import"** button to start the import process.

When import is completed, system displays import result table with the following columns:

- **Name** - name of the service participated in import operation.
- **Status** - import status for particular service. Possible values:
  - **Created** - new service is successfully imported.
  - **Updated** - imported data from archive is successfully merged with existing one for particular service with matched ID.
  - **Ignored** - service is ignored during the import.
  - **Error** - service import failed.
- **Message** - additional import message if it is available.

### Export MCP Service(s)

**`⛔ Not available via the VS Code extension`**

System allows to export MCP service with its metadata, labels, identifier, and instructions. From **"MCP Services"** page, mark specific services with checkboxes and click ![cloud-download](img/cloud-download.svg) **"Export"**. Or simply click this button to export all services at once after confirmation.

### Delete Service
<ins>Web UI</ins>

From the "MCP Services" View, click the action menu for the entity to be deleted and then "Delete" ![delete](img/delete.svg). The confirmation pop-up appears on the screen, so click "Yes" to delete or "No" to cancel operation.

<ins>VS Code Extension</ins>

Under the "Services" folder, right-click on the service name you want to delete. From the available options, click "Delete Service". A notification appears in the bottom-right corner of the screen to confirm deletion is successful.

### Constraints

---

- Only one MCP server is available per CIP Engine.
- **Identifier** must be unique within MCP services.
- **Technical** labels cannot be imported via UI or exported.
