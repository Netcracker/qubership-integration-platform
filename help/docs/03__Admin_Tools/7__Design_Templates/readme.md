# Design Templates

> ⛔️ This functionality is not available via the VS Code Extension.

## Description

---

This page allows to manage templates, that could be utilized as part of chain document generation process. Every template from the table is available for all system users.

## Process Initialization

---

Custom templates must be manually uploaded via import functionality available on **Admin Tools** → **Design Templates** window.

## User Interface

---
### View Templates
To view all templates, available in the system, navigate to "**Admin Tools**" and then select "**Design Templates**" tab. This tab contains a table with next columns and elements:

- **Name** - template name.
- **Type** - shows type of the template:
  - **Built-in** - template, that comes with the build. Such template can't be removed.
  - **Custom** - custom template, uploaded manually.
- **Created At** - template creation datetime.

**Control panel**

At the top of the table the following options are available:
  - **Search templates** - search box, provides ability to find respective data in the table.
  - ![filter](img/filter.svg) - opens the **Filter** dialog. You can filter templates by **Name**, **Type**, and **Created At**.
  - ![delete](img/delete.svg)- deletes selected templates.
  - ![setting](img/setting.svg)- opens pop-up with table properties that allows to adjust visibility and sequence of columns except **Name**.
  - ![cloud-download](img/cloud-download.svg) - exports selected templates in Markdown.
  - **Create Template** - opens the template creation dialog.

### Add Template
Click **Create Template** on the table control panel to open the dialog. Drag a template file into the upload area and select **Create**. The template appears in the table and is available for selection during document generation for any chain.

## Data Storage

---

Data is being stored in CIP Database.

## Configuration

---

Configuration is done by utilizing Cloud Integration Platform user interface capabilities.

