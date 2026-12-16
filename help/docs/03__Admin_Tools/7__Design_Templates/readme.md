# Design Templates

> ⛔️ This functionality is not available via the VS Code Extension.

## Description

---

"Design Templates" page allows you to manage templates, that could be utilized as part of chain document generation process. Every template from the table is available for all system users.

## Process Initialization

---

To add a custom template, upload a FreeMarker (`.ftl`) file under **Admin Tools** → **Design Templates**.

## User Interface

---
### View Templates
To view all templates, available in the system, navigate to "**Admin Tools**" and then select "**Design Templates**" tab. This tab contains a table with next columns and elements:

- **Name** - template name.
- **Type** - shows type of the template:
  - **`Built-in`** - template, that comes with the build. Such template can't be removed.
  - **`Custom`** - custom template, uploaded manually.
- **Created At** - template creation datetime.

**Control panel**

Your permissions determine whether you see the export, delete, and create buttons.

- **Search templates** - Type a name or template type to narrow the list.
- ![Filters](img/filter.svg) **Filters** - Filter by **Name**, **Type**, or **Created At**.
- ![Column settings](img/setting.svg) **Column settings** - Show, hide, or reorder columns. **Name** stays first. **Created At** is hidden by default.
- ![Export selected template](img/cloud-download.svg) **Export selected template** - Select exactly one template to download it as an `.ftl` file.
- ![Delete selected templates](img/delete.svg) **Delete selected templates** - Select one or more custom templates and confirm deletion. Selecting a built-in template disables this button.
- **Create Template** - Open the dialog to upload a custom template.

### Create a template

1. Click **Create Template** above the table.
2. In the **Create Template** dialog, drag one `.ftl` file into the upload area or click the area to choose a file.
3. Review **Name** and change it if needed. If you leave the field blank before attaching the file, it defaults to the filename without `.ftl`.
   Choose a unique name using only letters (A–Z, a–z), digits (0–9), periods, underscores, or hyphens.
4. Click **Create**.

The template appears in the table as **Custom**. You can select it under **Generate DDS** for any chain.
See [Generate Document by Template](../../01__Chains/1__Graph/readme.md#generate-document-by-template).

## Data Storage

---

Data is being stored in CIP Database.

## Configuration

---

Configuration is done by utilizing Cloud Integration Platform user interface capabilities.
