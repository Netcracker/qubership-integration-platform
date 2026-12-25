# Qubership Integration Platform — Engine

Engine service is a part of Qubership Integration Platform.

This service:
- Creates context for integration flows (so-called integration chains) using configuration provided by the [Runtime Catalog](../runtime-catalog) service.
- Manages registration of integration chains endpoints on control plane.
- Runs integration chains.
- Records sessions of integration chains execution. These records can be later accessed via [Sessions Management](../sessions-management) service.
- Collects various metrics of integration chains execution.

Engine service uses **Apache Camel** for defining and execution of integration logic.

Engine service publishes integration chains deployment state to Consul.

To store recorded sessions of integrated chains execution, the service uses OpenSearch.
It creates if not exists index in OpenSearch and sets up index rotation policy via [ISM](https://docs.opensearch.org/latest/im-plugin/ism/index/).

## Installation

Engine Service is a Quarkus application and requires Java 21 and Maven to build.
[Dockerfile](Dockerfile) is provided to build a containerized application.
It can be run locally using a [Docker compose configuration](../infrastructure).

Since for a Quarkus application a part of configuration is applied in build-time, the Engine application should be built with different sets of profiles for production and local development:
* prod - for production
* development,no-m2m - for local development

## Component tests

See [Component tests for micro-engine snapshots](TESTING.md) for the catalog-to-runtime
test flow, local commands, and scenario authoring.

## Configuration

Application parameters can be set by environment variables.

| Environment variable                | Default value                                        | Description                                                                                                                  |
|-------------------------------------|------------------------------------------------------|------------------------------------------------------------------------------------------------------------------------------|
| ROOT_LOG_LEVEL                      | INFO                                                 | Logging level                                                                                                                |
| LOG_FORMAT                          | json                                                 | Logging format. Values: json, text                                                                                                                 |
| LOG_FILEDS_MAX_SIZE                 | 4096                                                 | Defines the maximum character length for fields: `exchange_properties`, `exchange_headers`, `exchange_body`. If not specified - the fields will not be truncated. <br><br> **Example (with value `5`):** <br> **Before**: Session COMPLETED NORMALLY. Duration 32ms. Headers: qubership, body: qubership, exchange properties: qubership <br> **After**: Session COMPLETED NORMALLY. Duration 32ms. Headers: quber..., body: quber..., exchange properties: quber...                                                                                                             |
| CONSUL_URL                          | `http://consul:8500`                                 | Consul URL                                                                                                                   |
| CONSUL_ADMIN_TOKEN                  |                                                      | Consul assess token                                                                                                          |
| KUBE_TOKEN_PATH                     | /var/run/secrets/kubernetes.io/serviceaccount/token  | Kubernetes token path                                                                                                        |
| KUBE_CERT_PATH                      | /var/run/secrets/kubernetes.io/serviceaccount/ca.crt | Kubernetes certificate path                                                                                                  |
| NAMESPACE                           |                                                      | Kubernetes namespace.                                                                                                        |
| TRACING_ENABLED                     | false                                                | If true, enables application tracing via OpenTelemetry protocol.                                                             |
| TRACING_HOST                        |                                                      | Tracing endpoint URL.                                                                                                        |
| TRACING_SAMPLER_PROBABILISTIC       | 0.01                                                 | Tracing sampling probability. By default, application samples only 1% of requests to prevent overwhelming the trace backend. |
| POSTGRES_URL                        | postgres:5432/postgres                               | Database URL                                                                                                                 |
| POSTGRES_USER                       | postgres                                             | Database user                                                                                                                |
| POSTGRES_PASSWORD                   | postgres                                             | Database password                                                                                                            |
| PG_MAX_POOL_SIZE                    | 30                                                   | The maximum number of connections that can be held in the connection pool.                                                   |
| PG_MIN_IDLE                         | 0                                                    |                                                                                                                              |
| PG_IDLE_TIMEOUT                     | 300000                                               | Sets the maximum allowed idle time between queries, when not in a transaction.                                               |
| PG_LEAK_DETECTION_INTERVAL          | 30000                                                | The maximum number of milliseconds that a client will wait for a connection from the pool.                                   |
| OPENSEARCH_HOST                     | opensearch                                           | OpenSearch hostname                                                                                                          |
| OPENSEARCH_PORT                     | 9200                                                 | OpenSearch port                                                                                                              |
| OPENSEARCH_PROTOCOL                 | http                                                 | OpenSearch service protocol                                                                                                  |
| OPENSEARCH_USERNAME                 |                                                      | OpenSearch username                                                                                                          |
| OPENSEARCH_PASSWORD                 |                                                      | OpenSearch password                                                                                                          |
| OPENSEARCH_PREFIX                   |                                                      | A prefix string that is if not empty added followed by underscore to the OpenSearch index name.                              |
| OPENSEARCH_INDEX_SHARDS             | 3                                                    | OpenSearch index shards count                                                                                                |
| OPENSEARCH_ROLLOVER_MIN_INDEX_SIZE  |                                                      | Minimal index size to rollover. Uneset by default.                                                                           |
| MONITORING_ENABLED                  | false                                                |                                                                                                                              |
| TESTING_SERVICE_ENABLED             | false                                                | Enables endpoint mocking. Enable it only where the testing service is deployed: an unmatched call gets a 404.                |
| TESTING_SERVICE_ADDRESS             | `http://testing-service:8080`                        | Testing service address, used when endpoint mocking is enabled.                                                              |
| CAMEL_KAFKA_PREDEPLOY_CHECK_ENABLED | true                                                 | Enables the Kafka predeploy check. The engine does not start while a topic a chain uses is missing.                          |
| CAMEL_KAFKA_LEGACY_HEADERS         | `kafka.KEY,kafka.TOPIC,kafka.HEADERS`                | Comma-separated legacy Kafka header names exposed to integration chains. Supported names: `kafka.KEY`, `kafka.TOPIC`, `kafka.HEADERS`, `kafka.PARTITION_KEY`, `kafka.PARTITION`, `kafka.OVERRIDE_TOPIC`, `kafka.OFFSET`, `kafka.TIMESTAMP`, `kafka.OVERRIDE_TIMESTAMP`, `kafka.RECORD_META`. |
| CAMEL_AMQP_PREDEPLOY_CHECK_ENABLED  | true                                                 | Enables the AMQP predeploy check. The engine does not start while a queue or an exchange a chain uses is missing.            |
| CAMEL_PUBSUB_PREDEPLOY_CHECK_ENABLED | true                                                 | Enables the Pub/Sub predeploy check. The engine does not start while a topic or a subscription a chain uses is missing.      |


Configuration can be overridden with values stored in Consul.
The ```config/${NAMESPACE}``` prefix is used.

Application has 'development' Spring profile to run service locally with minimum dependencies.

## Dependencies

This service relies on the [Runtime Catalog](../runtime-catalog) service.
It also requires:
- Consul
- OpenSearch
- PostgreSQL
- Redis (if idempotency support enabled).
- Kafka (if kafka client enabled for sessions).

## Contribution

For the details on contribution, see [Contribution Guide](../CONTRIBUTING.md). For details on reporting of security issues see [Security Reporting Process](../SECURITY.md).

The library uses [Checkstyle](https://checkstyle.org/) via [Maven Checkstyle Plugin](https://maven.apache.org/plugins/maven-checkstyle-plugin/) to ensure code style consistency among Qubership Integration Platform's libraries and services. The rules are located in the [checkstyle](../checkstyle) module.

Commits and pool requests should follow [Conventional Commits](https://www.conventionalcommits.org/en/v1.0.0/) strategy.

## Licensing

This software is licensed under Apache License Version 2.0. License text is located in [LICENSE](../LICENSE) file.

## Additional Resources

- [Qubership Integration Platform](../README.md) — core deployment guide.
