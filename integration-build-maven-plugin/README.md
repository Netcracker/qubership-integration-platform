# QIP Integration Build Maven Plugin

`qip-integration-build-maven-plugin` compiles QIP integration chains and services, whether exported from QIP
or created in the VS Code extension, into Kubernetes resources for a micro-domain deployment. It also
compiles service specifications into DTO libraries. It runs the same pipeline that runtime-catalog uses for
micro-domains, `qip-integration-build-pipeline`, inside a Maven build instead of behind the catalog's REST API.

Put your chain and service files under `src/main/integration`, add the plugin, and run `mvn compile`:

```xml
<plugin>
  <groupId>org.qubership.integration.platform</groupId>
  <artifactId>qip-integration-build-maven-plugin</artifactId>
  <version>1.3.0</version>
  <executions>
    <execution>
      <goals>
        <goal>build-crs</goal>
      </goals>
    </execution>
  </executions>
</plugin>
```

The generated YAML files land in `target/`. The DTO libraries are built only on request; see
[The `build-libs` goal](#the-build-libs-goal).

> **Version note:** Plugin `1.8.0` can read the specification group and specification documents from Runtime Catalog 1.8.0. To export from a catalog that supports V103 for this plugin version, set `CIP_EXPORT_LEGACY_FORMAT=true` before exporting. To build V103 archives with `*.api-group.cip.yaml` and `*.api.cip.yaml` documents, install the plugin from this repository (`mvn -pl integration-build-maven-plugin -am install -Dgpg.skip=true -DskipTests`) and use its project version (`1.8.0-SNAPSHOT` or the next released version).

## Goals

| Goal | Default phase | Output |
| --- | --- | --- |
| `build-crs` | `compile` | One YAML file per Kubernetes resource: the Camel K `Integration`, its ConfigMaps, `Service`, `ServiceMonitor`, and the Istio route resources. |
| `build-libs` | none | One `<specificationId>.jar` per service specification whose protocol has a code generator. |
| `clean` | `clean` | None. It deletes the files the build goals listed in `.cip-generated-<artifactId>`. |

Each build goal starts its own Spring context and reads every source root. By default it fails the build on the
first error; see [Error handling](#error-handling) to collect every error in one run instead.

## Source layout

Both build goals walk each source root recursively and pick files by name. The output directory is skipped
during the walk, so a source root may contain it.

| File | Recognized names |
| --- | --- |
| Chain | `chain-*.yaml` or `*.chain.*.yaml`, `.yml` also accepted |
| Integration service | `service-*.yaml` or `*.service.*.yaml`, `.yml` also accepted |
| API group | `*.api-group.cip.yaml` or `*.api-group.qip.yaml` in the service directory |
| API | `*.api.cip.yaml` or `*.api.qip.yaml` in the service directory |
| Specification group | `specGroup-*` or `*.specification-group.*.yaml` in the service's directory |
| Specification | `specification-*` or `*.specification.*.yaml` in the service's directory |

A chain is read from its directory: the chain YAML plus its property files, such as scripts and mappings,
in the same directory or in its `resources/` subdirectory. A directory holds one chain. When it holds two
chain YAML files, the reader takes the first one it lists and ignores the other.

A service is read from its YAML file. Specification groups and specifications are collected from every file
under the service file's directory, and each specification source is loaded from that directory or its
`resources/` subdirectory. Legacy exports that embed groups in the service YAML are read too.

Context service (`*.context-service.*`) and MCP service (`*.mcp-service.*`) exports are skipped without
a message. No resource builder reads them.

This is the layout the UI and runtime-catalog export produces, so an unpacked export archive works as a
source root:

```text
src/main/integration/
├── chains/
│   └── c0273e0b-d143-4704-b4ee-266f045c6631/
│       ├── c0273e0b-d143-4704-b4ee-266f045c6631.chain.cip.yaml
│       └── resources/
│           └── script-a81e8f34-72ef-4f95-a80b-7a5049d52547.groovy
└── services/
    └── 1acc68e3-.../
        ├── 1acc68e3-....service.cip.yaml
        ├── <groupId>.api-group.cip.yaml
        ├── <apiId>.api.cip.yaml
        └── resources/
            └── openapi.json
```

A missing source root is logged as a warning (`Skipping source root '...': not a directory.`) and the goal
continues. With no chains found, `build-crs` writes nothing.

## The `build-crs` goal

### Parameters

| Parameter | Type | User property | Default | Description |
| --- | --- | --- | --- | --- |
| `sourceRoots` | `List<String>` | `cip.sourceRoots` | `${project.basedir}/src/main/integration` | Directories to read chains and services from. |
| `outputDirectory` | `String` | `cip.outputDirectory` | `${project.build.directory}` | Directory the resource files are written to. |
| `failFast` | `boolean` | `cip.failFast` | `true` | Stops at the first error; `false` skips what fails and reports every error. See [Error handling](#error-handling). |
| `deployAll` | `boolean` | `cip.deployAll` | `false` | Builds every chain found, whatever its deployment settings. |
| `defaultDomain` | `String` | `cip.defaultDomain` | `me-domain` | Domain for a chain with no micro-domain deployment, reached only with `deployAll`. |
| `controlPlaneType` | `ISTIO` or `CORE` | `cip.controlPlaneType` | `ISTIO` | `ISTIO` generates the route resources; `CORE` skips them. |
| `defaultSecretEnabled` | `boolean` | `cip.defaultSecretEnabled` | `false` | Sets `DEFAULT_SECRET_ENABLED` in the engine container's environment. |
| `outputTimestamp` | `String` | none | `${project.build.outputTimestamp}` | Build time stamped into the resources. See [Build timestamp](#build-timestamp). |
| `libraryUrlTemplate` | `String` | `cip.libraryUrlTemplate` | `http://cip-runtime-catalog-v1:8080/v1/models/{specificationId}/dto/jar` | URL the engine loads each DTO library from. See [Library URL](#library-url). |
| `options` | object | none | see [Resource options](#resource-options) | Shapes the generated deployment. |

Set a parameter in the plugin's `<configuration>`, or on the command line through its user property:

```bash
mvn compile -Dcip.deployAll=true -Dcip.controlPlaneType=CORE
```

`options` has no user property, because Maven cannot build a nested object from a single string. Set it
in `<configuration>`. `sourceRoots` takes a comma-separated list on the command line. A value set in
`<configuration>` wins over the user property, so `-D` only changes parameters the POM leaves unset.

### Build timestamp

The resources carry the build time, in the `DeploymentInfo` bean of the Camel source ConfigMap. It is the
current time unless the project sets `project.build.outputTimestamp`, the property Maven's own plugins
read for reproducible builds:

```xml
<properties>
  <project.build.outputTimestamp>2026-01-01T00:00:00Z</project.build.outputTimestamp>
</properties>
```

The value is epoch seconds or an ISO-8601 instant, with or without an offset. A blank or one-character
value counts as unset, so a placeholder such as `a` keeps the current time. Any other value that is
neither format fails the build.

A fixed timestamp keeps the build time out of a rebuild's diff, but it does not make the output
reproducible on its own; see [Snapshots](#snapshots).

### Library URL

The integrations configuration tells the engine where to load each DTO library from. `libraryUrlTemplate`
builds that URL from one placeholder, `{specificationId}`: the id of the specification the library was
generated from.

The default points at runtime-catalog, which serves the library it generated itself. To load the
libraries that `build-libs` publishes instead, point the template at your repository:

```xml
<configuration>
  <libraryUrlTemplate>https://repo.example.com/libs/my-app-1.0-{specificationId}.jar</libraryUrlTemplate>
</configuration>
```

The placeholder takes single braces, not `${...}`, because Maven would substitute a property of the same
name before the plugin sees the template. A placeholder the plugin does not know stays in the URL
unchanged, so a typo such as `{specId}` surfaces only when the engine fails to fetch the library.

With `options.integrations.libraryDefinitionsEnabled` set to `false`, the integrations configuration lists
no libraries, and the template is not used.

### Which chains are built

Without `deployAll`, a chain is built only when both of these hold:

- its `deployAction` is `DEPLOY`;
- its `deployments` list names at least one domain other than `default`.

`default` is the classic, non-micro domain. It is never a build target: runtime-catalog deploys those chains
itself.

A chain goes into every micro-domain its `deployments` list names, so one chain can appear in several
domains. With `deployAll`, a chain that names no micro-domain goes into `defaultDomain`.

Each domain is built separately, into one set of resources: one engine deployment running every chain of
that domain. The domain name becomes the deployment name and prefixes the resource names, for example
`cip-engine-<domain>-routes`.

### Output

Each resource is written to `<outputDirectory>/<Kind>-<name>.yaml`, UTF-8 encoded. Every domain writes to
the same directory, and the domain prefix in resource names keeps the files apart. Two resources of one
kind with one name fail the build with `Duplicate resource '...'`.

Each file is also attached to the project as an artifact of type `yaml`, classified by its file name
without the extension. `mvn install` and `mvn deploy` publish it next to the project's own artifact, for
example `my-app-1.0-Service-cip-engine-orders-domain-v1.yaml`. To depend on one resource, name its
classifier:

```xml
<dependency>
  <groupId>com.example</groupId>
  <artifactId>my-app</artifactId>
  <version>1.0</version>
  <type>yaml</type>
  <classifier>Service-cip-engine-orders-domain-v1</classifier>
</dependency>
```

Depending on the chains and options, a domain yields:

- a Camel K `Integration` running the micro-engine image;
- a ConfigMap with the Camel XML source of the domain's chains;
- a ConfigMap with the integrations configuration, unless `options.integrations` points elsewhere;
- a `Service`, unless `options.service.enabled` is `false`;
- a `ServiceMonitor`, when `options.monitoring.enabled` is `true`;
- two DBaaS Operator `InternalDatabase` resources, `configs` and `checkpoints`, when `options.dbaas.operatorType`
  is `DBAAS`;
- `HTTPRoute` resources for the public, private, and engine routes, and for egress an `HTTPRoute`,
  `ServiceEntry`, and `DestinationRule`, all with `controlPlaneType` set to `ISTIO`.

For Istio egress, supply a literal destination hostname in the input to `build-crs`. The plugin generates these routes without reading common or secured design-time variables from the catalog. Deploy through the catalog when a variable supplies the external hostname or base URL.

Some values are Helm template expressions, such as `{{ .Values.monitoring.interval | default "30s" }}`
for a blank monitoring interval. The files are meant to go into a Helm chart's `templates/` directory, not
straight to `kubectl apply`.

### Resource options

`options` maps to `BuildCRsOptions`. Every field is optional.

| Option | Default | Description |
| --- | --- | --- |
| `replicas` | `1` | Engine replica count. |
| `serviceAccount` | `default` | Service account of the engine pod. |
| `environment` | empty | Extra environment variables for the engine container, one element per variable. |
| `container.image` | `ghcr.io/netcracker/qubership-integration-micro-engine:latest` | Engine image. A blank value takes the default, which `MICRO_ENGINE_CONTAINER_IMAGE` overrides. |
| `container.imagePullPolicy` | `IfNotPresent` | `Always`, `Never`, or `IfNotPresent`. |
| `container.request`, `container.limit` | `1280Mi` for `limit.memory`, otherwise none | `cpu` and `memory` for the container. A blank `limit.memory` takes the default, which `MICRO_ENGINE_CONTAINER_LIMIT_MEMORY` overrides. Without a limit, Camel K sets `512Mi`, and the micro-engine does not fit in it. A `request.memory` above the default needs a `limit.memory` at least as large, or Kubernetes rejects the Deployment. |
| `container.readOnlyRootFilesystem` | `true` | Security context setting. |
| `container.runAsNonRoot` | `true` | Security context setting. |
| `container.runAsUser`, `container.runAsGroup` | `0` | Security context setting. |
| `container.allowPrivilegeEscalation` | `false` | Security context setting. |
| `container.seccompProfileType` | `RuntimeDefault` | `RuntimeDefault`, `Unconfined`, or `Localhost`. |
| `container.capabilities.add`, `container.capabilities.drop` | empty | Linux capabilities. |
| `container.args` | empty | Container arguments. |
| `health.liveness`, `health.readiness`, `health.startup` | disabled | Probes: `enabled`, `schema`, `probe`, `port`, `initialDelay`, `timeout`, `period`, `successThreshold`, `failureThreshold`. |
| `jvm.jar`, `jvm.args` | none | JVM entry point and arguments. |
| `monitoring.enabled` | `false` | Generates a `ServiceMonitor` and sets `MONITORING_ENABLED` for the engine. |
| `monitoring.interval` | `30s` | Scrape interval. |
| `service.enabled` | `true` | Generates a `Service`. |
| `dbaas.enabled` | `true` | Generates the engine's database declarations, together with `dbaas.operatorType`. |
| `dbaas.operatorType` | `CORE` | `CORE` or `DBAAS`. Only `DBAAS` generates resources: an `InternalDatabase` for the `configs` database and one for the `checkpoints` database, named `cip-engine-<domain>-configs` and `cip-engine-<domain>-checkpoints`. `CORE` generates none. |
| `dbaas.operatorNamespace` | `dbaas` | Namespace the DBaaS Operator runs in, written to `spec.operatorNamespace`. The operator skips a resource that names another namespace and writes no status to it. |
| `mount.emptyDirs`, `mount.resources` | empty | Volumes to mount. |
| `integrations.camelKSourcesUtilized` | `false` | The engine reads chains from Camel K sources, so no integrations configuration ConfigMap is generated. |
| `integrations.configurationLocation` | none | Location the engine loads the integrations configuration from; also suppresses the ConfigMap. |
| `integrations.libraryDefinitionsEnabled` | `true` | Lists a DTO library per specification in the integrations configuration. With `false` none is listed, so the engine has to find the DTO classes some other way, for example in its image. |

The plugin always sets two environment variables itself, and they override the same names in
`environment`: `MONITORING_ENABLED` from `monitoring.enabled`, and `DEFAULT_SECRET_ENABLED` from
`defaultSecretEnabled`.

A configuration that exercises most of them:

```xml
<configuration>
  <controlPlaneType>ISTIO</controlPlaneType>
  <options>
    <replicas>2</replicas>
    <container>
      <image>registry.example.com/qip/micro-engine:1.3.0</image>
      <imagePullPolicy>Always</imagePullPolicy>
      <request>
        <cpu>500m</cpu>
        <memory>512Mi</memory>
      </request>
      <limit>
        <memory>1Gi</memory>
      </limit>
    </container>
    <monitoring>
      <enabled>true</enabled>
      <interval>15s</interval>
    </monitoring>
    <dbaas>
      <operatorType>DBAAS</operatorType>
      <operatorNamespace>dbaas</operatorNamespace>
    </dbaas>
    <environment>
      <LOG_LEVEL>INFO</LOG_LEVEL>
    </environment>
  </options>
</configuration>
```

### Build-time environment variables

The plugin's `application.yml` reads a few environment variables of the Maven JVM. The defaults match a
standard QIP installation.

| Variable | Default | Effect |
| --- | --- | --- |
| `MICRO_ENGINE_CONTAINER_IMAGE` | `ghcr.io/netcracker/qubership-integration-micro-engine:latest` | Engine image when `options.container.image` is blank. |
| `MICRO_ENGINE_CONTAINER_LIMIT_MEMORY` | `1280Mi` | Container memory limit when `options.container.limit.memory` is blank. |
| `CIP_EGRESS_GATEWAY_URL` | `egress-gateway:8080` | Egress gateway address used in the routes. |
| `CIP_ISTIO_HOST_RESOURCES_ENABLED` | `true` | Generates the egress `ServiceEntry` and `DestinationRule`. |
| `CIP_REGISTER_INGRESS_CHAIN_ROUTES` | `true` | Generates the public and private gateway routes. |
| `CIP_REGISTER_EGRESS_CHAIN_ROUTES` | `true` | Generates the egress routes. |

Placeholder resolution is strict. A property the plugin needs and does not define fails the build with
`Could not resolve placeholder '...'` instead of leaking `${...}` into a generated resource.

## The `build-libs` goal

`build-libs` has no default phase, so listing it in an execution does nothing on its own. Run it from the
command line, with the plugin declared in the POM:

```bash
mvn qip-integration-build:build-libs
```

Or bind it to a phase in an execution of its own:

```xml
<execution>
  <id>build-libs</id>
  <phase>compile</phase>
  <goals>
    <goal>build-libs</goal>
  </goals>
</execution>
```

| Parameter | Type | User property | Default | Description |
| --- | --- | --- | --- | --- |
| `sourceRoots` | `List<String>` | `cip.sourceRoots` | `${project.basedir}/src/main/integration` | Directories to read services from. |
| `outputDirectory` | `String` | `cip.outputDirectory` | `${project.build.directory}` | Directory the JAR files are written to. |
| `failFast` | `boolean` | `cip.failFast` | `true` | Stops at the first error; `false` skips what fails and reports every error. See [Error handling](#error-handling). |

For every specification of every integration service, the goal generates DTO classes with the code
generator for the service's protocol, compiles them, and writes `<outputDirectory>/<specificationId>.jar`
with the generator's manifest. A service whose protocol has no generator is skipped. A specification with
no DTO classes still gets a JAR, holding only the manifest.

Each JAR is attached to the project as an artifact of type `jar`, classified by its specification id, so
`mvn install` publishes it as `<artifactId>-<version>-<specificationId>.jar`.

By default, the integrations configuration from `build-crs` points the engine at runtime-catalog, not at
these files. To use them, publish them where the engine can reach them and set `libraryUrlTemplate` to
match; see [Library URL](#library-url).

## The `clean` goal

`mvn clean` deletes only `target/`. Files that `build-crs` and `build-libs` wrote to another
`outputDirectory` stay behind, and `clean` removes them. Each build goal records the files it writes in
`<outputDirectory>/.cip-generated-<artifactId>`, named after the module's `artifactId`.
Each module keeps its own list, so modules that share an output directory clean only their own files.

The goal deletes the files listed there, then the list itself. It keeps every other file in the directory,
and the directory too. The list holds the names from every build since the last clean, including files of
chains that have since been removed.

Bind the goal in an execution. It runs in the `clean` phase. Give it the same `outputDirectory` as the build
goals, and add one execution per directory if they differ:

```xml
<execution>
  <id>clean</id>
  <goals>
    <goal>clean</goal>
  </goals>
</execution>
```

A `cip.outputDirectory` set on the command line applies only to that command. Pass it to `mvn clean` as well,
or clean and build in one command, such as `mvn clean install -Dcip.outputDirectory=deploy`. A plain
`mvn clean` looks for the list in `target/` and deletes nothing.

Files written by a plugin version without this goal are on no list, so `clean` keeps them. Delete them by hand
once after upgrading; from then on, the build goals record every file they write.

With the default `outputDirectory`, `maven-clean-plugin` removes `target/` anyway, list included, so this goal
has nothing left to do.

| Parameter | Type | User property | Default | Description |
| --- | --- | --- | --- | --- |
| `outputDirectory` | `String` | `cip.outputDirectory` | `${project.build.directory}` | Directory that holds the `.cip-generated-<artifactId>` list. |

## Error handling

With `failFast` left at `true`, a goal stops at the first error and Maven reports it.

With `failFast` set to `false`, a goal skips what fails, logs each error at `ERROR` level, and carries on.
The build still fails at the end, with the number of errors:

```text
Failed to generate K8s resources: 3 error(s) occurred
```

What a failure skips depends on where it happens:

| Stage | A failure skips | Build continues with |
| --- | --- | --- |
| Loading services, both goals | that service file | the other services, then stops before any chain or library is built |
| Reading chains, `build-crs` | that chain | the other chains |
| Building a snapshot, `build-crs` | that chain | the rest of its domain |
| Building and writing a domain's resources, `build-crs` | that domain | the other domains |
| Building DTO libraries, `build-libs` | the rest of that service's specifications | the other services |

Chains and libraries depend on the services, so a service that fails to load stops the goal once every
service file has been read. Chains that name the missing service would only fail again.

The resources and libraries that did build are written and attached as usual, so you can inspect them. A
domain is built from the chains that remain, even when none does. The build still fails, so nothing is
installed or deployed.

```bash
mvn compile -Dcip.failFast=false
```

## Migrations

Exported chain and service files carry a format version, and the pipeline migrates each file to the
current format before reading it. The plugin reuses runtime-catalog's import migrations unchanged.

### How the version of a file is found

The reader asks a list of strategies, in order, which migrations the file has already been through, and
takes the first answer:

1. `content.migrations`, a list such as `[100, 101, 102]` inside `content`.
2. `migrations` at the top level.
3. `fileVersion`, the oldest format: `fileVersion: N` means migrations `1` through `N`.

The migrations the file lacks are then applied in ascending order. A file that lists a migration the
plugin does not know was exported by a newer QIP version, and the build fails with
`Unable to import an entity exported from a newer version`. Upgrade the plugin to read it.

### Files without migration metadata

A file with none of these fields is read as current, and no migration is applied to it. Every export the
catalog writes carries `migrations` or `fileVersion`. The VS Code extension writes files in the current
format without either field, and so does a person writing a file by hand. runtime-catalog reads such a
file the same way.

An old file that lost its metadata is read as current too, and nothing moves its fields into `content`. A
chain then fails to read, while a service is read with only its id and name.

Specification group and specification files have no version of their own. A file already in the `content`
layout is read as is; an older one is migrated with the versions of the service file it belongs to.

The revert migrations in the pipeline, which rewrite documents into the legacy export format, run only on
export and never in the plugin.

## Snapshots

runtime-catalog builds resources from snapshots stored in its database. The plugin has no database, so
`SnapshotBuildService` builds an in-memory snapshot from each chain it reads, once per domain the chain
goes into. The result has the shape the catalog's snapshots have, so the shared resource builders cannot
tell them apart.

What building a snapshot does:

- **Verifies element properties first.** Every verification error is logged with its chain, element, and
  type, and the build fails with the first one: `Failed to build snapshot for chain '<name>' (<id>): ...`.
- **Gives each element a new random id**, keeping the export id as the original id. Connections and
  swimlane references are rewired to the new IDs.
- **Builds each element once.** The chain's element list is flat, containers and their children side by
  side. The snapshot is built from the root elements down and then flattened, and a repeated id fails the
  build.
- **Attaches a service environment** to every `service-call`, `async-api-trigger`, and `http-trigger` that
  names a service, looked up among the loaded services. An element that names a service missing from the
  source roots fails the build with `Integration service not found: <id>`.

The environment is chosen as follows: the environment whose id matches the service's
`activeEnvironmentId`, otherwise the service's first environment, otherwise an empty placeholder marked
not activated. runtime-catalog decides per service type and does not always fall back to the first
environment, so an `EXTERNAL` service without an active environment can resolve differently here.

The snapshot name is the time the snapshot was built, read from the clock rather than from
`outputTimestamp`. Together with the random IDs, this makes two builds of the same sources differ in the
source and integrations configuration ConfigMaps, even with `outputTimestamp` set, and every rebuild reads
as a change in a GitOps diff.

## Limitations

- No `skip` parameter, and the goals are not marked thread-safe.
- Output is not reproducible, even with `outputTimestamp` set; see [Snapshots](#snapshots).

## Building the plugin

```bash
mvn -pl integration-build-maven-plugin -am clean install -Dgpg.skip=true
```

The plugin depends on `qip-integration-build-pipeline` at the version pinned by
`qip.integration-build-pipeline.revision` in `pom.xml`, with `${changelist}` appended. A development build
resolves the library from the reactor; a release resolves the published JAR.
`scripts/check-version-invariants.sh` keeps the pin equal to the library's revision.
