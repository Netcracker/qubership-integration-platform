# Getting Started

## Description

---

Cloud Integration Platform (CIP) connects systems that do not speak the same protocol or the same data format.
You describe each integration task as a **chain**: an ordered set of elements that receives a request, transforms
and routes the data, and returns a response. You design chains in the UI, and Apache Camel executes them on an
engine — so the design side and the execution side stay separate.

This walkthrough builds one minimal chain from an empty **Chains** page to a completed session. It takes you through
the parts of the product you use every day, and every other page in the documentation hangs off one of these steps.

## Five Terms to Know First

---

| Term                                                    | Meaning                                                                                                                                               |
|---------------------------------------------------------|-------------------------------------------------------------------------------------------------------------------------------------------------------|
| [Chain](../4__Glossary/readme.md#chain)                 | An integration configuration made of Apache Camel (or customized) modules, intended to perform one particular integration task.                       |
| [Element](../4__Glossary/readme.md#element)             | A single building block inside a chain — a trigger, a transformation, a sender, a container. You drag elements onto the graph from the library panel. |
| [Snapshot](../4__Glossary/readme.md#snapshot)           | A chain state captured at a particular moment. Snapshots are what you deploy; a chain cannot be deployed in an intermediate state.                    |
| [Deployment](../4__Glossary/readme.md#deployment)       | A snapshot placed onto a specific engine domain. Until a chain is deployed, nothing can trigger it.                                                   |
| [Engine domain](../4__Glossary/readme.md#engine-domain) | A Kubernetes deployment holding one or more engine pods. A chain deployed on a domain runs on every engine pod in that domain.                        |

The [Glossary](../4__Glossary/readme.md) covers the rest of the vocabulary.

## How a Chain Reaches an Engine

---

Every chain travels the same path, whichever elements it contains: you configure it in the UI, capture it as a
snapshot, and deploy that snapshot onto an engine domain.

![Chain configuration process diagram](img/Chain_Configuration_Proc.svg)

| #       | Step                | What happens                                                                                                                                                                                 |
|---------|---------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| 1       | Configuration in UI | You assemble the chain from elements — triggers, service calls, mappers, scripts — which together form a step-by-step instruction for the platform. A chain can also be imported rather than built by hand. |
| 2       | Snapshot            | The platform stores the chain's instructions as XML. A snapshot is both a save point and a version, so you can always return to an earlier one.                                               |
| 3, 4, 5 | Deployment          | Deploying a snapshot applies it to a particular engine with particular logging settings. Each engine then retrieves the chain details it needs from the catalog over REST.                     |
| 5       | GW Configuration    | An endpoint reachable from outside the cluster also needs gateway setup. That happens outside the platform and is handled by the group that owns the environment.                             |

The walkthrough below performs steps 1 through 3 in the UI.

## Build Your First Chain

---

The steps below use the Web UI. Where the VS Code Extension differs, the linked reference page says so.

### 1. Create the Chain

On the **Chains** page, click **"Create"** in the top right and select **"New chain"**. In the **"General Info"** tab,
enter a **Name**, then click **"Submit"** (or press **`Ctrl+Enter`**). Select **Open chain** before submitting to go
straight to the new chain.

**Labels**, **Description**, and the **"Extended Description"** tab are optional. See
[Chains](../../01__Chains/readme.md) for the full dialog.

### 2. Add an HTTP Trigger

Click the chain name in the table to open its [Graph](../../01__Chains/1__Graph/readme.md) — the blueprint-like
canvas where you assemble the chain.

Find **HTTP Trigger** in the left library panel and drag it onto the graph. Double-click it to open its
configuration, then on the **"Endpoint"** tab select the **"Custom"** URI source and enter `myChain` in **URI**.
The editor displays the route prefix separately. Leave **HTTP Methods** empty to allow all methods.

Before creating a snapshot, open **Parameters** and check both route settings. **External route**
is selected by default. Selecting **Private route** does not clear **External route**.
The internal engine endpoint remains available with any of these settings.

| Gateway registration | External route | Private route |
| --- | --- | --- |
| None (internal access only) | Clear | Clear |
| Private only | Clear | Select |
| Public only | Select | Clear |
| Both | Select | Select |

If route registration is disabled, ask your administrator which internal endpoint you can use.

See [HTTP Trigger](../../01__Chains/1__Graph/1__Elements_Library/6__Triggers/1__HTTP_Trigger/readme.md) for the
remaining tabs — request validation, failure response mapping, idempotency, and access control.

### 3. Add a Transformation

Drag a [Script](../../01__Chains/1__Graph/1__Elements_Library/5__Transformation/1__Script/readme.md) element onto the
graph, then connect it to the trigger: drop one element onto the other, or hover over the white dot on the trigger's
right border and drag a connection line to the Script.

Open the Script element and write the transformation on the **"Script"** tab in Groovy. This one replaces the
message body:

```groovy
exchange.getMessage().setBody("Body")
```

For field-by-field mapping between two schemas, use the
[Mapper](../../01__Chains/1__Graph/1__Elements_Library/5__Transformation/2__Mapper/readme.md) element instead.

### 4. Create a Snapshot

The graph saves chain configuration to the catalog database as you edit it, but editing is not the same as
versioning. The **"Unsaved changes"** label above **"Save and Deploy"** means the current graph is not in any
snapshot yet.

Open the **"Snapshots"** tab and click ![plus](../../01__Chains/2__Snapshots/img/plus.svg). If the graph is valid,
the snapshot is created and named **V1**; later snapshots increment the number. See
[Snapshots](../../01__Chains/2__Snapshots/readme.md) for renaming, reverting, and comparing versions.

### 5. Deploy to an Engine Domain

Open the **"Deployments"** tab and click **"Create deployment"**. Fill in:

- **Domains** — one or more engine domains to deploy the snapshot on. Select an existing domain, or type a name that
  does not exist yet to deploy on a new **Micro** domain. See
  [Domains](../../03__Admin_Tools/1__Domains/readme.md) for the difference between **Classic** and **Micro**.
- **Snapshot** — the version to deploy. Pick **V1**.

Click **"Deploy"**. The **Status** column moves from **_Progressing_** to **_Deployed_** once every requested engine
has confirmed. On **_Failed_**, hover over the engine's status to read the error.

> ℹ️ A chain must be deployed on at least one engine domain, otherwise it cannot be triggered.

### 6. Call the Endpoint

Use an endpoint that your client can reach on the domain you selected in step 5. Ask your platform
administrator for the base URL and any required credentials. The base URL includes the scheme and
host, without a route prefix or trailing slash.

| Client | Request URL for `myChain` |
| --- | --- |
| Inside the cluster with access to the engine service | `<engine-base-url>/routes/myChain` |
| Through a registered public or private gateway route | `<gateway-base-url>/cip-routes/myChain` |

For gateway access, use the gateway you selected in step 2. If you change the route settings, create and deploy a
new snapshot before calling the endpoint.

Send a GET request to the appropriate URL with the credentials your environment requires. If you
restricted **HTTP Methods**, use an allowed method. Check that the response body is `Body`, the value
set by the Script in step 3. This confirms that the example worked even if the session list is empty.

### 7. Inspect the Session (Optional)

Check **Session level** on the chain's [Logging](../../01__Chains/5__Logging/readme.md) tab.
**Off** and **Error** omit successful calls. **Info** can show the HTTP Trigger without the Script.
To inspect the Script, request **Debug** detail for one call.

Use synthetic data and check [Masking](../../01__Chains/6__Masking/readme.md) before capturing headers
and payloads. If your environment permits tracing, repeat the request with the HTTP header
`TraceMe: true`. This leaves the chain's logging settings unchanged. Session sampling can still
exclude the request.

Open [Sessions](../../01__Chains/4__Sessions/readme.md) and click the **ID** of the new session.
Select the Script element and compare the before and after values on the **Body** tab. The output
should be `Body`. If you cannot find the session or the Script step, see
**Symptoms** in [Troubleshooting](../../07__Troubleshooting/readme.md).

## Where to Go Next

---

**Building integrations.** Work through the element library from
[Graph](../../01__Chains/1__Graph/readme.md) — triggers, senders, routing, transformation, and grouping. Read
[Apache Camel Context Concept](../1__Apache_Camel_Context_Concept/readme.md) to understand
what the Exchange object carries between elements. When a chain has to call a real system, register it under
[Services](../../02__Services/readme.md) first.

**Recurring tasks.** [How To](../../05__How_To/readme.md) collects the discrete procedures: restricting a chain by
access control, switching connection management to MaaS, retrying a session from the middle.

**Administering the platform.** [Admin Tools](../../03__Admin_Tools/readme.md) covers domains,
[variables](../../03__Admin_Tools/2__Variables/readme.md), audit, import instructions, and access control.
[Observability](../../06__Observability/readme.md) covers the logs and metrics the platform produces,
[Troubleshooting](../../07__Troubleshooting/readme.md) maps symptoms to likely causes, and
[Features](../../08__Features/readme.md) documents system properties, token processing, retention, and
multitenancy.

**Understanding the platform.** [Architecture](../3__Architecture/readme.md) maps the components and says
where each kind of data lives. [Token Processing](../../08__Features/2__Token_Processing/readme.md) explains how
authentication tokens travel through a chain.

**Handling sensitive data.** Configure [Masking](../../01__Chains/6__Masking/readme.md) before a chain starts
logging payloads that contain credentials or personal data.
