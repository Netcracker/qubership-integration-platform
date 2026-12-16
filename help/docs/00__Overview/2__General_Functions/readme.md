# General Functions

## Notifications
<ins>Web UI</ins>

Notifications ![bell](img/bell.svg) are implemented to communicate interactively with the user. It provides the ability to track the process of system changes. Notifications are divided into 3 types:

![Info](img/info-circle.svg) **Info** - informational messages, for example when service discovery completes or a chain is deployed successfully.

![Warning](img/exclamation-circle-warn.svg) **Warning** - warning messages, for example when a chain has the Draft deployment status.

![Error](img/close-circle.svg) **Error** - error messages, for example when a chain was not deployed or a required parameter is missing in a chain element.

Each notification has the following structure:
1. **Service** (optional) - name of the CIP service where the change occurred.
2. **Message** - the main content of the notifications.
3. **Stack trace** (optional) - in case of a technical error, provides the stack trace to help identify the root cause.
4. **Occurred** - date and time of the notification.

<ins>VS Code Extension</ins>

The extension uses the standard Visual Studio Code notification structure.

## Cloud Integration Platform Help
Cloud Integration Platform Help is a UI embedded guide on how to work with CIP. For each UI page or CIP element there is a particular help page.

To open CIP Help:

1. Log in to <ins>Web UI</ins>.
2. Navigate to some page or popup of some CIP element. Click icon ![question-circle](img/question-circle.svg) (for the page - top-right side, for the CIP element popup - top left side near the element type in curly brackets). The appropriate page opens in a new browser tab.
3. Use **pages navigation tree** on the left side of CIP Helper to go through the pages and the **"Search documentation..."** text field marked with ![search](img/search.svg) to find particular information by full-text search.

## Export/Import
**`⛔ Not available via the VS Code extension`**

CIP provides an ability to export ![download](img/cloud-download.svg) and import ![upload](img/cloud-upload.svg) different entities.
The export function supports both **legacy** and **new** formats for CIP artifacts.
Switching between legacy and new format option for export is possible via configuration of specific environment parameter
(for the correct parameter name, contact your system administrator).
The following tables specify the structure for CIP artifacts in the different supported formats.

<details><summary>Export - New Format</summary>

```text
Project root (git/SVN root, not included in zip-archive)
└── chains/                                                                    container for chains [1..1]
    └── {chain_id}/                                                            UUID of the chain [0..N]
        ├── {chain_id}.chain.cip.yaml                                          yaml configuration of the chain [1..1]
        └── resources/                                                         files the chain elements refer to [0..1]
            ├── {element_id}.element.script.cip.groovy                         groovy file for script module (if chain configuration contains script) [0..N]
            ├── {element_id}.element.mapper.cip.json                           json file with mapping configuration (if chain configuration contains mapper) [0..N]
            ├── {element_id}.before.script.cip.groovy                          groovy file for embedded scripting module in Service Call for preparing of request [0..N]
            ├── {element_id}.after-{response_code}.script.cip.groovy           groovy file for embedded scripting module in Service Call for response handling (by particular response code) [0..N]
            ├── {element_id}.before.mapper.cip.json                            json file for embedded Mapper in Service Call for preparing of request [0..N]
            └── {element_id}.after-{response_code}.mapper.cip.json             json file for embedded Mapper in Service Call for response handling (by particular response code) [0..N]
├── services/                                                                  container for services [1..1]
│   └── {service_id}/                                                          UUID of the service [1..N]
│       ├── {service_id}.service.cip.yaml                                      yaml configuration of the service (incl. env configs) [0..1]
│       ├── {service_id}.context-service.cip.yaml                              yaml configuration of the context service [0..1]
│       ├── {service_id}.mcp-service.cip.yaml                                  yaml configuration of the MCP service [0..1]
│       ├── {group_id}.api-group.cip.yaml                                      API group with references to its API versions [0..N]
│       ├── {api_id}.api.cip.yaml                                              API version and its operations [0..N]
│       └── resources/                                                         API source files at the relative paths declared by each API [0..N]
├── variables/                                                                 common CIP variables [1..1]
│   └── common-variables.yaml                                                  yaml file with list of common variables (will be exported every time if exist at least one variable) [0..1]
└── import-instructions.yaml                                               yaml configuration of the import instructions [0..1]
```

Each service directory holds one service file. External, Internal, and Implemented services all use
`{service_id}.service.cip.yaml`. The `$schema` field ends in `external-service`, `internal-service`, or
`implemented-service`, respectively.

Import also accepts historical `*.specification.cip.yaml` files and archives that mix historical and current formats.
Current export converts representable historical versions to `*.api.cip.yaml`. If a selected version cannot be
represented, export returns HTTP 409. See [Exporting service archives](../../02__Services/readme.md#exporting-service-archives)
for the supported formats and recovery steps.

An API group lists the IDs of its API versions in `content.apis`. Each API belongs to one group. The
`content.specifications[].filePath` value is relative to `resources/`. New exports normally place sources under
`resources/source-{api_id}/` (for example `source-payments/openapi.yaml`), and reexport preserves the relative
paths recorded by an imported API.
Existing projects can also contain `*.specification-group.cip.yaml` and `*.specification.cip.yaml` files, including
groups that refer to API versions from both formats.

> ℹ️ Before the move to the CIP namespace, these files ended in `.qip.yaml` and declared
> `http://qubership.org/schemas/product/qip/<type>`. Import accepts both `*.qip.yaml` and `*.cip.yaml` files, and both
> `$schema` values.

</details>

<details><summary>Export - Legacy Format</summary>

The chain examples below use `CIP_EXPORT_LEGACY_RESOURCE_NAMES=true`. With the default setting, legacy
exports use the `*.script.cip.groovy` and `*.mapper.cip.json` chain resource names shown above.

```text
Project root (git/SVN root, not included in zip-archive)
└── chains/                                                                    container for chains [1..1]
    └── {chain-id}/                                                            UUID of the chain [0..N]
        ├── chain-{chain_id}.yaml                                              yaml configuration of the chain [1..1]
        ├── script-{module_id}.groovy                                          groovy file for script module (if chain configuration contains script) [0..N]
        ├── script-before-{service_call_id}.groovy                             groovy file for embedded scripting module in Service Call for preparing of request [0..N]
        ├── script-{response code}-{module_id}.groovy                          groovy file for embedded scripting module in Service Call for response handling (by particular response code) [0..N]
        ├── mappingDescription-{module_id}.json                                json file with mapping configuration (if chain configuration contains mapper) [0..N]
        ├── mappingDescription-before-{module_id}.json                         json file for embedded Mapper in Service Call for preparing of request [0..N]
        └── mappingDescription-{response code}-{module_id}.json                json file for embedded Mapper in Service Call for response handling (by particular response code) [0..N]
├── services/                                                                  container for services [1..1]
│   └── {service_id}/                                                          UUID of the service [1..N]
│       ├── service-{service_id}.yaml                                          yaml configuration of the chain (incl. env configs) [1..1]
│       ├── specGroup-{specification_group_id}.yaml                            yaml configuration of the specification group [0..N]
│       ├── specification-{specification_id}.yaml                              yaml configuration of the API Specification [0..N]
│       └── source-{specification_id}/                                         container for specifications of the group [0..N]
│           └── {specification_name}.{json|yaml|wsdl|xsd}                      swagger | asyncAPI | wsdl specification source file [1..N]
├── variables/                                                                 common CIP variables [1..1]
│   └── common-variables.yaml                                                  yaml file with list of common variables (will be exported every time if exist at least one variable) [0..1]
└── import-instructions.yaml                                               yaml configuration of the import instructions [0..1]
```

</details>

### Import Validation Schema Files

An imported chain can reference JSON validation schemas stored in files for these elements:

| Element and tab                        | YAML field for the file reference                        | Inline schema field                    |
|----------------------------------------|----------------------------------------------------------|----------------------------------------|
| HTTP Trigger: **Validate Request**     | `properties.validationSchemaFilename`                    | `properties.validationSchema`          |
| AsyncAPI Trigger: **Validate Request** | `properties.after[n].validationSchemaFilename`           | `properties.after[n].schema`           |
| Service Call: **Validations**          | `properties.afterValidation[n].validationSchemaFilename` | `properties.afterValidation[n].schema` |

In the table, `[n]` represents an entry in the corresponding list.

Place each schema file in the chain directory or its `resources` folder in the import archive. Set `validationSchemaFilename` to the file name. For a filename without a path, the importer looks in the chain directory first and then in `resources`. A missing referenced file causes the chain import to fail.

The importer reads the specified filename; it does not generate one. The following names are examples:

- HTTP Trigger: `<element-id>.validate-request.schema.cip.json`
- AsyncAPI Trigger: `<element-id>.validate-<message-id>.schema.cip.json`
- Service Call: `<element-id>.validate-<code>-<content-type>.schema.cip.json`

For the Service Call example pattern, the content-type part omits parameters and uses a hyphen in place of the slash. For example, `application/json; charset=utf-8` becomes `application-json` in the filename.

The following fragments show where to add the reference in each element's properties. The message and response values are examples.

HTTP Trigger:

```yaml
properties:
  validationSchemaFilename: request.schema.cip.json
```

AsyncAPI Trigger:

```yaml
properties:
  after:
    - code: OrderCreated
      label: OrderCreated
      validationSchemaFilename: order-created.schema.cip.json
```

Service Call:

```yaml
properties:
  afterValidation:
    - id: 200-application/json
      code: "200"
      label: 200-application/json
      contentType: application/json
      type: responseValidation
      validationSchemaFilename: response-200-application-json.schema.cip.json
```

> ℹ️ Inline schemas remain supported. If both an inline schema and a file reference are present, import uses the file. Web UI export keeps these schemas in the chain YAML.

## Filters

There is filtering functionality available for most of the column tables, utilized across different pages. Click the ![filter](img/filter.svg) button and enter the following values in the filter popup:
- Column
- Condition
- Value

It is possible to specify multiple filtering conditions via "**Add filter**" button. When filters are applied, button "**Filter**" will have a small counter indicator, showing the number of active filters.

>ℹ️ Every new filter rule is handled via **AND** operator.

It is also possible to remove particular filter via ![delete](img/delete.svg) button or remove all filters via "**Clear All**" button.

## Table Sorting

For some table columns the following sort options are available:
- ![caret-up](img/caret-up.svg) Sort Ascending
- ![caret-down](img/caret-down.svg) Sort Descending

## Table Settings

Most of the tables in the system can be adjusted not only by extending/shrinking column size, but also by controlling each column's visibility and sequence. To do so, click the gear button ![setting](img/setting.svg) at the top of the table and adjust properties accordingly. Some of the columns can't be hidden or moved - this is explained for exact columns in respective pages.

The following table settings are saved locally by the browser and restored when you reopen the table or reload the page:
- Filter rules entered in the filter dialog.
- Column filters in table headers, sorting, column visibility and order, and column width.

Search text and selected rows are not saved.

Click **Reset** in the column settings pop-up to restore the table's default columns and widths and clear its filters and sorting. To clear all saved UI preferences for the host, see [Reset UI Configuration](#reset-ui-configuration).

## View User Details
**`⛔ Not available via the VS Code extension`**

Click the user icon ![user](img/user.svg) at the top right of the screen to see user and tenant details:
- username
- user email
- tenant name
- tenant ID

The tenant is set during login, when you select the domain.

## Go to Home Page
**`⛔ Not available via the VS Code extension`**

To return to the home page from any screen, click the CIP logo ![CIP logo](img/logo.svg) in the top-left corner of the header. The home page is the **Chains** list, which shows all chains and chain folders.

## Switch between Blue and Green versions
**`⛔ Not available via the VS Code extension`**

To switch between Blue and Green configuration versions in CIP, use the selector at the top right of the screen. This selector is only visible on environments, properly configured for Blue/Green approach.

## Reset UI Configuration
**`⛔ Not available via the VS Code extension`**

The system saves the state of some UI elements while the user works with them. Such elements are mentioned below:
- [Table settings](#table-settings).
- **Left panel** for sections "Services", "Admin Tools", "Dev Tools" - expanded or collapsed view.

To clear all saved UI preferences for the host and reload the page, click user icon ![user](img/user.svg) on top right of the screen and then click ![redo](img/redo.svg) **Reset UI preferences** button.

## Theme Settings
<ins>Web UI</ins>

To choose the interface theme, click the user icon ![user](img/user.svg) at the top right of the screen. The popup includes a **Theme** selector with the following options:
- ![desktop](img/desktop.svg) – System (default); automatically follows the theme of your operating system (light or dark mode).
- ![sun](img/sun.svg) – Light; applies a bright background with dark text.
- ![moon](img/moon.svg)  – Dark; applies a dark background with light text.
- ![eye](img/eye.svg)  – HC (high contrast); maximizes color contrast for better readability.

<ins>VS Code Extension</ins>

In the VS Code Extension, the interface theme cannot be changed separately. It automatically follows the theme selected in Visual Studio Code.
