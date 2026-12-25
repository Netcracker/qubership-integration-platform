# Domains

> ⛔️ This functionality is not available via the VS Code Extension.

## Description

---
An engine domain is a Kubernetes deployment of one or more engine pods. A chain processes requests only after it is deployed on at least one domain, and a chain deployed on a domain runs on every engine pod of that domain.

Cloud Integration Platform manages the engines in its own namespace. The catalog, or another microservice that acts as the operator, does it through a Kubernetes service account created for its pod.

Engine domains are of two types:

- **Classic** - a domain whose engine pods are configured in the deployment descriptor.
- **Micro** - a domain created on demand. Deploying chains on a domain name that doesn't exist yet creates the domain as a Camel K custom resource that runs only the deployed chains. A **`micro`** tag marks this domain type wherever a domain is shown.

> ℹ️ Each domain type is turned on or off by its own environment parameter. Ask your system administrator for the parameter names. When a domain type is turned off, no domains of that type are available for deployment.

The **Domains** tab shows the domains, their engines, and the chains deployed on each engine. It doesn't change the domains themselves:

- To add a **Classic** domain, change the deployment descriptor and reinstall. A **Classic** domain can't be added at runtime. A **Micro** domain is created from the deployment dialogs, see [Deployments](../../01__Chains/3__Deployments/readme.md).
- To change the number of engines in a domain, scale it in Kubernetes before the installation. Each domain is scaled separately.

> **Useful links:**
>
> - [K8S Operator pattern](https://kubernetes.io/docs/concepts/extend-kubernetes/operator/)
> - [K8S Java client](https://github.com/kubernetes-client/java)
> - [The Kubernetes API](https://kubernetes.io/docs/concepts/overview/kubernetes-api/)
> - [Pod Lifecycle](https://kubernetes.io/docs/concepts/workloads/pods/pod-lifecycle/)

## Process Initialization

---

Open **Admin Tools** and select **Domains** in the left menu. The project team sets the number of engines in the deployment descriptor during the installation.

## User Interface

---

### View Domains

The **Domains** table has one row for each engine domain. The table has the following columns:

- **Domain** - the domain name, after the ![Domain](img/hdd.svg) icon. A **Micro** domain also shows the **`micro`** tag.
- **Version** - the build version of the domain's engines.
- **Desired engines** - the number of engine pods configured for the domain.
- **Namespace** - the Kubernetes namespace of the domain.

To delete a **Micro** domain, hover over its row, click ![Delete domain](img/delete.svg) **Delete domain**, and confirm. Deleting a domain removes its Camel K integration and the Kubernetes resources created for it. **Classic** domains have no delete button.

**Toolbar**

The toolbar above the table has the following controls:

- **Search domains** - finds domains by name, version, namespace, or number of desired engines.
- ![Refresh](img/sync.svg) **Refresh** - reloads the domains, and the engines and deployments of every expanded row.
- ![Column settings](img/setting.svg) **Column settings** - shows, hides, and reorders the columns.

### View Engines

To see the engines of a domain, click ![Expand row](img/right.svg) before its name. Click ![Collapse row](img/down.svg) to hide them again.

The engines table has the following columns:

- **Engine Name** - the name of the engine pod.
- **Pod address** - the IP address of the engine pod.
- **State** - the phase of the pod:
  - 🟢 **Running**
  - 🟡 **Pending**
  - 🔴 **Failed**
  - ⚪ **Unknown**
- **Pod status** - whether the pod is ready:
  - 🟢 **Ready**
  - 🟡 **Not Ready**
- **Restarts** - the total number of container restarts in the pod.

If the engines fail to load, the row shows **"Error while loading list of engines"**. Click **Retry** to load them again.

### View Chain Deployments

To see the chains deployed on an engine, click ![Expand row](img/right.svg) before the engine name.

The deployments table has the following columns:

- **Chain Name** - the name of the deployed chain. Click it to open the chain's [Deployments](../../01__Chains/3__Deployments/readme.md) tab.
- **Snapshot Name** - the name of the deployed [Snapshot](../../01__Chains/2__Snapshots/readme.md).
- **State** - the deployment status on this engine:
  - 🟢 **Deployed**
  - 🔵 **Processing**
  - 🔴 **Failed**
  - 🟠 **Removed**

When a deployment reports an error, the ![Error](img/exclamation-circle.svg) icon follows the status. Hover over it to read the error, and click **Show details** to open the full error and stack trace.

If the deployments fail to load, the row shows an error message and a **Retry** button.

## Configuration

---

The number of engines in each domain is set during the installation. The UI has no configuration options for domains.
