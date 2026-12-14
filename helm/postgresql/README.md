# KubeOptix PostgreSQL Helm Chart

> **Elevator pitch:** Deploy the single PostgreSQL instance used by KubeOptix Configurations.

This chart is part of the [`kubeoptix-configurations`](../../README.md) service deployment. It provisions the database workload and persistent storage; configure the API chart to use the same credentials.

## Table of Contents

- [Overview](#overview)
- [Prerequisites](#prerequisites)
- [Quick Start](#quick-start)
- [Configuration](#configuration)
- [Persistent storage](#persistent-storage)
- [Secret handling](#secret-handling)
- [Development and cleanup](#development-and-cleanup)
- [Contributing](#contributing)
- [Security](#security)
- [License](#license)

## Overview

The chart installs one PostgreSQL instance using `registry.redhat.io/rhel9/postgresql-18:9.8-1787043471`. It creates a `StatefulSet`, internal Service, Secret (unless an existing Secret is selected), and a `20Gi` persistent volume claim.

## Prerequisites

- Helm 3 and a Kubernetes/OpenShift cluster with dynamic persistent volume provisioning.
- Permission to create workloads, Secrets, Services, and PVCs in the target namespace.
- A secure PostgreSQL password, or an existing Secret with the required keys.

## Quick Start

Render the chart before installation:

```bash
helm template kubeoptix-db ./helm/postgresql
```

Install with a password supplied interactively through an environment variable or an approved secret manager:

```bash
POSTGRESQL_PASSWORD='<change-me>' ./install.sh
```

Alternatively, install the chart directly:

```bash
helm upgrade --install kubeoptix-db ./helm/postgresql \
  --namespace shiftwise-ai \
  --create-namespace \
  --set postgresql.password='<change-me>'
```

Prefer an existing Secret for production deployments. Do not commit credentials to a values file or shell history.

## Configuration

The chart values allow changing the release and namespace, PostgreSQL image and credentials, storage size/class, and resource requests/limits.

When `POSTGRESQL_PASSWORD` is not provided, the script reuses the password from the existing PostgreSQL secret. If the secret does not exist yet, the script generates a random password for the first installation.

The script defaults to release `kubeoptix-db`, namespace `shiftwise-ai`, chart path `./helm/postgresql`, and cleanup enabled. Override these using `RELEASE_NAME`, `NAMESPACE`, `CHART_PATH`, `POSTGRESQL_SECRET_NAME`, and `RUN_POST_INSTALL_CLEANUP`.

## Persistent storage

The chart creates a `20Gi` PVC through the `StatefulSet` `volumeClaimTemplates`. If `persistence.storageClassName` is unset, the cluster's default StorageClass is used. Set a class explicitly when the cluster does not have a suitable default:

```bash
helm upgrade --install kubeoptix-db ./helm/postgresql \
  --namespace shiftwise-ai \
  --create-namespace \
  --set postgresql.password='<change-me>' \
  --set persistence.storageClassName='<storage-class-name>'
```

## Secret handling

An existing Secret must contain these keys by default:

- `POSTGRESQL_USER`
- `POSTGRESQL_PASSWORD`
- `POSTGRESQL_DATABASE`

```bash
helm upgrade --install kubeoptix-db ./helm/postgresql \
  --namespace shiftwise-ai \
  --create-namespace \
  --set postgresql.existingSecret=kubeoptix-db
```

## Development and cleanup

The post-install cleanup script removes only temporary `Secret` and `ConfigMap` resources labeled with:

```text
kubeoptix.io/post-install-cleanup=true
```

It also removes Helm release metadata `Secret` or `ConfigMap` resources matching this release prefix:

```text
sh.helm.release.v1.kubeoptix-db*
```

Run it manually when needed:

```bash
./post-install-cleanup.sh shiftwise-ai kubeoptix-db
```

The PostgreSQL runtime secret `kubeoptix-db` is not removed because it is used by the `StatefulSet`.

## Contributing

Follow the parent repository's [contribution guide](../../CONTRIBUTING.md) and validate chart changes with `helm lint` and `helm template`.

## Security

Do not commit or expose PostgreSQL passwords. Use an existing Secret or a secure deployment-time value and restrict access to database PVCs.

## License

This chart is distributed under the repository's [Apache License 2.0](../../LICENSE).
