# KubeOptix Configurations API Helm Chart

> **Elevator pitch:** Deploy the KubeOptix Configurations REST API and its supporting OpenShift build resources.

This chart is part of the [`kubeoptix-configurations`](../../README.md) service. It installs the API; PostgreSQL is deployed separately with the sibling `helm/postgresql` chart.

## Table of Contents

- [Overview](#overview)
- [Prerequisites](#prerequisites)
- [Quick Start](#quick-start)
- [Resources and configuration](#resources-and-configuration)
- [Development and validation](#development-and-validation)
- [Contributing](#contributing)
- [Security](#security)
- [License](#license)

## Overview

The chart creates a single-instance Quarkus API workload, its internal Service, and OpenShift build resources. It does not expose a Route or create a headless Service.

## Prerequisites

- Helm 3 and an OpenShift cluster configured for OpenShift `BuildConfig` and `ImageStream` resources.
- A PostgreSQL instance and its credential Secret in the target namespace.
- For source builds, a Git authentication Secret in the same namespace as the `BuildConfig`.

## Quick Start

Render the chart before installing:

```bash
helm lint ./helm/configurations-api
helm template kubeoptix-configurations ./helm/configurations-api \
  --namespace shiftwise-ai
```

Install or upgrade the API:

```bash
helm upgrade --install kubeoptix-configurations ./helm/configurations-api \
  --namespace shiftwise-ai \
  --create-namespace
```

The chart expects the database Secret `kubeoptix-db` by default. The root `install.sh` can copy the Git source Secret from `github-auth` to `shiftwise-ai` before installing the chart.

## Resources and configuration

The chart creates:

- A `StatefulSet` with one replica.
- A `Service` named `configurations-api` on port `8000`.
- A `PodDisruptionBudget` with `minAvailable: 1`.
- An OpenShift `ImageStream` and `BuildConfig` that default to the public repository's `main` branch.

Use `values.yaml` or a custom values file to adjust the image, resource requests/limits, probes, database Secret, and source build settings. Do not put database credentials or Git tokens in a committed values file.

## Development and validation

Render with the checked-in example values file:

```bash
helm template kubeoptix-configurations ./helm/configurations-api \
  --values ./helm/configurations-api/values.example.yaml
```

The root project test/build commands and API details are documented in the [service README](../../README.md).

## Contributing

Follow the parent repository's [contribution guide](../../CONTRIBUTING.md) and validate chart changes with `helm lint` and `helm template`.

## Security

Do not commit database credentials or Git tokens in chart values. Supply secrets through the cluster's Secret mechanism and report vulnerabilities privately to project maintainers rather than through public issues.

## License

This chart is distributed under the repository's [Apache License 2.0](../../LICENSE).
