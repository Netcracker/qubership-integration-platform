---
description: "End-to-end suite: what it is for, how a run provisions its stack, how data is isolated, and when to load the e2e-spec-authoring skill."
applyTo: "e2e/**"
---

### Project overview

`e2e/` holds the end-to-end suite. It runs against one of two local targets, which `CIP_TARGET`
picks: `compose`, the default, is the stack from `infrastructure/docker/docker-compose.yml`, and `k8s` is
a local cluster where the suite installs `infrastructure/helm/cip-dev` into namespace `cip-e2e`. It
answers one question before a release: does the platform still work. It produces a report; a person
reads the report and decides what to fix.

Stack: `@playwright/test` as the runner, TypeScript, ESM. The `request` fixture drives HTTP without
a browser, so API specs and browser specs share one runner and one report.

The module sits **outside the npm workspaces** on purpose. `ui-build.yaml` runs
`npm ci` at the repository root, so a workspace entry would pull Playwright and
its browser into every UI job and for every contributor who never runs these tests. `e2e/` keeps its
own `package.json` and lockfile, and `npm install` runs inside the directory.

`e2e/README.md` covers running the suite and reading its result: every command, flag, and state
file, provisioning, residue, and troubleshooting. This file holds what any work under `e2e/` needs.

**Before you write or change a spec, a fixture, a registry row, or the code under `support/`, load
the `e2e-spec-authoring` skill.** It holds the rules for a spec, the coverage registries, the shared
corpus, residue, and frozen fixtures, and its `browser.md` holds the rules for `specs/ui/` and
`specs/vscode/`.

### Commands

Before the first run on a host, follow **Quick start** in `e2e/README.md`. It covers Linux, macOS,
native Windows, and WSL, including dependency installation and Kubernetes bootstrap. Keep the
checkout, dependencies, and tools in the same host environment. Native Windows uses Windows Node
and CLIs; bootstrap uses Git Bash. WSL uses Linux tools and its own checkout and `node_modules`.

From the repository root, `npm --prefix e2e run test:compose` and
`npm --prefix e2e run test:k8s` select the target in every supported shell. The commands below run
inside `e2e/`; inline environment assignments elsewhere in this file and the README use Bash
syntax. In PowerShell, set `$env:NAME = "value"` before the command and remove it afterward.

```sh
npm run check-types          # type-check
npm test -- --project=schema --project=harness  # the specs that need no stack
npm test -- --project=vscode # the extension's editors, no stack; never with --no-deps
npm run test:compose         # a full Compose run; test:k8s selects Kubernetes
npm run reconcile           # check the registries against the run
npx playwright test --list   # count the cases and the projects; starts nothing
```

For one runtime case against a kept corpus, follow **Reproducing one case** in `e2e/README.md`.
Put `--no-deps` on every `--grep` and every file path; `e2e/README.md` says why. Every runtime case
reruns against a kept corpus; a case that cannot is a case to fix, not to document.
The `vscode` project is the exception: its dependencies need no stack, build what is stale,
and start the server its cases use, so it always runs with them.

The VS Code extension's integration tests are a sibling suite with their own runner, not Playwright
specs. A case that calls the `vscode` API, a command or `workspace.fs`, goes under
`vscode-extension/src/web/test/suite/`, never under `specs/`. A case about an editor's webview, what
it shows and what it sends the extension, goes in the `vscode` project under `specs/vscode/`, which
drives VS Code for the web on port 3917 with the extension of this checkout. The suites meet on
`vscode-extension/src/web/test/golden/`, which `specs/api/extension-output.spec.ts` imports into the
catalog, and two suites write it: the files at its top level come from the extension's own
integration suite, and the ones under `golden/import/` from the Jest cases in
`vscode-extension/tests/web/import/`, which the integration bundle never loads. Regenerate a golden
in the suite that writes it.

### CI

`.github/workflows/e2e-k8s.yaml` runs the full suite on a kind cluster, nightly on `main` and on
manual dispatch. `.github/workflows/e2e-pr.yaml` always runs `schema` and `harness` on
Linux with the Compose target. When `host-platforms` runs, it checks both projects on Kubernetes
and `ai-tests` on both targets. These projects need no product stack.

Before excluding a path from a PR check in `support/pr-changes.mjs`, verify that the check uses
none of the files under that path. Trace imports, files read at runtime, and build inputs.
Add harness cases for the path alone and in a diff with a file that needs the check.
Keep the check when the dependency is unclear.

For local Windows and macOS runs, follow
`e2e/README.md`. Run `npm run check-types`
and `npm test -- --project=schema --project=harness` locally before pushing a change to `e2e/`
or to a tree the two projects read:
`schemas/src/main/resources/conf-model/`, `schemas/src/test/resources/samples/`, `infrastructure/`,
and the import-file migration classes under `integration-build-pipeline/`. `harness` also holds
`specs/harness/title-rules.spec.ts`, which checks the describes, titles, and tags of every spec.
The workflow's `vscode` job runs `--project=vscode` and `npm run reconcile -- --only=vscode-messages`
when the pull request changes a path that `support/pr-changes.mjs` lists. That project needs no
stack either, so run it before pushing a change to `vscode-extension/`, `ui/`, or `schemas/`.
Its `classic`, `micro`, and `ui` jobs each run one lane of `support/lanes.mjs` through
`_e2e-kind.yaml`, the workflow the nightly calls, when `support/pr-changes.mjs` maps a changed path
to that job. A project in no lane runs only nightly. The rest of the suite provisions a Compose
stack or a cluster namespace and expects to own it for the length of the run.

The job's step summary comes from `support/run-summary.mjs`, and `support/run-page.mjs` writes the
run page, which the job uploads unzipped beside Playwright's HTML report. Every scheduled run mails
an HTML report that `support/run-email.mjs` writes through the org email action to `vars.EMAIL_TO`,
passed or failed, with the verdict in the subject; a dispatch mails it only to the addresses in its
`email-to` input. `support/email-recipients.mjs` masks the recipients in the public log. All three
render one model from `support/run-model.mjs`: they name a test by its describe path and title
joined with ` › `, count the product, setup, and suite project groups apart, mark each failed test
as new, intermittent, or still failing from the `e2e-outcomes` artifacts of earlier runs on the
branch, which `support/run-history.mjs` reads, and list a `test.fail()` case that passed apart, as a
pin to remove. The email gives each failed test the command that reruns it alone.
The summary also reads `coverage.json`, which `npm run reconcile` writes, and the `resource-peaks`
and `metaspace` attachments of `specs/env/process-envelope.spec.ts`.

### Provisioning

`npx playwright test` brings the stack to this checkout before any project starts. The
"Provisioning" section of `e2e/README.md` lists what it does and what it prints; a change to the
provisioner keeps the rules below.

- **A running container that is already current is never recreated**, because a developer may be
  debugging on the same stack.
- **Rebuilding takes two commands.** The service Dockerfiles copy a jar the host already built
  (`runtime-catalog/Dockerfile:24`), so `mvn install` runs first and `docker compose up -d --build`
  second. `--build` on its own repackages whatever sits in `target/` and compiles no Java.
- **Configuration recreates rather than rebuilds.** A change to
  `infrastructure/docker/docker-compose.yml` or to an env file a service reads is compared against
  the **container's** creation time rather than the image's, and answered with
  `up -d --force-recreate`. A change under `infrastructure/docker/nginx/` is read by a proxy reload
  instead, since that directory is bind-mounted.
- **Every created or recreated container is followed by `Env.reloadProxy()`.** nginx resolves
  `proxy_pass http://engine:8080` once, at config load, with no `resolver` in scope, so a recreated
  backend leaves the proxy pointing at an address Docker has since handed to another container.
  `restartWith` reloads the proxy itself for the same reason.
- **A selection that needs no stack skips provisioning.** Playwright runs `globalSetup` once per run
  and has no flag that skips it, so `globalSetup` returns before it mints a run token when every
  selected project declares `metadata: { stack: false }` in `playwright.config.ts`. The selection
  is read off `config.argv`, because `config.grep` serializes to `{}` and `config.projects` lists
  every declared project. Without that return, `--project=schema --project=harness` or
  `--project=vscode` could not run on a machine with no Docker.

On `k8s` the suite provisions the namespace, never the cluster; `e2e/k8s/bootstrap-cluster.sh`
prepares the cluster. Every Kubernetes target uses Istio ambient, with ready Istio CNI and ztunnel.
For Docker Desktop kubeadm, follow **Docker Desktop kubeadm** in `e2e/k8s/README.md`: bootstrap
with `--prepare-node` prepares the node's netns mount before installing ambient. Repeat preparation
after the Docker Desktop VM restarts. `--kind` instead selects a separate `kind-qip` cluster;
choose the requested target before bootstrap. The cluster versions are pinned in the script and in `e2e/k8s/README.md`.
`infrastructure/helm/cip-dev/README.md` also pins Gateway API and Istio, and
`.github/workflows/_e2e-kind.yaml` pins kind and istioctl. Bump them in all four places together.
`env/provision/k8s.ts` checks the kube-context, the Gateway API CRDs, Istio, the camel-k operator,
and metrics-server in that order, and fails on the first one missing, naming the section of
`e2e/k8s/README.md` that installs it. It then builds the images, each tagged with a hash over its
own sources. With `E2E_BOOTSTRAP_LOG` set, as on CI, where the bootstrap runs in the background, it
builds the images first and waits for the bootstrap before the check. Then it runs
`helm upgrade --install cip infrastructure/helm/cip-dev -n cip-e2e -f e2e/k8s/values.e2e.yaml`. A chart
change the suite needs goes in the chart as an optional value with a default that renders what it
rendered before, and `e2e/k8s/values.e2e.yaml` sets it.

On Docker Desktop, three limits apply to a local cluster; the "Cluster" section of
`e2e/k8s/README.md` lists them.

**On Compose, provisioning does not start the broker overlays.** `Env.ensureOverlay(overlay)` brings
one up, composed with the base file under the same project name, when the `brokers-seed` project
needs it, and leaves a healthy overlay alone. On `k8s` the release installs the brokers as `cip-dev`
subcharts unless `E2E_BROKERS=0`, `ensureOverlay` waits for their rollout and host port when
`brokers-seed` or `brokers-micro-seed` calls it, and `removeOverlay` does nothing.
`Env.restartOverlay(overlay)` restarts the overlay's own broker container without recreating it, and
only `broker-restart.spec.ts` calls it. A spec reaches all three through the `env` fixture, never by
calling `docker` or `kubectl`.

### Layout

```text
e2e/
  playwright.config.ts   the projects both targets run, and the project list for the run
  env/                   index.ts (the Env interface), target.ts (reads CIP_TARGET),
                         target-setup.ts (each target's Env, provisioner, and projects),
                         compose.ts and k8s.ts (the two Envs), provision.ts (the globalSetup),
                         containers.ts (host ports per target, the broker ones included),
                         overlays.ts (the broker readiness probes both Envs share)
  env/provision/         compose.ts and k8s.ts (each target's provisioner), common.ts (what
                         both share)
  support/               the fixtures, the service clients, the corpus and broker seeds, the
                         sweep, the page guard, and the run report, summary, and email
  fixtures/              the chains, services, specifications, and archives the specs import,
                         and the axis generator
  k8s/                   the chart values for cip-e2e, the cluster bootstrap script, and the page
                         that installs a cluster
  registry/              what the suite claims to cover, read off the tracked schemas
  specs/schema/          no stack needed: the product's routes, Compose files, migrations, schemas
  specs/harness/         no stack needed: the suite's own code, registries, and lint rules
  specs/api/             parallel-safe
  specs/seed/            imports and deploys the shared corpus, and removes it again
  specs/tooling/         the testing service works as a tool, before runtime leans on it
  specs/runtime/         calls the seeded chains and asserts what they did
  specs/env/             restarts a service; one worker, after api, runtime and ui
  specs/brokers-seed/    imports and deploys fixtures/brokers/, outside the shared corpus
  specs/brokers/         one file per transport, plus the AsyncAPI, trigger-idempotency,
                         Kafka security (kafka-security.spec.ts), missing-target, and
                         broker-restart cases
  specs/global/          reads over the whole platform, or over state it shares; one
                         worker, after api, runtime, env and ui
  specs/schemas-build/   builds schemas/ when its sources are newer; no stack
  specs/ui-server/       builds and serves the UI bundle on 4200, then stops it
  specs/ui/              the browser layer, Chromium through the proxy; imports `test`
                         from support/page-guard.ts, which fails a case on a page error
  specs/vscode-server/   builds the UI library and the extension when stale, serves VS Code
                         for the web on 3917, then stops it; no stack
  specs/vscode/          the extension's editors in VS Code for the web, one worker, no stack;
                         imports `test` from support/vscode-guard.ts, which fails a case on
                         an error in any frame and records the webview's messages
  specs/seed-micro/      k8s only: the micro copy of the corpus, on a micro domain of the run
  specs/brokers-micro-seed/
                         k8s only: the micro copy of fixtures/brokers/, on a micro domain of its own
  specs/runtime-micro-redeploy/
                         k8s only: micro cases that deploy their own chains, each file on a micro
                         domain of its own, one file at a time
  specs/k8s/             k8s only: custom resources, gateway routes, discovery, /e2e/ locations,
                         and a micro domain that a broken chain takes down
  pages/                 page objects for the UI, plus the shared TableView and VsCodePage
```

`runtime-micro`, `brokers-micro`, `global-micro`, and `env-micro` have no directory of their own:
each runs files of its classic counterpart against the micro engine. Every micro project leaves out
the cases tagged `@classic-only`, and each such case names its reason in a `classic-only`
annotation; `e2e/README.md` lists the projects and explains the tag.

`playwright.config.ts` declares the projects both targets run, and `env/target-setup.ts` declares
the ones only one target runs and the broker projects `E2E_BROKERS` turns off, through
`TargetSetup.projects`. The project list and every `dependencies` list come from those two places
and nowhere else. The common list never names a target. A project or a spec file one target leaves
out goes in that target's `absent` list, which the report header prints with the reason.

### Isolation on a shared stack

One Postgres and one engine serve every worker, so specs split their data two ways.

- **Shared and read-only.** Fixture chains a seed step imports and deploys once per run. Templates
  carry `{{RUN}}` so two runs cannot collide on an HTTP trigger `contextPath`: the deploy is refused
  with 409 naming the chain that holds the path (#840), so a run without the token fails its own
  seed.
- **Mutable and per worker.** Anything a spec creates. Chains and folders go under a per-worker
  folder; deleting the folder cascades. Entities with no folder carry the run token in their name.

**Size a deploy poll on about 5 s.** The `TasksScheduler` method that reads deployment updates is
`@Scheduled(fixedDelay = 2500)`, but its body blocks inside
`ConsulService.waitForDeploymentsUpdate()` for up to 20 s (`WAIT_TIMEOUT_STRING`), and Consul
returns the moment the KV index moves. Measured over 15 deploys, the pickup took a median of 2.165 s and a maximum of 3.113 s, so 2.5 s is too short and
20 s over-provisions sixfold.

### Reading a failure

`retries: 0` also removes `on-first-retry`, the trigger trace capture is conventionally hung on, so
`trace: "retain-on-failure"` replaces it. Four attachments go with it, and `support/diagnostics.ts`
owns all four:

- the engine's own lines for the chain under test, selected by **chain id out of the MDC**
  (`[chain_id=…] [chain=…]`) rather than by a grep for the name, plus the unfiltered tail: a route
  that never started logs nothing under its own id, and the reason sits in the lines around it;
- what `Env.engineEvidence()` returns. On a micro project that is the domain pod's log from its
  start and its last lines, the previous container's log after a restart, the pod's description
  with its events, and the Integration, read while the pod still exists. A failed micro case also
  records its run in `.e2e-k8s-micro-failure`, and the micro teardowns and the end-of-run sweep then
  keep the run's entities, so the CI cluster dump still finds the micro pods;
- the session JSON, and a UI link at `/chains/{chainId}/sessions/{sessionId}`, since the session
  route is nested inside the chain in `ui/src/App.tsx` and `/sessions/{id}` alone opens nothing;
- when the spec found no session, an attachment saying which token it waited for.

`support/report.ts` runs **after** the run, loaded by `node --experimental-strip-types`, where a
`.js` specifier pointing at a `.ts` file resolves to nothing. Its runtime imports therefore name the
`.ts` file itself, and `allowImportingTsExtensions` in `tsconfig.json` lets `tsc` check it. Anything
holding a `TestInfo` belongs in `diagnostics.ts`.

The run header is written in `globalSetup`, the only place that survives Playwright clearing
`test-results/` at the start of a run. A report that does not say what it tested cannot be trusted.

### Related

- Design and rollout: issue #710.
- `specs/env/service-type-roundtrip.spec.ts` is the live check for the per-type service file format
  (#553).
