# Kestra Helm Plugin

## What

- Provides plugin components under `io.kestra.plugin.helm`.
- Wraps the `helm` CLI as orchestrated tasks: `Upgrade`, `Uninstall`, `Rollback`, `Status`, `Template`.
- Provides `ReleaseTrigger`, which starts a flow when a release reaches a new revision or status.

## Why

- What user problem does this solve? Teams deploying Kubernetes applications from Helm charts otherwise shell out to `helm upgrade` from a `Shell` or `PodCreate` task, which gives no rollback primitive, no dry-run diff, and no record of what is running where once the execution ends.
- Why would a team adopt this plugin in a workflow? The deploy becomes one step in a broader flow — build the image, run migrations, deploy the chart, smoke-test, notify — instead of an opaque command, and on the Enterprise Edition each Kubernetes object the release manages is registered as an Asset.
- What operational/business outcome does it enable? A queryable deployment inventory, lineage from the values file in Git to the running Deployment, and a safe promotion path where `Template` or a server-side dry run renders the change for review before `Upgrade` applies it.

## How

### Architecture

Single-module plugin. Source packages under `io.kestra.plugin`:

- `helm` — the five tasks and the trigger, plus the `AbstractHelm` / `AbstractHelmRelease` / `AbstractHelmPollingTrigger` bases
- `helm.models` — release parsing, task outputs, flag and status enums
- `helm.services` — Asset emission, resource selection by kind, release Secret decoding
- `helm.shared` — from the `plugin-helm-lib` dependency (shared with plugin-ee-helm, not in this repo): the Kubernetes object address, manifest parsing, chart sourcing, chart and values arguments, kubeconfig rendering

`AbstractHelm` extends `AbstractExecScript` for container execution (task runner, image, env, `beforeCommands`, `failFast`, and `durable` on Kestra 2.1+) and assembles the helm commands. `AbstractHelmRelease` adds the cluster connection, release identity, and Asset emission. `Template` extends `AbstractHelm` directly because it never contacts a cluster and emits no Assets. `AbstractHelmPollingTrigger` repeats the connection fields for triggers, which cannot extend a `Task`, and builds a fabric8 client instead of a kubeconfig file.

Infrastructure dependencies (Docker Compose services):

- `app`

### Key Plugin Classes

- `io.kestra.plugin.helm.Upgrade` — `helm upgrade --install`
- `io.kestra.plugin.helm.Uninstall` — `helm uninstall`, soft-deletes the matching Assets
- `io.kestra.plugin.helm.Rollback` — `helm rollback`
- `io.kestra.plugin.helm.Status` — `helm status`, read-only
- `io.kestra.plugin.helm.Template` — `helm template`, no cluster contact
- `io.kestra.plugin.helm.ReleaseTrigger` — polls Helm's release Secrets, stateful via `StatefulTriggerService`

### Project Structure

```
plugin-helm/
├── .github/setup-unit.sh          # creates the kind cluster the integration test needs
├── src/main/java/io/kestra/plugin/helm/
│   ├── models/
│   └── services/
├── src/test/java/io/kestra/plugin/helm/
├── build.gradle
└── README.md
```

## Local rules

- Base the wording on the implemented packages and classes, not on template README text.
- The plugin targets **Helm 4** and **Kestra 1.3.x**. The default image is `alpine/helm:4.3.0`; a Helm 3 image rejects `--rollback-on-failure` and `--force-replace`. The dev `Dockerfile` is pinned to `kestra/kestra:v1.3.39` because `:latest` now resolves to Kestra 2.x, which fails at runtime against a 1.3.x-compiled plugin.
- Helm commands are assembled as shell strings, so every user-supplied value must go through `AbstractHelm.quote()`, except the chart, repository, version and values files: `plugin-helm-lib`'s `HelmArguments` passes those as environment variables (`KESTRA_HELM_CHART`, `KESTRA_HELM_REPO`, `KESTRA_HELM_VERSION`, `KESTRA_HELM_VALUES_<i>`) and the command text only holds `"$VAR"`; `AbstractHelm.execute` merges them over the task's own `env`; the lib refuses any of those values holding a Pebble opening delimiter (`{{`, `{%`, `{#`), because the task runner renders the environment again.
- Asset ids and types follow plugin-ee-helm's: `helm:` plus the lib's `KubernetesObject.address()`, type `KubernetesObject.type()`, no asset for the release itself (`AssetService`).
- Command strings are wrapped in `Property.ofValue`, which carries an already-resolved value, so Pebble never evaluates them — use paths relative to the container working directory rather than `{{ workingDir }}` or `{{ outputFiles[...] }}` placeholders.
- Tests that exercise a task runner must build their run context with `TestsUtils.mockRunContext`, not `runContextFactory.of()`; only the former initialises the context, and without it the Docker runner fails on a null `Optional`.
- Triggers never run the `helm` CLI: a container per poll is too heavy. `ReleaseTrigger` lists the `sh.helm.release.v1.*` Secrets (`owner=helm`) metadata-only and paged (`listAsPartialObjectMetadata`), and fetches and decodes the full Secret with `ReleaseStorageService` only for releases that fire. A raw `kubeconfig` is loaded on the worker, so `KubeConfigService.requireInlineCredentials` rejects `exec`, `auth-provider`, and file-path fields before it is loaded. Pick the latest revision per release before filtering by status — a failed revision keeps `status=failed` in history after a later one succeeds. Its tests run against fabric8's CRUD mock server (`@EnableKubernetesMockClient(crud = true)`), not kind.
- Chart and values sourcing covers Helm repository, OCI registry, and local path. Git-sourced charts are handled by cloning with `io.kestra.plugin.git.Clone` inside a `WorkingDirectory`, not by a `git` block on the task.

## References

- https://kestra.io/docs/plugin-developer-guide
- https://kestra.io/docs/plugin-developer-guide/contribution-guidelines
- https://helm.sh/docs/helm/helm/
