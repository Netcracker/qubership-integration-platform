# Qubership Integration Platform - Runtime Catalog

Runtime Catalog Service is a part of Qubership Integration Platform.
It provides an API to manage integration flows (so-called integration chains) snapshots and deployments.
Service publishes information about integration chain deployments to Consul from where it is fetched by [Engine](../engine).  
All operations on integration chains are being logged, and an API is provided to get the action journal.

## Installation

Runtime Catalog Service is a Spring Boot Application and requires Java 21 and Maven to build.
[Dockerfile](Dockerfile) is provided to build a containerized application.
It can be run locally using a [Docker compose configuration](../infrastructure).

## Configuration

Application parameters can be set by environment variables.

| Environment variable              | Default value                                        | Description                                                                                                                            |
|-----------------------------------|------------------------------------------------------|----------------------------------------------------------------------------------------------------------------------------------------|
| TOMCAT_PORT                       | 8080                                                 | Port to listen                                                                                                                         |
| ROOT_LOG_LEVEL                    | INFO                                                 | Logging level                                                                                                                          |
| LOG_FORMAT                        | json                                                 | Logging format. Values: json, text                                                                                                                           |
| CONSUL_URL                        | `http://consul:8500/`                                | Consul URL                                                                                                                             |
| CONSUL_ADMIN_TOKEN_FILE           | `/etc/secrets/pod-secrets/consul_admin_token`        | Path of the file that holds the Consul admin token. The service uses the file content when the file is readable and not empty, and falls back to `CONSUL_ADMIN_TOKEN` otherwise. |
| CONSUL_ADMIN_TOKEN                |                                                      | Deprecated, use `CONSUL_ADMIN_TOKEN_FILE`. Consul admin token, used when the token file is missing, unreadable, or empty. The service logs a warning when it takes the token from this variable. |
| ACTION_LOG_CLEANUP_INTERVAL       | 14 days                                              | Maximum age of action log records. Records older than specified value will be deleted. Examples: '1 hour', '7 days', '2 years 3 month' |
| ACTION_LOG_CLEANUP_CRON           | 0 0 0 ? * SAT                                        | Action log cleanup task schedule in cron expression format                                                                             |
| MAX_UPLOAD_MULTIPART_FILE_SIZE    | 25                                                   | Maximum file size to upload, MB. Limits data size for upload operations like import of integration chain definitions.                  |
| IMPORT_LOG_LIFETIME_MINUTES          | 10080                                                | The time in minutes that import session metadata is stored in postgres |
| KUBE_TOKEN_PATH                   | /var/run/secrets/kubernetes.io/serviceaccount/token  | Kubernetes token path                                                                                                                  |
| KUBE_CERT_PATH                    | /var/run/secrets/kubernetes.io/serviceaccount/ca.crt | Kubernetes certificate path                                                                                                            |
| MICROSERVICE_NAME                 |                                                      | Microservice name.                                                                                                                     |
| DEPLOYMENT_VERSION                | v1                                                   | Deployment version for bluegreen.                                                                                                      |
| NAMESPACE                         |                                                      | Kubernetes namespace.                                                                                                                  |
| ORIGIN_NAMESPACE                  |                                                      | Origin namespace for bluegreen.                                                                                                        |
| TRACING_ENABLED                   | false                                                | If true, enables application tracing via OpenTelemetry protocol.                                                                       |
| TRACING_HOST                      |                                                      | Tracing endpoint URL.                                                                                                                  |
| TRACING_SAMPLER_PROBABILISTIC     | 0.01                                                 | Tracing sampling probability. By default, application samples only 1% of requests to prevent overwhelming the trace backend.           |
| POSTGRES_URL                      | postgres:5432/postgres                               | Database URL                                                                                                                           |
| POSTGRES_USER                     | postgres                                             | Database user                                                                                                                          |
| POSTGRES_PASSWORD                 | postgres                                             | Database password                                                                                                                      |
| PG_MAX_POOL_SIZE                  | 30                                                   | The maximum number of connections that can be held in the connection pool.                                                             |
| PG_MIN_IDLE                       | 0                                                    |                                                                                                                                        |
| PG_IDLE_TIMEOUT                   | 300000                                               | Sets the maximum allowed idle time between queries, when not in a transaction.                                                         |
| PG_LEAK_DETECTION_INTERVAL        | 30000                                                | The maximum number of milliseconds that a client will wait for a connection from the pool.                                             |
| CIP_EXPORT_REMOVE_UNUSED_SPECS    | true                                                 | Enables removal of unsed specifications from exported data.                                                                            |
| CIP_REGISTER_INGRESS_CHAIN_ROUTES | true                                                 | Marks integration endpoints to be registered in ingress.                                                                               |
| CIP_REGISTER_EGRESS_CHAIN_ROUTES  | true                                                 | Marks outcoming routes to be registered in egress.                                                                                     |  
| CIP_EXPORT_LEGACY_FORMAT          | false                                                | Export configuration in "old" format.                                                                                                  |  
| CIP_EXPORT_MINIMIZE_QUOTES        | false                                                | `true` makes exports of chains, services, and import instructions quote only the strings that need quotes. `false` quotes every string. |
| CHAIN_JSON_SCHEMA_URI             | `http://netcracker.com/schemas/product/cloud-integration-platform/conf-model/chain` | `$schema` that export writes on chains. |
| SERVICE_JSON_SCHEMA_URI           | `http://netcracker.com/schemas/product/cloud-integration-platform/conf-model/service` | `$schema` that export writes on services. |
| CONTEXT_SERVICE_JSON_SCHEMA_URI   | `http://netcracker.com/schemas/product/cloud-integration-platform/conf-model/context-service` | `$schema` that export writes on context services. |
| MCP_SERVICE_JSON_SCHEMA_URI       | `http://netcracker.com/schemas/product/cloud-integration-platform/conf-model/mcp-service` | `$schema` that export writes on MCP services. |
| SPECIFICATION_GROUP_JSON_SCHEMA_URI | `http://netcracker.com/schemas/product/cloud-integration-platform/conf-model/specification-group` | `$schema` that export writes on specification groups. |
| SPECIFICATION_JSON_SCHEMA_URI     | `http://netcracker.com/schemas/product/cloud-integration-platform/conf-model/specification` | `$schema` that export writes on specifications. |

An import that checks `$schema` accepts the configured value and the value that exports wrote before the move to
the CIP namespace, `http://qubership.org/schemas/product/qip/<type>`.

Configuration can be overridden with values stored in Consul.
The ```config/${NAMESPACE}``` prefix is used.

On standalone startup, Flyway migrates existing chain masked fields from PostgreSQL to Consul. Set
`cip.migrations.masked-fields-to-consul.enabled` to `false` in `application.yml` to defer this migration.
It defaults to `true`. If deferred, the migration runs on a later startup with the property enabled.

**Warning:** The classic engine and the micro-engine read masked field names from Consul.
If you defer migration, neither engine masks fields listed only in PostgreSQL until the migration completes.

If you roll back to a version that predates the migration, Runtime Catalog reads masked fields from PostgreSQL again.
Changes made in Consul after migration do not sync back to PostgreSQL.

`cip.export.include-masked-fields-in-chain` defaults to `false`. Set it to `true` to export the chain's
masked fields from Consul as `content.maskedFields`. Each entry contains only `name`. If the chain has
no masked fields of its own, Runtime Catalog exports an empty list.

`cip.import.update-masked-fields-in-consul` defaults to `true`. After the chain import commits, Runtime Catalog
replaces the chain's masked fields in Consul with the archive's `content.maskedFields` list.
An empty list clears the masked fields. Omitting `content.maskedFields` preserves them.
Set the property to `false` to preserve the chain's masked fields on every import.

Application has 'development' Spring profile to run service locally with minimum dependencies.

## Dependencies

- Consul service. At startup the service retries it as long as `spring.cloud.consul.retry` in `application.yml`
  allows.
- Access to Kubernetes API.
- PostgreSQL database.

## OpenAPI Specification

`OpenApiSpecGeneratorTest` starts the application with the datasource, Flyway, and Consul mocked or stubbed,
calls the `/v3/api-docs.yaml` endpoint, and writes the result to `api-spec/`. It runs as part of the normal
test suite, so `mvn test` keeps `api-spec/openapi.yaml` up to date. To run just this test:

```shell
mvn test -Dtest=OpenApiSpecGeneratorTest
```

## Contribution

For the details on contribution, see [Contribution Guide](../CONTRIBUTING.md). For details on reporting of security issues see [Security Reporting Process](../SECURITY.md).

The library uses [Checkstyle](https://checkstyle.org/) via [Maven Checkstyle Plugin](https://maven.apache.org/plugins/maven-checkstyle-plugin/) to ensure code style consistency among Qubership Integration Platform's libraries and services. The rules are located in the [checkstyle](../checkstyle) module.

Commits and pool requests should follow [Conventional Commits](https://www.conventionalcommits.org/en/v1.0.0/) strategy.

## Licensing

This software is licensed under Apache License Version 2.0. License text is located in [LICENSE](../LICENSE) file.

## Additional Resources

- [Qubership Integration Platform](../README.md) — core deployment guide.
