# Access Control

> ⛔️ This functionality is not available via the VS Code Extension.

## Description

---
The **Access Control** tab lists every endpoint that a chain exposes through an
[HTTP Trigger](../../01__Chains/1__Graph/1__Elements_Library/6__Triggers/1__HTTP_Trigger/readme.md),
together with its access control settings. From this one page, without opening each chain, you can:

- review the access control type, roles, and ABAC parameters of every endpoint;
- add roles to endpoints or remove them, which also switches an endpoint between **NONE** and **RBAC**;
- redeploy the changed chains so that the new settings take effect. A redeploy keeps the chain's current deployment settings, such as engine domains and logging.

For how the engine checks access on a call, and how to set up the matching policies, see
[Set Up Chain Availability via Access Control](../../05__How_To/2__Set_Up_Chain_Availability_Via_Access_Control/readme.md).

## Process Initialization

---
Open **Admin Tools** and select **Access Control** in the left menu.

## User Interface

---

### View Table

Each row of the table is one endpoint, that is, one HTTP Trigger of a chain. The table has the following columns:

- **Endpoint** - the path configured in the HTTP Trigger. Click it to open the HTTP Trigger on the chain graph in a new browser tab.
- **Type** - the route type of the endpoint: **External**, **Private**, **External, Private**, or **Internal**.
- **Access Control Type** - **RBAC**, **ABAC**, or **NONE**.
- **Roles** - the roles of an **RBAC** endpoint, shown as blue tags. For other types, the column shows a dash.
- **Attributes** - for an **ABAC** endpoint, a **Details** link that opens the **ABAC Parameters** window. The window shows **Resource Type**, **Operation**, and **Resource Map** or **Resource String** in read-only mode. For other types, the column shows a dash.
- **Chain** - the name of the chain that exposes the endpoint. Click it to open the chain.
- **Chain Status** - the deployment status of the chain.

A highlighted row belongs to a deployed chain that has unsaved changes: changes that are not deployed yet, such as roles added on this page.

**Toolbar**

The toolbar above the table has the following controls:

- **Search access control** - finds rows by endpoint path, chain name or ID, element ID, role, access control type, route type, or chain status.
- ![Filter](img/filter.svg) - opens the **Filter** dialog. You can filter by **Endpoint**, **Type**, **Access Control Type**, **Roles**, **Chain**, and **Chain Status**.
- ![Column settings](img/setting.svg) - opens the column settings.
- ![Select Unsaved Chains](img/check-square.svg) **Select Unsaved Chains** - selects every highlighted row.
- ![Redeploy](img/send.svg) **Redeploy** - redeploys the chains of the selected rows. See [Redeploy](#redeploy).
- ![Add Roles](img/plus.svg) **Add Roles** - adds roles to the selected endpoints. See [Add Roles](#add-roles).
- ![Delete Roles](img/minus.svg) **Delete Roles** - removes roles from the selected endpoints. See [Remove Roles](#remove-roles).
- ![Refresh](img/redo.svg) **Refresh** - reloads the table.

> ℹ️ **Redeploy** is shown only to users with permission to create deployments. **Add Roles** and **Delete Roles** are shown only to users with permission to update chains.

### View Details

Click a row, outside its links and checkbox, to open the **Endpoint Details** panel. It repeats the columns of the table and adds:

- **Unsaved Changes** - a label shown when the row is highlighted.
- **Chain ID** - the identifier of the chain that exposes the endpoint.

### Add Roles

1. Select one or more endpoints in the table.
2. Click ![Add Roles](img/plus.svg) **Add Roles**. The **Add Roles** window opens.
3. In **Roles**, type each new role and press Enter.
4. To make the change take effect right away, check **Redeploy selected chain to apply changes**.
5. Click **Save**.

The **Roles** field starts with the roles that the selected endpoints already have. These roles can't be removed in this window. Saving gives every selected endpoint all the roles in the field, in addition to its own:

- An **RBAC** endpoint keeps its access control type.
- A **NONE** endpoint becomes **RBAC**.
- An **ABAC** endpoint is skipped. If every selected endpoint is **ABAC**, the window doesn't open, and the notification **"Can't apply roles to ABAC endpoint"** appears.

> ℹ️ With several endpoints selected, the "Roles" field holds the roles of all of them, so each endpoint also receives the roles of the others.

### Remove Roles

1. Select one or more endpoints in the table.
2. Click ![Delete Roles](img/minus.svg) **Delete Roles**. The **Remove Roles** window opens.
3. In **Roles**, select the roles to remove. The list holds every role of the selected endpoints.
4. To make the change take effect right away, check **Redeploy selected chain to apply changes**.
5. Click **Delete**.

The selected roles are removed from every selected endpoint that has them:

- An **RBAC** endpoint that has no roles left becomes **NONE**.
- A **NONE** endpoint has no roles, so it doesn't change.
- An **ABAC** endpoint is skipped, the same way as in [Add Roles](#add-roles).

### Role Update and Redeploy Failures

The **Add Roles** and **Remove Roles** windows save the roles of all selected endpoints or of none. If one selected endpoint can't be updated, for example because its HTTP Trigger was deleted, the operation fails and no endpoint changes.

With **Redeploy selected chain to apply changes** checked, the roles are saved first, and then the chains are redeployed. A failed redeploy doesn't undo the saved roles. Instead, the notification **"Roles updated, but some chains were not deployed"** or **"Roles deleted, but some chains were not deployed"** appears. The chains that failed stay highlighted, so you can [redeploy](#redeploy) them later.

### Redeploy

A role change takes effect only after its chain is redeployed. Redeploy from this page, or from the
[Deployments](../../01__Chains/3__Deployments/readme.md) tab of the chain.

1. Select the highlighted rows to redeploy. To select all of them, click ![Select Unsaved Chains](img/check-square.svg) **Select Unsaved Chains**.
2. Click ![Redeploy](img/send.svg) **Redeploy**, and confirm in the **Redeploy Chains** window.

**Redeploy** is available only when every selected row is highlighted.

Every selected chain is redeployed, even when another one fails. When all of them succeed, the notification **"Selected chains are deployed."** appears. Otherwise, the error notification names each chain that failed, and the table reloads. A chain that failed stays highlighted.

## Configuration

---
The table is built from the HTTP Triggers of all existing chains. It needs no configuration of its own.
