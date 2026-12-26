# KubeOptix Configurations API

> **One-line elevator pitch:** A Quarkus REST API for platform settings and the document, author, customer, and report-version metadata used across KubeOptix.

[![CI](https://img.shields.io/github/actions/workflow/status/ShiftWise-AI/kubeoptix-configurations/ci-release.yml?branch=main&style=flat-square)](https://github.com/ShiftWise-AI/kubeoptix-configurations/actions)
[![Release](https://img.shields.io/github/v/release/ShiftWise-AI/kubeoptix-configurations?style=flat-square)](https://github.com/ShiftWise-AI/kubeoptix-configurations/releases)
[![License](https://img.shields.io/github/license/ShiftWise-AI/kubeoptix-configurations?style=flat-square)](LICENSE)
![Java 25](https://img.shields.io/badge/Java-25-ED8B00?style=flat-square&logo=openjdk&logoColor=white)

**Project status:** Active development.

---

## Table of Contents

- [Overview](#overview)
- [Key Features](#key-features)
- [Architecture & Ecosystem Role](#architecture--ecosystem-role)
- [Prerequisites](#prerequisites)
- [Quick Start](#quick-start)
- [Configuration](#configuration)
- [Usage & Examples](#usage--examples)
- [Development & Testing](#development--testing)
- [Contributing](#contributing)
- [Security](#security)
- [License](#license)

## Overview

KubeOptix Configurations is the platform's persistence-backed API for global system settings and report metadata. The Dashboard uses it to manage settings and report records; Reporter reads document versions, participant details, and optional branding when rendering PDFs.

The service is implemented in Java with Quarkus, Hibernate ORM with Panache, and PostgreSQL. It is intended for use alongside other KubeOptix services and can be run locally or deployed to Kubernetes/OpenShift with the provided Helm charts.

## Key Features

- Stores a single system-settings record, including locale and analysis-provider settings.
- Provides CRUD endpoints for documents, versions, authors, and customer lists.
- Avoids creating a duplicate version when both its description and Markdown content match the latest version.
- Serves OpenAPI/Swagger documentation and MicroProfile health endpoints.
- Includes separate Helm charts for the API and PostgreSQL database.

## Architecture & Ecosystem Role

The API is a backend service used by the Dashboard and Reporter. PostgreSQL stores settings and report metadata; PDF rendering itself is handled by the Reporter service.

```mermaid
flowchart LR
    Dashboard[KubeOptix Dashboard] --> API[Configurations API]
    Reporter[KubeOptix Reporter] --> API
    API --> DB[(PostgreSQL)]
    API --> Health[Health and OpenAPI endpoints]
```

### Project Structure

```text
.
├── src/main/java/com/shiftwise/ai/kubeoptix/
│   ├── documents/        # Documents, versions, authors, and customer lists
│   ├── health/           # Health checks
│   └── settings/         # Global system settings
├── src/main/resources/   # Quarkus configuration
├── src/test/java/        # Application tests
├── helm/
│   ├── configurations-api/
│   └── postgresql/
├── Containerfile
├── compose.yaml
├── mvnw
└── pom.xml
```

## Prerequisites

- JDK 25, as specified by `maven.compiler.release` in `pom.xml`.
- PostgreSQL reachable by the application.
- Podman or Docker Compose for the local database; Podman or Docker for container builds.
- Helm 3 and an authenticated cluster context for Kubernetes/OpenShift deployment.

## Quick Start

Start PostgreSQL with the repository's Compose file:

```bash
POSTGRESQL_DATABASE=kubeoptix \
POSTGRESQL_USER=kubeoptix \
POSTGRESQL_PASSWORD='<change-me>' \
POSTGRESQL_PORT=5432 \
podman compose up -d postgresql
```

Run Quarkus in development mode:

```bash
export POSTGRESQL_HOST=localhost
export POSTGRESQL_PORT=5432
export POSTGRESQL_DATABASE=kubeoptix
export POSTGRESQL_USER=kubeoptix
export POSTGRESQL_PASSWORD='<change-me>'
./mvnw quarkus:dev
```

The service listens on `http://localhost:8000`. Check readiness and open the API documentation:

```bash
curl --fail http://localhost:8000/q/health/ready
```

Swagger UI is available at `/q/swagger-ui`; the OpenAPI document is at `/q/openapi`.

## Configuration

The Quarkus configuration is in `src/main/resources/application.properties`. PostgreSQL connection settings are supplied through environment variables:

| Variable | Required | Default | Description |
| :--- | :---: | :--- | :--- |
| `POSTGRESQL_USER` | Yes | — | Database user |
| `POSTGRESQL_PASSWORD` | Yes | — | Database password; provide through a secret |
| `POSTGRESQL_DATABASE` | Yes | — | Database name |
| `POSTGRESQL_HOST` | No | `kubeoptix-db` | Database hostname |
| `POSTGRESQL_PORT` | No | `5432` | Database port |

For local development, the JDBC URL defaults the host to `localhost`; in the cluster it defaults to `kubeoptix-db`. Do not commit credentials or put them in a public values file. The Helm API chart reads the database Secret named `kubeoptix-db` by default.

> [!WARNING]
> Hibernate currently uses `update` in the default and development profiles. Review `src/main/resources/application.properties` and use a managed schema-migration strategy for production; automatic updates do not replace reviewed database migrations.

## Usage & Examples

### Health and API documentation

```bash
curl --fail http://localhost:8000/q/health
curl --fail http://localhost:8000/q/health/live
curl --fail http://localhost:8000/q/health/ready
```

### Main endpoints

| Resource | Endpoints | Purpose |
| :--- | :--- | :--- |
| System settings | `/system-settings`, `/system-settings/status`, `/system-settings/logo`, `/system-settings/llm/providers`, `/system-settings/llm/models`, `/system-settings/runtime/llm` | Read/update global settings, provider metadata, model discovery, status, logo, and the controlled runtime credential |
| Documents | `/documents`, `/documents/{documentName}` | Manage report document metadata |
| Versions | `/versions`, `/versions/{id}` | Manage Markdown report versions |
| Authors | `/authors`, `/authors/{id}` | Manage author records |
| Customer list | `/costumers-list`, `/costumers-list/{id}` | Manage customer records |

The service supports `GET`, `POST`, `PUT`, `PATCH`, and `DELETE` operations as appropriate for each resource. See Swagger UI for request schemas and complete operation details.

The `/costumers-list` path retains the spelling used by the current API implementation; clients must use that exact route.

### Read system settings

```bash
curl --fail http://localhost:8000/system-settings
```

### Application log anonymization

`anonymizeApplicationLogs` controls anonymization of application logs after collection. It defaults
to `true` for new and existing settings. `GET /system-settings` returns the saved boolean.
`PUT` and `PATCH` accept a boolean; omission or `null` preserves the saved value, or defaults to
`true` when `PUT` creates the settings. Other types are rejected. Changes apply to collections
started after the update is persisted and do not disable independent sanitization.

Update the configurations service before its consumers so existing installations receive the
database column and its protective default before consumers use the setting.

### Multi-provider LLM settings

The settings record has one active provider: `openai`, `gemini`, `anthropic`, `xai`,
`azure_openai`, or `cursor`.
The provider and model are returned as metadata; API credentials are never returned as raw values.
`llmCredential.configured` and `llmCredential.masked` describe credential state, and a separate
legacy `llmApiKey` field remains in update payloads for migration compatibility but is absent from responses.

Create or replace a credential explicitly:

```bash
curl --fail -X PATCH http://localhost:8000/system-settings \
  -H 'Content-Type: application/json' \
  -d '{"llmProvider":"openai","llmModel":"gpt-4.1","llmCredentialAction":"set","llmApiKey":"secret"}'
```

Clear or rotate credentials with `llmCredentialAction: "clear"` or `"rotate"`.
For `set` and `rotate`, `llmApiKey` is required and cannot be blank.
An unrelated PATCH or a provider/model-only update never overwrites the existing credential.

Provider catalog discovery is available at `GET /system-settings/llm/providers`.
The catalog is informational and does not verify account access. For providers with validation,
manual model IDs must pass the function-calling check before they are saved.

Provider model discovery is available at `POST /system-settings/llm/models`:

```bash
curl --fail -X POST http://localhost:8000/system-settings/llm/models \
  -H 'Content-Type: application/json' \
  -d '{"provider":"openai","credential":"secret"}'
```

The request returns a JSON array of model IDs. `credential` is optional when the matching
provider credential is already stored in system settings.
Stored credentials are reused only for the same explicitly configured provider; switching
providers or using a legacy record requires an explicitly supplied credential.
The `X-LLM-Discovery-Inconclusive` response header counts models whose compatibility could
not be confirmed or whose checks did not start before the deadline. They are excluded from
the array. `POST /system-settings/llm/models/details` accepts the same request and returns:

- `provider`, `models`: the selected provider and confirmed model IDs in catalog order.
- `checked`: attempted checks, including checks that timed out while running.
- `inconclusive`: attempted checks without a conclusive result.
- `notStarted`: catalog entries not attempted before the deadline.
- `state`: `complete`, `partial`, or `unconfirmed`; an empty catalog is never full success.
- `reason`: `deadline`, `empty_catalog`, `no_confirmation`, `inconclusive_checks`, or `null`.

The legacy header equals `inconclusive + notStarted`. Both endpoints use an end-to-end
150-second budget including catalog, pagination, queueing and in-flight verification.
OpenAI runs at most four checks concurrently; Gemini, Anthropic and xAI run one each.
At deadline, running checks are interrupted and confirmed results are retained. Catalog
timeouts return HTTP 504 rather than an empty success. No generation request is retried
automatically. Cancellation is best-effort: a provider may continue processing or charge
for a request already received.

Errors contain a safe `category` and, when available, `providerStatus`; raw provider responses
and credentials are never returned. Authentication and permission errors stop discovery.
Unknown 400/404, rate limits, temporary failures, missing tool calls, and transport failures
are not treated as proof of incompatibility. Gemini and Anthropic catalogs follow their
provider-specific pagination and deduplicate model IDs.

On JDK 25 with local in-process mocks, `LlmDiscoveryAdaptersTest` measured an immediate empty
catalog p95 of 0 ms over 20 calls and eight 80-ms checks in 643 ms serial versus 161 ms with
four workers (eight calls and eight confirmations in both runs). These measurements exclude
application startup and external providers; timings vary by machine. Deadline and cancellation
are tested using blocked mocks. Real-provider availability, latency, billing and deployment
remain external validation concerns.

Deploy compatible backend and Dashboard revisions together. The legacy endpoint remains
available for older clients; newer Dashboard versions fall back to it if the detailed endpoint
is absent. On rollback, restore the previous Helm revisions and verify the actual pod image
digests and timeout settings. Never include credentials or raw provider responses in evidence.

Azure OpenAI discovery is unavailable because listing deployments requires Azure control-plane
authentication rather than the API key used for inference. Saving a new Azure OpenAI model through
the general settings contract is also unavailable because model verification is not implemented.

Cursor is represented explicitly as `llmProvider: "cursor"`, but its public model and credential
integration is not assumed to be an OpenAI-compatible API. General model discovery and validation
are unavailable; configure the model name manually in the separate Cursor workflow. The existing `cursorApiKey`
and `cursorModel` fields remain supported for backward compatibility and are distinct from the
general `llmApiKey`/`llmModel` provider contract. `cursorApiKey` is always masked in settings
responses and a blank value in create or update payloads clears it. Cursor credentials must not be
logged or copied into general settings responses.

`POST /system-settings/llm/openai/validate-models` accepts `models` (1–20 unique IDs) and an
optional `credential`. It sends one billable Chat Completions function-call request per model and
returns confirmed model IDs in `models`, the number `checked`, and the number `inconclusive`.
Errors, timeouts, rate limits, and responses without the requested function call are inconclusive,
not proof that a model is inactive. If omitted, the stored OpenAI credential is used.

`POST /system-settings/llm/gemini/validate` accepts a `model` and an optional `credential`.
It sends one potentially billable Gemini function-calling request and returns `valid` and
`inconclusive`. If omitted, the stored Gemini credential is used; an explicitly empty
credential is rejected.

`POST /system-settings/llm/anthropic/validate` accepts a `model` and an optional `credential`.
It sends one potentially billable Anthropic Messages tool-calling request and returns `valid`
and `inconclusive`. If omitted, the stored Anthropic credential is used; an explicitly empty
credential is rejected.

`POST /system-settings/llm/xai/validate` accepts a `model` and an optional `credential`.
It sends one potentially billable xAI Responses function-calling request with storage disabled
and returns `valid` and `inconclusive`. If omitted, the stored xAI credential is used; an
explicitly empty credential is rejected.

Legacy records are detected at runtime while `llmProvider` is null:
they retain `llmApiKey` and `llmModel`, return `llmProvider: "legacy"`, and are not assumed to use
OpenAI or any other provider. Select an explicit provider and model to complete migration.

Set `KUBEOPTIX_INTERNAL_RUNTIME_TOKEN` and pass `X-KubeOptix-Internal-Token` when Analyzer
calls `GET /system-settings/runtime/llm`. This endpoint is the only runtime credential path;
do not return or log its response outside the Analyzer process.

## Development & Testing

Build the application and run the test suite:

```bash
./mvnw -B package
./mvnw -B test
```

Tests that use the database require PostgreSQL and the `POSTGRESQL_*` environment variables above. The CI workflow starts an ephemeral PostgreSQL service and runs `./mvnw -B -ntp verify -DskipITs=false`.

Build a JVM container image:

```bash
podman build -f Containerfile -t kubeoptix-configurations:local .
```

For a native image build, use GraalVM/native-image tooling available to the build environment:

```bash
./mvnw package -Dnative
```

### Deploy to OpenShift

The repository includes `helm/configurations-api` and `helm/postgresql` charts. The root installer provisions the database and application:

```bash
./install.sh
```

Review the installer help and chart values before deployment. The Git source Secret must be available to the OpenShift `BuildConfig`; do not store its token in the repository.

## Contributing

Contributions are welcome. Read the repository's [CONTRIBUTING.md](CONTRIBUTING.md) before opening a pull request.

## Security

Never commit database passwords, API keys, or Git credentials. Do not report vulnerabilities through public issues; contact project maintainers through a private channel.

## License

Distributed under the [Apache License 2.0](LICENSE).
