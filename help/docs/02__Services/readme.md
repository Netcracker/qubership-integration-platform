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
- **API Specification group** - services may have different groups of specifications, differentiated per business or technical logic. For example, one group may contain specifications, required for customer managements and another - for order managements. Not available for Context and MCP services.
- **API Specification** - contains standardized description of available operations. Not available for Context and MCP services.
- **Operation** - describes exact endpoint, related to particular business operation. Not available for Context and MCP services.
- **Environment** - Each Dev, QA or Production environment must have specific address by which service will be available for API calling. Depending on its type, service may have specific limitations for quantity of the environments:
  - **one** environment: for **Inner Cloud** and **Implemented services**.
  - **multiple** environments:  for **External services**.
  - **no** environments: for **Context** and **MCP services**

> ℹ️ Environment's address field for **http**-based services may be inactive, which means that route registration on Egress is globally disabled on environment level. In this case, registration must be performed manually.

### API Specification Status Lifecycle
![API Specification Status Lifecycle](img/spec_lc.svg)

API Specification statuses details:

🔵 **New** - initial state of API specification, uploaded manually or imported by service discovery.

🟢 **In Use** - status indicates that API Specification is utilized within at least one chain.

🔴 **Deprecated** - this status indicates that such specification is outdated and won't be available for selection in newly added chain elements. Old elements, where specification with this status is already selected may still continue using it.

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
`info.title`. Changing only the title does not create another service, specification group, or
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

When you add a specification from a source file, choose a version that is free in its API group. The catalog and the
VS Code extension reject duplicate versions and keep the existing operations and source files. Adding a version to an
older group in VS Code updates its list of API IDs and leaves its existing specifications in place.

GraphQL imports queries, mutations, and subscriptions from the schema's root types. This includes fields added
with `extend type`.

In the catalog and VS Code, remove chain references to an API group, its versions, and its operations before deleting the group.
Remove references to a version and its operations before deleting that version.

### Exporting service archives

The catalog exports External, Internal, and Implemented services as typed service, API group, and API files by
default. Each exported API version appears in one group's `content.apis` list. The same rule applies to services
included in a chain or project export.

If the catalog reports HTTP `409 Conflict`, open the error details to find the service, group, and version IDs.
For an API with missing source files, restore the files and retry, or export only unaffected versions.
For a historical version with saved operation schemas, use legacy export when the error recommends it. Ask the
catalog administrator to set `CIP_EXPORT_LEGACY_FORMAT=true` and restart the catalog. Runtime Catalog 1.8.0
requires UTF-8 XML source files and service IDs that fit in legacy filenames. If either condition prevents
export, use the default format to keep the original source files and IDs. Open that archive in a current
catalog or in VS Code.

The catalog can export one transport per service. When appending an AsyncAPI version in VS Code, choose a
service with the same transport, such as Kafka or AMQP.

Imports accept legacy, current, and mixed service archives in both modes.

### Fixing API ownership in VS Code

After editing API references by hand, open **Problems**. If an API has a missing owner or belongs
to multiple groups, open its file and copy the top-level `id`. In the same service folder, add
that ID to the intended group's `content.apis` list and remove it from the lists of any other
groups that contain it. Save the edited group files and check that the diagnostic clears.

### API version selection

OpenAPI and AsyncAPI use `info.version` when it is present. If an existing VS Code project uses a
versioned filename, set `info.version` to the version you want to import. For example,
`orders-v2.0.0.yaml` declaring `info.version: 1.0.0` imports as version `1.0.0`.

WSDL, GraphQL, and Protobuf can carry a three-part version
in the source filename, such as `payments-v2.3.4.proto`. For an unversioned filename, the catalog
assigns the next automatic version in the group. VS Code uses `1.0.0`.

When uploading a WSDL to the catalog, include the WSDL and XSD files it references. The catalog
needs those files to read operation schemas after the upload.

The catalog treats a Protobuf ZIP as one API version and uses its selected root source. In VS Code, a
`.proto` file that declares RPC methods supplies a version unless another such file imports it
directly or indirectly. Files with the same filename version form one API version with their dependencies.
