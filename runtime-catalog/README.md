# Qubership Integration Platform - Runtime Catalog

Runtime Catalog Service is a part of Qubership Integration Platform.
It provides an API to manage integration flows (so-called integration chains) snapshots and deployments.
Service publishes information about integration chain deployments to Consul from where it is fetched by [Engine](../engine).  
All operations on integration chains are being logged, and an API is provided to get the action journal.

## Installation

Runtime Catalog Service is a Spring Boot Application and requires Java 21 and Maven to build.
[Dockerfile](Dockerfile) is provided to build a containerized application.
It can be run locally using a [Docker compose configuration](../infrastructure).

### Upgrading from Runtime Catalog 1.8.0 or 1.9.0

Runtime Catalog 1.8.0 and 1.9.0 expect operation schemas in PostgreSQL. Catalog versions with API project
files derive operation schemas from source files for new APIs. Instances on either older version can fail to
read operation details for those APIs.

1. Pause catalog writes, including API uploads and service imports, and stop all 1.8.0 and 1.9.0 catalog
   instances that share the database.
2. Take a backup of the catalog database before starting the upgraded instances.
3. Resume writes after the upgraded instances are ready.

To roll back to 1.8.0 or 1.9.0, stop the upgraded instances and restore the pre-upgrade backup before
restarting the old instances. The restore discards catalog changes made after the backup.
Runtime Catalog and Maven plugin releases 1.8.0 and 1.9.0 require legacy service archives. To supply those
releases, set `CIP_EXPORT_LEGACY_FORMAT=true`, restart the catalog, and export again. To open V103 service
archives in VS Code, use a V103-capable extension. See [Exporting service archives](#exporting-service-archives)
for the requirements of each format.

### Exporting service archives

The catalog reads `CIP_EXPORT_LEGACY_FORMAT` at startup. The setting controls exports of External, Internal, and
Implemented services, including the services selected for a chain or project export.

| Value | Service archive |
|-------|-----------------|
| `false` (default) | Writes typed service, API group, and API documents. Each exported API ID appears in exactly one group's `content.apis`. |
| `true` | Writes the service, groups, versions, and resources in the layout Runtime Catalog 1.8.0 and 1.9.0 read. Version documents carry `parentId` and the operation schemas available at export. |

`CIP_EXPORT_LEGACY_RESOURCE_NAMES=true` selects legacy chain script and mapper filenames independently of the
service archive format. The default uses current chain resource names in both service archive modes.

For an API in the current format, legacy export needs readable source files to calculate its operation schemas.
For a historical version, legacy export keeps its stored schemas, including an explicit empty schema.

Both settings accept legacy, current, and mixed archives on import. The setting takes effect after a catalog restart
and leaves stored services and workspace files as they are.

An ordinary export returns HTTP `409 Conflict` if a selected API version cannot be represented in the current format.
The response identifies the service, group, version, and reason. For example, `Cannot export service payments, API
group checkout, version checkout-v1. Missing root specification source. Set CIP_EXPORT_LEGACY_FORMAT=true on Runtime Catalog, restart it, and retry the export.`
The request returns the error body in place of the archive.

1. With `CIP_EXPORT_REMOVE_UNUSED_SPECS=true`, send one `usedSystemModelId` parameter per version you want to export.
   This preserves commas in version IDs.
2. To export the complete service for Runtime Catalog 1.8.0 or 1.9.0, use UTF-8 XML sources and service IDs that fit the
   legacy filenames, then set `CIP_EXPORT_LEGACY_FORMAT=true`, restart the catalog, and retry the export.
3. To use the current format for a chain that needs the affected operation, import a new version with the
   complete source files and update the chain to select that version before exporting the chain again.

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
| CIP_EXPORT_REMOVE_UNUSED_SPECS    | true                                                 | Prunes unused API versions from chain exports and honors explicit version selections in service exports. Set to `false` to include all versions, even when the request selects specific versions. |
| CIP_REGISTER_INGRESS_CHAIN_ROUTES | true                                                 | Marks integration endpoints to be registered in ingress.                                                                               |
| CIP_REGISTER_EGRESS_CHAIN_ROUTES  | true                                                 | Marks outcoming routes to be registered in egress.                                                                                     |  
| CIP_EXPORT_LEGACY_FORMAT          | false                                                | Selects the configuration archive format. See [Exporting service archives](#exporting-service-archives).                                                                                                  |
| CIP_EXPORT_MINIMIZE_QUOTES        | false                                                | `true` makes exports of chains, services, and import instructions quote only the strings that need quotes. `false` quotes every string. |
| CHAIN_JSON_SCHEMA_URI             | `http://netcracker.com/schemas/product/cloud-integration-platform/conf-model/chain` | `$schema` that export writes on chains. |
| SERVICE_JSON_SCHEMA_URI           | `http://netcracker.com/schemas/product/cloud-integration-platform/conf-model/service` | Additional schema URI recognized for legacy service documents on import. V103 export writes the typed service schema URIs; legacy export omits `$schema`. |
| CONTEXT_SERVICE_JSON_SCHEMA_URI   | `http://netcracker.com/schemas/product/cloud-integration-platform/conf-model/context-service` | `$schema` that export writes on context services. |
| MCP_SERVICE_JSON_SCHEMA_URI       | `http://netcracker.com/schemas/product/cloud-integration-platform/conf-model/mcp-service` | `$schema` that export writes on MCP services. |
| SPECIFICATION_GROUP_JSON_SCHEMA_URI | `http://netcracker.com/schemas/product/cloud-integration-platform/conf-model/specification-group` | Additional schema URI recognized for legacy specification-group documents on import. V103 export writes the api-group schema URI; legacy export omits `$schema`. |
| SPECIFICATION_JSON_SCHEMA_URI     | `http://netcracker.com/schemas/product/cloud-integration-platform/conf-model/specification` | Additional schema URI recognized for legacy specification documents on import. V103 export writes the API schema URI. Legacy export omits `$schema`. |
| API_JSON_SCHEMA_URI | `http://netcracker.com/schemas/product/cloud-integration-platform/conf-model/api` | Additional schema URI the catalog recognizes for API documents on import. Export writes the default URI. |
| API_GROUP_JSON_SCHEMA_URI | `http://netcracker.com/schemas/product/cloud-integration-platform/conf-model/api-group` | Additional schema URI the catalog recognizes for api-group documents on import. Export writes the default URI. |
| EXTERNAL_SERVICE_JSON_SCHEMA_URI | `http://netcracker.com/schemas/product/cloud-integration-platform/conf-model/external-service` | Additional schema URI the catalog recognizes for external-service documents on import. Export writes the default URI. |
| INTERNAL_SERVICE_JSON_SCHEMA_URI | `http://netcracker.com/schemas/product/cloud-integration-platform/conf-model/internal-service` | Additional schema URI the catalog recognizes for internal-service documents on import. Export writes the default URI. |
| IMPLEMENTED_SERVICE_JSON_SCHEMA_URI | `http://netcracker.com/schemas/product/cloud-integration-platform/conf-model/implemented-service` | Additional schema URI the catalog recognizes for implemented-service documents on import. Export writes the default URI. |

Rollout imports match API and API group documents by their canonical schema URIs or the configured values in
`API_JSON_SCHEMA_URI` and `API_GROUP_JSON_SCHEMA_URI`. Typed service documents also accept the pre-CIP URI
`http://qubership.org/schemas/product/qip/<type>.schema.yaml`, where `<type>` is `external-service`, `internal-service`,
or `implemented-service`. Historical document kinds may use their corresponding pre-CIP URI. Service ZIP imports also
recognize service, group, and API documents by filename.

Configuration can be overridden with values stored in Consul.
The ```config/${NAMESPACE}``` prefix is used.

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
