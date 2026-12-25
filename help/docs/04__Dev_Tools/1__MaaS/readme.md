# MaaS

> ⛔️ This functionality is not available via the VS Code Extension.

## Description

---
The **MaaS** tool creates Kafka topics and RabbitMQ entities in MaaS directly from the platform, and exports the matching MaaS declarative configuration file. You enter only the classifier and entity names; the platform supplies the connection and technical settings.

## Process Initialization

---

Open **Dev Tools**, expand **MaaS**, and select **Kafka** or **RabbitMQ**.

## User Interface

---
### View Kafka Tab

The **Kafka** tab has the parameters that MaaS needs to create a topic.

| Parameter             | Mandatory | Data Type | Description                                                                                                                       | Sample      |
|-----------------------|:----------|:----------|-----------------------------------------------------------------------------------------------------------------------------------|-------------|
| Namespace             | M         | String    | Kubernetes namespace that the topic belongs to. The field is pre-filled with the current namespace when the platform provides it. | kube-dev1   |
| Topic Classifier Name | M         | String    | Name of the MaaS classifier that identifies the topic.                                                                            | devMessages |

### View RabbitMQ Tab

The **RabbitMQ** tab has the parameters that MaaS needs to create an exchange, a queue, and a binding between them.

| Parameter             | Mandatory | Data Type | Description                                                                                                                                                                            | Sample        |
|-----------------------|:----------|:----------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|---------------|
| Namespace             | M         | String    | Kubernetes namespace that the entities belong to. The field is pre-filled with the current namespace when the platform provides it.                                                    | kube-dev1     |
| Vhost Classifier Name | M         | String    | Name of the MaaS classifier of the RabbitMQ virtual host that holds the entities. The virtual host must already exist in MaaS.<br>**Default value**: public                            | public        |
| Exchange Name         | C         | String    | Name of the exchange to create. Fill in **Exchange Name**, **Queue Name**, or both. Mandatory when **Routing Key** is filled in.                                                       | logs          |
| Queue Name            | C         | String    | Name of the queue to create. Fill in **Exchange Name**, **Queue Name**, or both. Mandatory when **Routing Key** is filled in.                                                          | command.queue |
| Routing Key           | O         | String    | Routing key of the binding between the exchange and the queue. When both **Exchange Name** and **Queue Name** are filled in, a binding is created, with this routing key if it is set. | rkey1         |

> ℹ️ **Notes:**
>
> - The **Namespace**, **Topic Classifier Name**, and **Vhost Classifier Name** values cannot contain spaces.
> - An exchange is created as a durable `direct` exchange, and a queue as a durable queue. Auto-delete is off for both.

### Create MaaS Entities

1. Open the **Kafka** or **RabbitMQ** tab.
2. Fill in the parameters described above.
3. Click **Create**. The button becomes active when all mandatory fields are filled in.

A success message lists the created entities. If a Kafka topic with the same classifier already exists in the namespace, the existing topic is kept and no new one is created. Each creation is recorded in [Audit](../../03__Admin_Tools/3__Audit/readme.md).

To restore the initial values of the form, click **Reset**.

### Export Configuration File

To download the MaaS declarative configuration file, click ![Export declarative file](img/cloud-download.svg) next to the tab title. The button becomes active when all mandatory fields are filled in.

The platform downloads `maas-configuration.yaml`, which declares the same entities as the form. The file uses the `${ENV_NAMESPACE}` placeholder instead of the **Namespace** value.
