# Variables

> ⛔️ This functionality is not available via the VS Code Extension.

## Description

---
Variables are named values that chain elements, services, and configuration settings in Cloud Integration Platform can refer to, such as a namespace or a RabbitMQ server address. There are two variable types:

- **Common** - general-purpose variables. Their values are stored in Consul and are visible to users.
- **Secured** - variables for protected data, such as credentials. They are stored in Kubernetes secrets, and the UI never shows their values.

From the **Variables** tabs you can:

- add, edit, and delete common and secured variables;
- create secrets for secured variables;
- export and import common variables;
- download a secret as a file.

> ℹ️ To refer to a secured variable stored in a **non-default secret**, put the secret name before the variable name, separated by a colon (**:**).

### Design Time Variables

A variable that a chain refers to with the `#{...}` syntax is a **design time variable**:

```text
#{variable_name}
#{secret_name:variable_name} //only for secured variables, stored in non-default secrets.
```

A running chain doesn't pick up a new value of a design time variable on its own. To apply the new value, redeploy the chain or restart the engine pod.

When a design-time variable changes the destination of an external call on a micro domain with catalog-managed Istio routes, redeploy the chain. The catalog writes the destination to the Kubernetes egress route during deployment. Restarting the engine pod alone leaves that route in place.

> ℹ️ Recursive variables are not supported. If a variable's value contains a `#{...}` reference, the engine keeps that text as a literal string and does not resolve it.

### Runtime Variables

A chain reads the current value of a **runtime variable** during processing, so you don't need to redeploy it after the value changes. Use the following syntax:

- In **CIP fields** that use the Apache Simple language:

  ```text
  ${exchangeProperty.variables["variable_name"]}
  ${exchangeProperty.variables["secret_name:variable_name"]} //only for secured variables, stored in non-default secrets.
  ```

- In **scripts** written in Groovy:

  ```groovy
  exchange.getProperty("variables").get("variable_name")
  exchange.getProperty("variables").get("secret_name:variable_name") //only for secured variables, stored in non-default secrets.
  ```

### Default Variables

The installation creates two default common variables:

- `namespace`
- `tenant_id`

> ℹ️ Both variables are restored with refreshed values during pod startup. Consult the technical team before you rely on or change them.

## Process Initialization

---
Open **Admin Tools**, expand **Variables** in the left menu, and select **Common** or **Secured**. A default set of variables is delivered out of the box. You add and update variables on these two tabs.

## User Interface

---

### View Common Variables

Each row of the table on the **Common** tab is one variable. The table has the following columns:

- **Key** - the name of the variable. It can't be changed.
- **Value** - the value of the variable. The table shows its first line and marks a longer value with "...". Click the value to edit it.

**Toolbar**

The toolbar above the table has the following controls:

- **Search variables** - finds variables by key or value.
- ![Refresh](img/sync.svg) **Refresh** - reloads the table.
- ![Filter](img/filter.svg) - opens the **Filter** dialog. You can filter by **Key** and **Value**.
- ![Export](img/cloud-download.svg) **Export selected variables** - downloads the selected variables. See [Export Common Variables](#export-common-variables).
- ![Import](img/cloud-upload.svg) **Import variables** - adds variables from a file. See [Import Common Variables](#import-common-variables).
- ![Delete](img/delete.svg) **Delete selected variables** - deletes the selected variables. See [Delete Variables](#delete-variables).
- **Add Variable** - adds a variable. See [Add Common Variable](#add-common-variable).

Each row also has a ![Delete](img/delete.svg) button, which appears when you hover over the row.

### View Secured Variables

Each row of the table on the **Secured** tab is one secret. The default secret has a **default** tag. Expand a secret to see its variables, which have the following columns:

- **Key** - the name of the variable. It can't be changed.
- **Value** - always shown as `*****`. You can replace the value, but the table never shows it.

> ⚠️ The **default secret** is deprecated and disabled by default (`DEFAULT_SECRET_ENABLED=false`). While it is disabled, the table hides it and chains cannot resolve its variables. Move them to named secrets, as the warning above the table asks.

**Toolbar**

The toolbar above the table has the following controls:

- **Search secrets** - finds secrets by name.
- ![Refresh](img/sync.svg) **Refresh** - reloads the table.
- ![Filter](img/filter.svg) - opens the **Filter** dialog. You can filter by **Key**, which matches secret names and variable names.
- ![Delete](img/delete.svg) **Delete selected variables** - deletes the selected variables. See [Delete Variables](#delete-variables).
- **Add Secret** - creates a secret. See [Create Secret](#create-secret).

**Row actions**

- ![Export](img/cloud-download.svg) **Export secret as Helm Chart** - on a secret row. See [Download Secrets](#download-secrets).
- ![Add variable](img/plus.svg) **Add variable** - in the header of a secret's variable table. See [Add Secured Variable](#add-secured-variable).
- ![Delete](img/delete.svg) - on a variable row, appears when you hover over the row.

### Create Secret

A secret is a secured storage object in Kubernetes that holds secured variables.

1. On the **Secured** tab, click **Add Secret**. The **Add Secret** window opens.
2. In **Name**, enter the secret name. It must start with a lowercase ASCII letter and contain only lowercase ASCII letters, digits, and hyphens.
3. Click **Add**.

The notification **Secret "secret_name" created** appears. If a secret with this name already exists, it is left unchanged.

> ⚠️ Never try to override or re-create the secret named `cip-secured-variables-v2`, which is reserved for the **default** secret. Improper actions with the default secret may lead to data corruption or system malfunction.

### Add Common Variable

1. On the **Common** tab, click **Add Variable**. The **Add Variable** window opens.
2. In **Name**, enter the variable name. It can contain ASCII letters, digits, hyphens, underscores, and periods.
3. Optionally, enter a **Value**.
4. Click **Add**.

The notification **"Variable added"** appears, and the variable is shown at the top of the table, unless you sorted the table by a column. Reloading the table can change its position.

> ⚠️ Adding a variable with an existing name replaces its value.

### Add Secured Variable

1. On the **Secured** tab, expand the secret.
2. In the header of its variable table, click ![Add variable](img/plus.svg) **Add variable**. The **Add Variable** window opens.
3. In **Name**, enter the variable name. It can contain ASCII letters, digits, hyphens, and underscores, but not periods.
4. Optionally, enter a **Value**.
5. Click **Add**.

The notification **"Variable added"** appears, and the variable is shown at the top of the secret's table, unless you sorted the table by a column. Reloading the table can change its position.

The default secret has no **Add variable** button in the UI, even when `DEFAULT_SECRET_ENABLED=true`. To add variables through the API, see [Secured Variables API](#secured-variables-api).

> ⚠️ Adding a variable with an existing name replaces its value.

### Edit Variable Value

1. Click the value of the variable.
2. Type the new value. Press **Shift+Enter** to add a line break.
3. Press **Enter** or click outside the field to save the value. To discard the change instead, press **Esc**.

For a secured variable, the field opens empty. If you leave it empty, the stored value does not change.

### Delete Variables

To delete one variable:

1. Hover over its row and click ![Delete](img/delete.svg).
2. In the confirmation window, click **Delete**.

To delete several variables:

1. Select their checkboxes. To delete every variable from a secret, expand the secret and select the checkbox in the header of its variable table.
2. Click ![Delete](img/delete.svg) **Delete selected variables** above the table.
3. In the confirmation window, click **Delete**.

Deleting all variables from a secret doesn't remove the secret itself. The [default variables](#default-variables) are restored during pod startup.

### Export Common Variables

1. On the **Common** tab, select the variables to export. To select all listed variables, select the checkbox in the table header.
2. Click ![Export](img/cloud-download.svg) **Export selected variables**. The button is disabled until you select a variable.

The browser downloads `common-variables.zip`, which contains `variables/common-variables.yaml`. The export does not include the `namespace` and `tenant_id` default variables.

### Download Secrets

1. On the **Secured** tab, find the row of the secret.
2. Click ![Export](img/cloud-download.svg) **Export secret as Helm Chart**.

The browser downloads a `.yaml` file named after the secret.

> ⚠️ The file contains the secret's values in Base64 encoding, which is not encryption. Store the file securely.

### Import Common Variables

1. On the **Common** tab, click ![Import](img/cloud-upload.svg) **Import variables**. The **Import variables** window opens.
2. Drag a **.yaml** or **.yml** file into the window, or click to choose it.
3. Optionally, to import only some of the variables, click **Preview** and select them. If you select none, all variables in the file are imported.
4. Click **Import**.

The notification **"Imported successfully"** appears. The imported variables are written to Consul and override existing variables with the same names. Variables that [Import Instructions](../4__Import_Instructions/readme.md) mark to be ignored are not imported.

A common variables export is a ZIP archive, so extract `variables/common-variables.yaml` from it before the import. To import the common variables in a chain export archive, use [chain import](../../01__Chains/readme.md).

YAML file sample:

```yaml
KAFKA_URL: "kafka.test-service:0000"
MAX_USER_COUNT: "10000"
namespace: "Cloud_space"
ENV_TYPE: "PROD"
"1": "1"
```

> ℹ️ **Notes:**
>
> - Wrap every numeric key in quotation marks.
> - Keys and values keep their letter case on import.

## Secured Variables API

When `DEFAULT_SECRET_ENABLED=true`, direct Catalog API callers can manage variables in the default secret through `/api/v1/cip/variables-management/secured-variables`:

- `GET` returns the variable names. It does not return their values.
- `POST` accepts a JSON object of variable names and values. It adds new names and replaces values for names that already exist.
- `PATCH /{securedVariableName}` updates an existing variable with the value in the request body.
- `DELETE?variablesNames=<name>` deletes the named variable. Repeat the `variablesNames` parameter to delete multiple variables.

The UI does not show an **Add variable** control for the default secret.

## Data Storage

---

- Each common variable is stored in Consul by the following path:

  ```text
  config/{namespace}/cip-engine-configurations/variables/common/{variableName}
  ```

- Secured variables are stored in Kubernetes secrets.

## Configuration

---
You can configure variables in the CIP user interface or with the native tools of Kubernetes and Consul.
