# KubeOptix Configurations API Helm Chart

> **Elevator pitch:** Deploy the KubeOptix Configurations REST API and its supporting OpenShift build resources.

This chart is part of the [`kubeoptix-configurations`](../../README.md) service.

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
- The existing `harvester-app-data` PVC in the same namespace. The chart mounts it read-write at `/app/data`; configure a different existing claim with `storage.existingClaim`.
- For a ReadWriteOnce claim, ensure the StorageClass permits both pods to mount it on the same node, and configure scheduling so configurations and the harvester are co-located. The chart does not create or modify the claim.
- A Secret named `kubeoptix-configurations-storage-key` with a `settings-key` entry containing a Base64-encoded random 32-byte key. Configure another Secret with `storage.settingsKeySecret`. Keep a secure backup of the key: changing or losing it makes stored credentials unreadable.
- For source builds, a Git authentication Secret in the same namespace as the `BuildConfig`.

The root `install.sh` creates the Secret automatically when a running pod mounts the configured PVC
at `/app/data` and no settings file exists. It preserves an existing Secret and refuses to generate a
replacement when settings already exist or the PVC cannot be inspected. For a custom configuration
directory, provision the Secret manually.

For direct Helm installation, create the encryption Secret once from an existing protected key file:

```bash
oc create secret generic kubeoptix-configurations-storage-key \
  --namespace shiftwise-ai --from-file=settings-key=/secure/path/settings-key
```

For a new installation with no existing settings, a key can instead be generated directly:

```bash
set -o pipefail
openssl rand -base64 32 | oc create secret generic kubeoptix-configurations-storage-key \
  --namespace shiftwise-ai --from-file=settings-key=/dev/stdin
```

Back up the Secret securely. Do not generate a replacement for existing encrypted settings.
The Secret is managed separately from the chart so upgrades and uninstalls do not replace or remove it.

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

The root `install.sh` can copy the Git source Secret from `github-auth` to `shiftwise-ai` before installing the chart.

## Resources and configuration

The chart creates:

- A `StatefulSet` with one replica.
- A `Service` named `configurations-api` on port `8000`.
- A `PodDisruptionBudget` with `minAvailable: 1`.
- An OpenShift `ImageStream` and `BuildConfig` that default to the public repository's `main` branch.

Use `values.yaml` or a custom values file to adjust the image, resource requests/limits, probes, storage, and source build settings. Do not put encryption keys or Git tokens in a committed values file.
The OpenShift image trigger is attached to the StatefulSet, and the default pull policy is `Always` to avoid starting an outdated image with a reused tag.

System settings, the logo, documents, and their history use the PVC. Settings credentials are encrypted with the mounted Secret. Existing database data is not migrated. Preserve the old database, its PVC, and its Secret until an operational backup and cutover are confirmed.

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

Do not commit encryption keys or Git tokens in chart values. Supply secrets through the cluster's Secret mechanism and report vulnerabilities privately to project maintainers rather than through public issues.

## License

This chart is distributed under the repository's [Apache License 2.0](../../LICENSE).
