# Snapshots

> ⛔️ This functionality is not available via the VS Code Extension.

## Description

---
Snapshot represents a chain state in the particular moment. In a nutshell, snapshot is a chain XML representation which could be a basis for chain deployment (chain cannot be deployed in intermediate state). Chain could be reverted to any existing snapshot if required.
## Process Initialization

---
Create a snapshot manually in the CIP UI in one of two ways:

- On the **Snapshots** tab, available for each chain. The platform names the snapshot automatically.
- With **Save and Deploy** on the **Graph** tab, which also deploys the snapshot. The dialog lets you enter a name
  before the snapshot is created. See [Save and Deploy](../1__Graph/readme.md#save-and-deploy).

## User Interface

---
### Snapshot Table View
There is a **"Snapshots"** tab, available for each particular chain. By navigating to this tab user will be presented with a table, that contains next info and control elements:
- **Name** - snapshot's name. The platform names a snapshot automatically: the first one "**V1**", then **V2**, **V3**, etc. A snapshot created in the **Save and Deploy** dialog can have a custom name instead, and it still counts toward the numbering (e.g. if the first snapshot is named **Release**, the next automatically named one is **V2**).
    > ℹ️ To change a snapshot's name, click its **Name** cell, enter a new name, and press **`Enter`** or click outside the cell.
- **Labels** - list of colored snapshot labels, unique within particular snapshot. It might contain **custom** labels, entered on the snapshot by user via Cloud Integration Platform UI or **technical** labels, populated as part of the deployment via Samples Repository. **Custom** labels can be added or removed by clicking the cell. Click outside the cell to submit the changes. **Technical** labels cannot be updated manually.
- **Created By** - username of snapshot creation.
- **Created At** - the datetime of snapshot creation.
    > ℹ️ The table opens sorted by **Created At** in descending order, so the newest snapshot is on top.
- **Modified By** - username of snapshot modification.
- **Modified At** - the datetime of snapshot modification.
- **Actions menu** - list of operations, accessed via ![more](img/more.svg) menu. Contains next operations:
  - ![delete](img/delete.svg) **Delete** - deletes snapshot(s).
  - ![rollback](img/rollback.svg)**Revert to** - reverts to the selected snapshot version.
  - ![file-text](img/file-text.svg)**Show XML** - opens pop-up with XML definition for the snapshot.
  - ![column-width](img/column-width.svg) **Show Diagram** - opens snapshot sequence diagram.

**Control panel**

Placed on the top of the table. Provides next capabilities:
  - **Search snapshots** - search box, provides ability to find respective data in the table. To find a particular snapshot use search field at the top of the screen and a lens icon ![search](img/search.svg).
  - ![refresh](img/refresh.svg) - reloads the table.
  - ![plus](img/plus.svg) - allows to create new snapshot.
  - ![delete](img/delete.svg) - deletes the snapshot(s), selected via checkbox.
  - ![diff](img/diff.svg) - compares selected snapshots.
  - ![setting](img/setting.svg) - opens pop-up with table properties that allows adjusting visibility and order of the columns.

### Create Snapshot
To create snapshot, click button ![plus](img/plus.svg). If chain graph is valid, snapshot will be created and named automatically. To use a custom name, rename the snapshot in the table afterward, or create it with [Save and Deploy](../1__Graph/readme.md#save-and-deploy).

### Delete Snapshot
To delete snapshot(s), mark all suitable rows with ticks in the snapshot table view and click ![delete](img/delete.svg) on control panel or select "**Delete**" option in actions menu for each row.

> ℹ️ Besides the UI option for manual deletion, a scheduled task automatically deletes snapshots older than the configured interval *(default is set to 14 days)*. Once deleted, these snapshots cannot be restored.

### Revert Chain to the Particular Snapshot

Select **Revert to** from the snapshot's actions menu and confirm. CIP restores the editable graph.
Each domain continues to run its deployed snapshot. To change the running version,
deploy the snapshot on the intended domain.

> ℹ️ In case there are unsaved changes in the chain and revert has been requested - the snapshot with all unsaved changes will be automatically created (saved) before reverting to the previous version.

### Open Snapshot Sequence Diagram
To build the sequence diagram by particular snapshot data, select "**Show Diagram**" option in actions menu. This will open new pop-up window with sequence diagram.

Sequence diagram could be exported via button **"Export"** with 3 output formats supported: **SVG**, **Mermaid** or **PlantUML**.

### Compare Snapshots
Select exactly two snapshots using the checkboxes and click ![diff](img/diff.svg) to open the **Chain compare** dialog.

> ℹ️ The dialog reuses the same comparison feature described in the **Compare Chains** section of [Chains](../readme.md) — the **Graph**, **Table**, and **Text** views, the color-coded element states, the **Previous change**/**Next change** navigation, and the fullscreen toggle — applied to the two selected snapshots instead of two chains.
