# Services

## Description

---

Most of the integration flows consider calling a particular service. "Service" in the context of Cloud Integration Platform,
is an entity, that contains integration settings of real service, that exists inside or outside of it.
Integration settings, that are utilized by service consist of API specifications, environment addresses and properties, etc.
To integrate with the services, configured in the system, it is required to add and properly set up specific elements in the chain.

There are next possible service types, supported by the system:

- ![external](img/external.svg) [External](1__External/readme.md) - services available only via Egress Gateway. Usable in [Service Call](../01__Chains/1__Graph/1__Elements_Library/7__Senders/6__Service_Call/readme.md) and [AsyncAPI Trigger](../01__Chains/1__Graph/1__Elements_Library/6__Triggers/3__AsyncAPI_Trigger/readme.md) elements.
- ![internal](img/internal.svg) [Inner Cloud](2__Inner_Cloud/readme.md) - also called "Internal Services". Such services share same K8S environment
  with CIP and may be called directly. Usable in [Service Call](../01__Chains/1__Graph/1__Elements_Library/7__Senders/6__Service_Call/readme.md)
  and [AsyncAPI Trigger](../01__Chains/1__Graph/1__Elements_Library/6__Triggers/3__AsyncAPI_Trigger/readme.md) elements.
- ![implemented](img/implemented.svg) [Implemented](3__Implemented/readme.md) - custom services, usually created from [HTTP Trigger](../01__Chains/1__Graph/1__Elements_Library/6__Triggers/1__HTTP_Trigger/readme.md).
- ![context](img/context.svg) [Context](4__Context/readme.md) - database instance used for storing chain contexts, further enabling creation, retrieval and deletion of context data. Usable in [Context Storage](../01__Chains/1__Graph/1__Elements_Library/4__Services/1__Context_Storage/readme.md) element.
- ![mcp](img/mcp.svg) [MCP](5__MCP/readme.md) - services that expose chains as tools through the Model Context Protocol. Usable in [MCP Trigger](../01__Chains/1__Graph/1__Elements_Library/6__Triggers/10__MCP_Trigger/readme.md) elements.

### Services data model
![Services data model](img/class_diagram.svg)

Services consist of next entities:
- **API group** - services may have different groups of specifications, differentiated per business or technical logic. For example, one group may contain specifications, required for customer managements and another - for order managements. Not available for Context and MCP services.
- **API version** - contains standardized description of available operations. Not available for Context and MCP services.
- **Operation** - describes exact endpoint, related to particular business operation. Not available for Context and MCP services.
- **Environment** - Each Dev, QA or Production environment must have specific address by which service will be available for API calling. Depending on its type, service may have specific limitations for quantity of the environments:
  - **one** environment: for **Inner Cloud** and **Implemented services**.
  - **multiple** environments:  for **External services**.
  - **no** environments: for **Context** and **MCP services**

> ℹ️ Environment's address field for **http**-based services may be inactive, which means that route registration on Egress is globally disabled on environment level. In this case, registration must be performed manually.

### Editing a shared service project in VS Code

Upgrade VS Code extensions, Runtime Catalog imports, and Maven plugins that read a shared project before adding an API
version with the upgraded extension. The extension saves V103 API documents when it adds versions, including versions in
an existing historical group. Runtime Catalog, the Maven plugin, and VS Code releases 1.8.0 and 1.9.0 require the older
files. `CIP_EXPORT_LEGACY_FORMAT` changes archives exported by Catalog.

<a id="api-specification-status-lifecycle"></a>

### API Version Status Lifecycle
![API Version Status Lifecycle](img/spec_lc.svg)

API version statuses details:

🔵 **New** - initial state of API specification, uploaded manually or imported by service discovery.

🟢 **In Use** - status indicates that the API version is used within at least one chain.

🔴 **Deprecated** - this status indicates that such specification is outdated and won't be available for selection in newly added chain elements. Old elements, where specification with this status is already selected may still continue using it.

The **Usage incomplete** status appears in VS Code when the editor cannot check every chain and has found no callers for the
active version. When the warning appears beside **Used by**, the list shows the callers found so far. Restore access
to the chain files or fix invalid chain definitions, then refresh **API Groups**.

> ℹ️ **Notes:**
> - It is only possible to delete **deprecated** API specifications, not used in any chain.
> - See [API version selection](#api-version-selection) for how each format supplies its version.

## Process Initialization

---
- In CIP UI: after logging in to the Web UI, user can click directly on the "Services" section to start working with the related functionality.
- In CIP VSCode Extension: once the extension is launched, user should expand 'CIP' section (available on the left side of the window) and open **Services** in **CIP Explorer**. Expand **External**, **Internal**, **Implemented**, **Context**, or **MCP** to find a service.

### Import through Rocky

In the Web UI, an OpenAPI or AsyncAPI file can be attached to a Rocky chat with a request to import
the specification. The import card confirms the files and their service types. This task imports
specifications without creating a chain.

Rocky reuses an existing specification when its parsed content matches the attachment, excluding
`info.title`. Changing only the title does not create another service, API group, or
specification version. A changed version or API definition is handled as a different specification.

When several files are submitted, the result identifies each imported, reused, or failed file.
A partial import reports the failures and keeps the successfully imported specifications in the catalog.

## Data Storage

---

- In CIP UI: during the process of services creation, all the services will be stored in CIP catalog database and are available for export from UI.
- In VS Code Extension: service based configurations in VS Code are saved locally under a project folder or workspace directory configured by the user on file system of that machine. A service is a `*.service.cip.yaml`, `*.context-service.cip.yaml`, or `*.mcp-service.cip.yaml` file. API and API Group documents use
  `*.api.cip.yaml` and `*.api-group.cip.yaml`. VS Code also accepts
  `*.api.qip.yaml` and `*.api-group.qip.yaml`.

### Working with API versions

Each specification added from a source file requires a version that is unused in its API group. The catalog and the
VS Code extension reject duplicate versions and keep the existing operations and source files unchanged. Adding a
version to an older group in VS Code updates its list of API IDs and leaves its existing specifications in place.

GraphQL imports queries, mutations, and subscriptions from the schema's root types, including fields added with
`extend type`.

Both the catalog and VS Code block deletion of an API group while any chain references the group, its versions, or its
operations, and block deletion of a version while any chain references that version or its operations.

### Exporting service archives

The catalog exports External, Internal, and Implemented services as typed service, API group, and API files by
default. Each exported API version appears in one group's `content.apis` list. The same rule applies to services
included in a chain or project export.

Use a V103-capable VS Code extension to open these archives. When the recipient uses Runtime Catalog or
the Maven plugin at version 1.8.0 or 1.9.0, set `CIP_EXPORT_LEGACY_FORMAT=true` on the exporting catalog,
restart it, and export again.

If a selected version cannot be represented in the current format, the catalog returns HTTP `409 Conflict` with the
blocking service, group, and version IDs and the recommended recovery action:
- For an API with missing source files, restore the files before exporting that version, or export only unaffected
  versions. For a SOAP API already imported without required WSDL or XSD files, reimport the original archive with
  those files restored. Catalog keeps the version and operation IDs when the archive matches the saved version.
- For a historical version with saved operation schemas, legacy export is available when `CIP_EXPORT_LEGACY_FORMAT=true`
  is enabled on the catalog and the catalog has been restarted. Legacy export requires UTF-8 XML source files
  and service IDs that fit in legacy filenames; otherwise the catalog returns HTTP `409 Conflict` so the archive can be exported in the default format,
  which retains the original source bytes and IDs.

The catalog exports one transport per service. Appending an AsyncAPI version in VS Code requires a service with the
same transport, such as Kafka or AMQP.

Imports accept legacy, current, and mixed service archives in both modes.

### API ownership diagnostics in VS Code

VS Code reports diagnostics in **Problems** when an API document has no owning group or appears in more than one
group's `content.apis` list within the service folder. To clear the diagnostic, list the top-level `id` of the API in
exactly one group's `content.apis` array. The group must name the service in `content.parentId`. If the API
version has a historical `parentId`, use the same group ID there.

### API version selection

OpenAPI and AsyncAPI use `info.version` when it is present, taking precedence over any version in the filename. For
example, `orders-v2.0.0.yaml` declaring `info.version: 1.0.0` imports as version `1.0.0`. If you used filenames to
select versions in VS Code 1.8.0 or 1.9.0, update `info.version` to the intended version before uploading in the upgraded
extension.

WSDL, GraphQL, and Protobuf can carry a three-part version in the source filename, such as `payments-v2.3.4.proto`.
For an unversioned filename, both the catalog and VS Code assign the next automatic version in the group.

### Uploading API definitions as a ZIP

The web UI and VS Code accept a ZIP when you create an API group or add a version. In VS Code, upload one ZIP archive at a time without mixing it with other ZIP archives or loose files, and include all dependencies inside that archive. Keep the relative paths of the
API definition and its dependencies in the archive. Include the WSDL and XSD files referenced by a WSDL definition.
In VS Code, select a ZIP of up to 25 MiB and use Deflate compression or no compression. The archive can contain up to
1,024 entries and 100 MiB of expanded data. If a ZIP exceeds a limit, remove unused files and retry. When it contains
several API definitions, put each definition and its dependencies in a separate archive and upload them one at a time.

Both importers treat a Protobuf ZIP as one API version.

When you select individual files in VS Code, a `.proto` file that declares RPC methods supplies a version unless
another such file imports it directly or indirectly. Files with the same filename version form one API version
with their dependencies.
