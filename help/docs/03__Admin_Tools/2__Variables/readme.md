# Variables

> ⛔️ This functionality is not available via the VS Code Extension.

## Description

---
Variables are data items, which can be used in different places of Cloud Integration Platform like chain elements, services, configuration management settings, etc. Variable can contain any useful information for integration flows like namespace, RabbitMQ server address, etc.

There are two variable types:
- **Common** - commonly used type of variables. Their values are stored in the Consul and visible for user.
- **Secured** - variables, specifically derived to handle protected data (e.g. credentials). Such variables are stored in K8S secrets, and their values are hidden on respective tab.

> ℹ️ When it is required to refer to the secured variables, which are stored in **non-default secret**, it is required to specify their secret before their names with a "**:**" delimiter.

### Design Time Variables
Variables, that are specified on Admin Tools and referred within a chain via **"\#{"** combination, are considered to be **design time variables**.
Hence, when variable's value is updated on Admin Tools ("Variables" section) it won't be automatically picked up during chain execution. To make active chain utilize new design time variable's value, it is required to redeploy the chain or restart engine's pod.

When a design-time variable changes the destination of an external call on a micro domain with catalog-managed Istio routes, redeploy the chain. The catalog writes the destination to the Kubernetes egress route during deployment. Restarting the engine pod alone leaves that route in place.

Please refer to the syntax sample below for design time variables:

```text
#{variable_name}
#{secret_name:variable_name} //only for secured variables, stored in non-default secrets.
```

> ℹ️ **Note:** Recursive variables are not supported. If a variable's value contains a `#{...}` reference, the engine keeps that text as a literal string and does not resolve it.

### Runtime Variables
It is possible to configure **runtime variables**, so the chain will always pick up the actual variable value during processing. Redeploying the chain is not required when the variable is configured using the syntax described below:

- For **CIP fields** (where Apache Simple language is being utilized):

  ```text
  ${exchangeProperty.variables["variable_name"]}
  ${exchangeProperty.variables["secret_name:variable_name"]} //only for secured variables, stored in non-default secrets.
  ```

- For **Scripts** (that use Groovy language):

```groovy
  exchange.getProperty("variables").get("variable_name")
  exchange.getProperty("variables").get("secret_name:variable_name") //only for secured variables, stored in non-default secrets.
 ```
### Default Variables
There are currently two default variables, that are being specified as part of the installation:
- namespace
- tenant_id

Both variables will be available on Common variables tab in the application.

> ℹ️ Please note, that both variables will be restored with refreshed values during pod startup. Before operating with mentioned variables, it is strongly recommended to consult with technical team.

## Process Initialization

---

Default set of variables is being delivered as part of OOB. Additional variables (or updates for existing ones) could be added via "**Variables**" tab under "**Admin tools**" section.

## User Interface

---
### View Common Variables
In **Admin Tools**, expand **Variables** in the menu on the left and click **Common**. The table of common variables contains the following information and control elements:

- **Key** - non-editable name of the variable.
- **Value** - editable variable's value. The table shows the first line of the value and marks a longer value with "...".

**Control panel**

At the top of the table the following options are available:
  - **Search variables** - search box, finds variables by key or value.
  - ![refresh](img/sync.svg) - reloads the table.
  - ![filter](img/filter.svg) - opens the **Filter** dialog. You can filter common variables by **Key** and **Value**.
  - ![cloud-download](img/cloud-download.svg) - exports variables, selected via checkbox. The button is disabled until you select a variable.
  - ![cloud-upload](img/cloud-upload.svg) - opens pop-up, that allows to import variables.
  - ![delete](img/delete.svg) - deletes the variable(s), selected via checkbox.
  - **Add Variable** - opens the dialog for adding a common variable.

### View Secured Variables
In the menu on the left, click **Secured** under **Variables**. The table of secured variables contains the following information and control elements:

- **Secret** - name of the secret. The default secret has a **default** tag. Expand a secret to see its variables:
  - **Key** - non-editable name of the variable.
  - **Value** - variable's value, always shown as `*****`. You can replace the value, but the table never shows it.
- **Control panel** - panel, placed on the right top of the table. Provides next capabilities:
  - **Search secrets** - search box, finds secrets by name.
  - ![refresh](img/sync.svg) - reloads the table.
  - ![filter](img/filter.svg) - opens the **Filter** dialog. You can filter by **Key**, which matches secret names and variable names.
  - ![delete](img/delete.svg) - deletes the variable(s), selected via checkbox.
  - **Add Secret** - opens the dialog for creating a secret.

Each secret row provides this action:

* ![cloud-download](img/cloud-download.svg) - export secret as Helm Chart.

> ⚠️ The **default secret** is deprecated and disabled by default (`DEFAULT_SECRET_ENABLED=false`). While it is disabled, the table hides it and chains cannot resolve its variables. Move them to named secrets, as the warning above the table asks.

### Create Secret
To create a secret, which represents a **secured storage object in Kubernetes**, click **Add Secret**, enter its name, and click **Add**. The secret name must start with a lowercase ASCII letter and contain only lowercase ASCII letters, digits, and hyphens.

> ⚠️ Never **ever** attempt to override or re-create secret with the name "*cip-secured-variables-v2*", as it is reserved for **default** secret name. Any improper actions with default secret may lead to data corruption or system malfunction.

### Create Variable
To add a common variable, click **Add Variable**. In the dialog, enter a name and, optionally, a value, then click **Add**.

To add a secured variable, expand its secret and click ![Add variable](img/plus.svg) in the variable table header. Enter a name and, optionally, a value in the dialog, then click **Add**. The default secret has no such button, because you cannot add variables to it.

A variable name can contain ASCII letters, digits, hyphens, and underscores. A common variable name can also contain periods.

> ⚠️ Adding a variable with an existing name replaces its value.

The new variable appears at the top of the table, unless you sorted the table by a column. Reloading the table can change its position.

### Edit Variable Value
To edit a variable value, click the value field. Type the new value, then press **Enter** or click outside the field to save it. Press **Shift+Enter** to add a line break, or **Esc** to discard the change.

For a secured variable, the field opens empty. If you leave it empty, the stored value does not change.

### Delete Variable
To delete one variable, hover over its row, click ![delete](img/delete.svg) in that row, and confirm the operation.

To delete several variables, select their checkboxes, click ![delete](img/delete.svg) above the table, and confirm the operation. To delete every variable from a secret, expand the secret and select the checkbox in the header of its variable table. The secret itself is not removed.

### Export Variables
To export common variables, select their checkboxes and click ![cloud-download](img/cloud-download.svg). To export all listed variables, select the checkbox in the table header.

The browser downloads `common-variables.zip`, which contains `variables/common-variables.yaml`. The export does not include the `namespace` and `tenant_id` default variables.

### Download Secrets
To download a secret, click ![cloud-download](img/cloud-download.svg) on its row on the **Secured** tab. The browser downloads a `.yaml` file named after the secret.

> ⚠️ The file contains the secret's values in Base64 encoding, which is not encryption. Store the file securely.

### Import Variables
To import common variables, click ![cloud-upload](img/cloud-upload.svg) on the **Common** tab, choose a **.yaml** or **.yml** file, and click **Import**. To import only some of the variables, first click **Preview** and select them. If you select none, all variables in the file are imported.

A common variables export is a ZIP archive, so extract `variables/common-variables.yaml` from it before the import. To import the common variables in a chain export archive, use [chain import](../../01__Chains/readme.md).

YAML file sample:

```yaml
KAFKA_URL: "kafka.test-service:0000"
MAX_USER_COUNT: "10000"
namespace: "Cloud_space"
ENV_TYPE: "PROD"
"1": "1"
```
If there are Import Instructions configured for common variables that are going to be imported, system **ignores** them during the import process. Find more details about Import Instructions in the respective article: [Import Instructions](../4__Import_Instructions/readme.md).
> ℹ️ There are syntax specifics, that shall be considered:
>
> - every numeric key shall be wrapped with quotation marks.
> - both key and value will be imported with AS-IS letter cases.

As the result of the import, new variables will be published to the respective storages:

- **Consul** - for common variables.

Variable's values **will override** the ones that are currently available in the storages, if the variables names match.

## Data Storage

---

Each common variables are stored in Consul by the following path:

```text
config/{namespace}/cip-engine-configurations/variables/common/{variableName}
```

Secured variables are stored in K8S secrets.

## Configuration

---

Configuration could be done via CIP user interface or via native functionality of K8s / Consul.
