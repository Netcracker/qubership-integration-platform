# Cloud Integration Platform

(formerly known as *Qubership Integration Platform*)

Open-source integration and orchestration platform built on Apache Camel. Lets you build integration flows (chains) with data transformation, process orchestration, and mapping between system formats. Deployed on Kubernetes; Docker Compose is used for local development.

This repository is a **monorepo** that consolidates the previously separate `qubership-integration-*` repositories with full Git history preserved.

## Repository layout

| Directory              | Role                                                                                          | Stack                                                                       |
| ---------------------- | --------------------------------------------------------------------------------------------- | --------------------------------------------------------------------------- |
| `infrastructure/`      | Docker Compose, Helm charts, Nginx routing for local development                              | Docker, Helm, Nginx, Consul                                                 |
| `engine/`              | Execution engine (Spring Boot variant)                                                        | Java 21, Spring Boot 4.1.1, Apache Camel 4.22.2, PostgreSQL, OpenSearch, Consul |
| `micro-engine/`        | Execution engine (Quarkus variant) — faster startup, lower memory                             | Java 21, Quarkus 3.40.2, Apache Camel 4.22.2                                    |
| `runtime-catalog/`     | Central catalog: chains, elements, deployments, snapshots, specifications, systems, variables | Java 21, Spring Boot 4.1.1, PostgreSQL, Consul, Flyway                        |
| `sessions-management/` | Recorded sessions of integration flow executions                                              | Java 21, Spring Boot 4.1.1, OpenSearch, Consul                                |
| `ai-service/`          | AI assistant for chain design, planning, and catalog implementation                           | Java 21, Quarkus 3.33.3, LangChain4j                                          |
| `testing-service/`     | Test cases, endpoint mocks and test runs for chains — host port 8095 in the local stack        | Go 1.22, Fiber, bun ORM, PostgreSQL                                         |
| `ui/`                  | Web UI — visual flow editor, chain/service management, session monitoring                     | React 18, TypeScript, Vite, Ant Design 5                                    |
| `vscode-extension/`    | VS Code extension for offline chain/service editing                                           | TypeScript, VS Code Extension API                                           |
| `schemas/`             | JSON Schema definitions for chains, services, elements                                        | TypeScript, JSON Schema, Gulp                                               |
| `checkstyle/`          | Shared Checkstyle rules (`qip-checkstyle` artifact)                                           | XML, Maven                                                                  |
| `help/`                | Documentation consumed by UI and VS Code extension                                            | Markdown                                                                    |
| `parents/`             | Shared Maven parent POMs: base, Spring Boot, and Quarkus                                      | Maven                                                                       |
| `bom/`                 | `qip-bom`, the BOM that lists every published Maven module at its version                     | Maven                                                                       |
| `e2e/`                 | End-to-end suite: the whole local stack, which it provisions, and the VS Code editors         | TypeScript, Playwright                                                      |

## Getting started

End-to-end recipe to go from a fresh clone to a running platform.

### Step 1 — Build the Java modules

```bash
mvn clean install "-Dgpg.skip=true" "-DskipTests"
```

- `-Dgpg.skip=true` is required locally (GPG signing is configured for release publishing).
- `-DskipTests` is optional — it cuts ~2x off the build time. Drop it if you want the full test suite.

Per-module rebuild: `mvn -pl engine -am clean install -Dgpg.skip=true -DskipTests`.

### Step 2 — Install npm dependencies and build schemas

```bash
npm install
npm -w @netcracker/qip-schemas run build
```

- `npm install` populates the root `node_modules/` plus per-workspace symlinks for `schemas`, `ui`, and `vscode-extension`.
- `npm -w @netcracker/qip-schemas run build` resolves `$ref` references, generates TypeScript types, and writes `schemas/dist/index.mjs` (runtime `schemasByType` map). Must run **before** building the UI or VS Code extension.

### Step 3 — Build and run the UI

```bash
npm -w @netcracker/qip-ui run build
```

The `fetch-docs` step copies [`help/docs/`](help/docs/) into `ui/public/doc/`.

### Step 4 — Start the local backend stack

```bash
docker compose -f infrastructure/docker/docker-compose.yml up -d --build
```

Builds four application images — three from the JARs produced in Step 1, plus the testing service from its Go sources — and starts them alongside PostgreSQL, Consul, OpenSearch, and an Nginx proxy. The testing service answers on <http://localhost:8095> directly, and through the proxy under `/api/v1/qip/testing-service/`.

If your integration chains use Kafka, RabbitMQ, Redis, or Google Pub/Sub, start the corresponding optional service alongside the main stack:

```bash
docker compose -f infrastructure/docker/docker-compose.yml -f infrastructure/docker/docker-compose.kafka.yml up -d --build
```

Available overlays: `docker-compose.kafka.yml`, `docker-compose.rabbitmq.yml`, `docker-compose.redis.yml`, `docker-compose.pubsub.yml`, `docker-compose.sftp.yml`.

To add Rocky to the local stack, build the AI service and start the Compose `ai` profile. Rocky answers platform
questions, explains existing chains, manages catalog entries, imports specifications, and deploys existing chains.
See the [AI service build guide](ai-service/README.md#build-the-service) and
[local Rocky quickstart](ai-service/docs/quickstart.md).

### Step 5 — Start the UI dev server

```bash
npm -w @netcracker/qip-ui run dev
```

- **<http://localhost:4200>** — direct Vite dev server with hot-reload. Recommended for UI development.
- **<http://localhost:8080>** — Nginx proxy. Routes `/api/*` to backends and proxies `/` to the Vite dev server.

### VS Code extension

The extension provides offline visual editors for `.chain.cip.yaml` and `.service.cip.yaml` files. It does not require the backend stack.

`*.qip.yaml` files from earlier versions do not open in the extension. Rename them to `*.cip.yaml`.

The extension no longer reads `.config.qip.yaml`. File extensions are always `*.cip.yaml`, so you can delete the file.

```bash
npm install                                           # if not done already
npm -w @netcracker/qip-vscode-extension run build     # builds schemas -> UI library -> extension
```

Then open the `vscode-extension/` directory in VS Code and press **F5** to launch the extension in debug mode.

Alternatively, run in a browser:

```bash
npm -w @netcracker/qip-vscode-extension run run-in-browser
```

## Running tests

See the [contribution guide](CONTRIBUTING.md#development-checks) for the CI policy and local checks by module.

```bash
mvn test -Dgpg.skip=true                         # Java tests (all modules)
mvn -pl engine test -Dgpg.skip=true              # Java tests (single module)
npm test --workspaces --if-present                # Frontend tests (schemas, ui, vscode-extension)
npm -w @netcracker/qip-schemas test               # Schema conformance tests (AJV)
npm -w @netcracker/qip-ui test                    # UI unit tests (Jest)
npm -w @netcracker/qip-vscode-extension test      # Extension unit tests (Jest)
```

`testing-service/` is a Go module and stands outside both the Maven reactor and the npm workspaces. Build and test it with the Go toolchain instead:

```bash
cd testing-service
go build ./...
go test ./...                                     # default suite, no Docker needed
go test -tags integration ./...                   # PostgreSQL through testcontainers
```

The `go` directive is pinned to 1.22 — see [testing-service/AGENTS.md](testing-service/AGENTS.md) for why, and for the rest of the module's conventions.

`e2e/` holds the Playwright end-to-end suite, and it stands outside the npm workspaces too, so it needs its own install:

```bash
cd e2e
npm install
npm test                                          # the whole suite, about 12 minutes
npm test -- --project=schema --project=harness    # the product's tracked files and the suite's own code, no stack needed
npm test -- --project=vscode                      # the VS Code extension's editors in VS Code for the web, no stack needed
```

The suite provisions the Compose stack itself: it starts whatever is down, and it rebuilds a service whose sources have outrun the image its container runs. It also builds and serves the UI bundle, so it needs no dev server. See [e2e/README.md](e2e/README.md) for the prerequisites, the flags, and how to read a failure.

## License

Apache License 2.0 — see [LICENSE](LICENSE).

## Contributing

See [CONTRIBUTING.md](CONTRIBUTING.md).
