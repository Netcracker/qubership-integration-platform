# Switch To MaaS

## Description

---
To improve and ease connection management for chains that are utilizing such elements as **AsyncAPI Trigger**,
**Kafka Trigger/Sender**, **RabbitMQ Trigger/Sender** and **Service Call**, Cloud Integration Platform introduced
integration with **"MaaS"** service. This option provides ability to manage connection details in one place
with only specifying the reference to those settings when configuring your chain's elements.

Please refer to the high-level diagram below for visual representation of differences in two approaches.

![Switch to MaaS diagram](img/switch_to_maas.svg)

## Process Initialization

---
When elements are settled correctly (read next sections for more details),Cloud Integration Platform automatically contacts MaaS to fetch connection details for further usage.

## User Interface

---
To enable communication with MaaS in CIP, please follow simple steps mentioned below.

- When working with **Service Call** and **AsyncAPI Trigger**:
  - Go to your **service**, open the **Environments** tab, click the environment name, and select **MaaS** in **Source type**. This option is available for **kafka** and **amqp** services. The **Address** field is hidden when **MaaS** is selected. Add any required properties and click **Save**. For MaaS, the MaaS classifier supplies the connection parameters when you create a chain snapshot.
  - For **Service Call** element make sure that you've selected correct service (already configured for MaaS via Environment page) and specify parameters according to [Service Call](../../01__Chains/1__Graph/1__Elements_Library/7__Senders/6__Service_Call/readme.md) page.
  - For **AsyncAPI Trigger** element make sure that you've selected correct service (already configured for MaaS via Environment page) and specify parameters according to [AsyncAPI Trigger](../../01__Chains/1__Graph/1__Elements_Library/6__Triggers/3__AsyncAPI_Trigger/readme.md) page.
- When working with **Kafka** and **RabbitMQ**:
  - For **Kafka Trigger** element switch Connection source type to "MaaS" on the **Parameters** tab and specify parameters according to [Kafka Trigger](../../01__Chains/1__Graph/1__Elements_Library/6__Triggers/8__Kafka_Trigger/readme.md) page.
  - For **RabbitMQ Trigger** element switch Connection source type to "MaaS" on the **Parameters** tab and specify parameters according to [RabbitMQ Trigger](../../01__Chains/1__Graph/1__Elements_Library/6__Triggers/6__RabbitMQ_Trigger/readme.md) page.
  - For **Kafka Sender** element switch Connection source type to "MaaS" and specify parameters according to [Kafka Sender](../../01__Chains/1__Graph/1__Elements_Library/7__Senders/2__Kafka_Sender/readme.md) page.
  - For **RabbitMQ Sender** element switch Connection source type to "MaaS" and specify parameters according to [RabbitMQ Sender](../../01__Chains/1__Graph/1__Elements_Library/7__Senders/1__RabbitMQ_Sender/readme.md) page.

>ℹ️ No entities are going to be automatically created when using Kafka/RabbitMQ triggers and senders. All queues, topics, etc. shall be pre-created via **MaaS** before respective element starts processing.

## Data Storage

---
In case of MaaS, no specific connection setting data is being stored on Cloud Integration Platform as it is fully managed by MaaS itself.

## Configuration

---
All configuration steps are done via UI components, please read "**User Interface**" section above. For detailed instructions about configuring connection settings in MaaS, please refer to specialized articles.

Preparation of entities in **MaaS** (topics, queues, etc.) is described in the [article](https://github.com/Netcracker/qubership-maas/blob/main/docs/maintenance.md).
