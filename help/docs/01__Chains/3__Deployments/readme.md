# Deployments
> ⛔️ This functionality is not available via the VS Code Extension.

## Description

---

To make a chain available for usage, its snapshot shall be deployed on the specific Engine via "**Deployments**" tab. For the chain only one deployment instance is applicable, but chain can be deployed on different engine domains.

## Process Initialization

---

Mentioned functionality is available on "**Deployments**" tab, that could be found under each particular Chain within CIP UI.

## User Interface

---

### Deploy through Rocky

With a chain open, a request such as `Deploy this chain to domain default` starts the deployment conversation.
Rocky asks for confirmation before replacing an existing deployment, then automatically asks for the session logging level.
The level choices correspond to Off, Error, Info, and Debug. Other logging settings keep their existing values.

Deployment questions, action labels, and results follow the language of the request.
Chain names, domains, snapshot names, logging levels, and statuses appear in bold; identifiers appear as inline code.
Catalog names and identifiers retain their original values. The logging question and selected answer remain visible
after reopening the chat or reloading the page.

If language detection or translation fails, the deployment conversation uses English.
An incomplete deployment offers a status refresh; a failed deployment retains its diagnostic information.

### View Deployments Tab
Under the chain it is possible to navigate on "**Deployments**" tab. The following information about deployments is available:
- **Snapshot**: Displays the deployed version (e.g., _V1.2_ ).
- **Domain**: Shows the domain hosting the deployed snapshot. Domains of **Micro** type (see [Domains](../../03__Admin_Tools/1__Domains/readme.md)) display a **`micro`** tag next to the name.
- **Status**: IP address indicating deployment success or failure via color-coded labels:
  - ![sync-blue](img/sync-blue.svg) **_Progressing_** - deployment is in progress. There are engines which haven't received finalized status yet.
  - ![check-circle-green](img/check-circle-green.svg) **_Deployed_** - chain data has been successfully deployed on all requested engines.
  - ![close-circle-red](img/close-circle-red.svg) **_Failed_** - deployment failed on one or multiple engines. Error details are available by hovering the mouse over engine's status.
  - ![exclamation-circle-warn](img/exclamation-circle-warn.svg) **_Warning_** - deployment completed with warnings. Additional details are available by hovering over the corresponding engine's status.
  - ![minus-circle](img/minus-circle.svg) **_Removed_** - deployment has been removed and is no longer available on the selected engine(s).
  - ![clock-circle](img/clock-circle.svg) **_Draft_** - deployment is saved as a draft and has not been deployed to any engine yet.
- **Created By**: The user who initiated the deployment.
- **Created At**: The exact date and time of deployment.

### Create Deployment

> ⚠️ **Warning:**
>
> - If the saved environment of a Kafka or AMQP **Service Call** or **AsyncAPI Trigger** lacks the `properties` object, the catalog rejects new Classic Engine deployments that use the snapshot and skips updates to existing deployments that use it.
> - Create a new [snapshot](../2__Snapshots/readme.md) from the current service environment and select it in **Snapshot**.
> - For a single deployment, pass the new snapshot ID as `snapshotId` to `POST /v1/catalog/chains/{chainId}/deployments` or `POST /api/v1/cip/catalog/chains/{chainId}/deployments`. For bulk deployments, set `snapshotAction` to `CREATE_NEW` to rebuild the snapshots.

Click **"Create deployment"** button marked with ![plus](img/plus.svg). The window for setting deployment parameters will appear. Fill in the following deployment parameters and click **"Deploy"**:

- **Domains** - choose one or more engine domains to deploy the snapshot on. Select from the list of existing domains, or type a name that does not exist yet to deploy on a new **Micro** domain (tagged with **`micro`**). Availability of each domain type depends on configuration — see [Domains](../../03__Admin_Tools/1__Domains/readme.md). Selecting several domains at once creates a separate deployment entry for each one.
- **Snapshot** - version of chain you want to deploy.

> ℹ️ **After manual [snapshot](../2__Snapshots/readme.md) renaming, current parameter's value will not be changed automatically.** To change snapshot name on deployment, it is required to **redeploy** the chain.

### Delete Deployment
If you want to **delete deployment**, click ![delete](img/delete.svg) on the right side of deployment.

> ℹ️ **Notes:**
>
> - CIP user can do chain **redeploy** - specific maintenance operation for Production usage in high load Chains, that gracefully stop chain, process all sessions from queue, change required chain settings and start it again.
> - User will be notified if deployment removal fails due to inability to delete MaaS entities. Problematic MaaS entity will be also mentioned in notification.

## Data Storage

---

As the result of the deployment, deployment data is going to be stored in CIP Runtime-Catalog DB and displayed on Web UI as a table records.

## Configuration

---

In general, all configurations are being done via UI. For detailed information about logging configuration, please refer to the [Logging](../5__Logging/readme.md) article. Global configuration aspects and guides for Cloud Integration Platform are available in Installation guide.
