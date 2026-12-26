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
The catalog is informational and does not verify account access. Any nonblank provider-specific
model ID is accepted as a manual model ID.

Provider model discovery is available at `POST /system-settings/llm/models`:

```bash
curl --fail -X POST http://localhost:8000/system-settings/llm/models \
  -H 'Content-Type: application/json' \
  -d '{"provider":"openai","credential":"secret"}'
```

The request returns a JSON array of model IDs. `credential` is optional when the matching
provider credential is already stored in system settings.
The `X-LLM-Discovery-Inconclusive` response header counts models whose compatibility could
not be confirmed. They are excluded from the array; retry discovery to check them again.
For Anthropic, individual provider 400 and 5xx validation responses are counted
as inconclusive, as are individual validation I/O failures. Responses without a confirmed function
call are also counted as inconclusive.
Verification stops starting new checks after 90 seconds; remaining models are counted as
inconclusive. In-flight checks and the initial provider catalog request have separate timeouts.
OpenAI and Gemini discovery follow catalog pagination when provided. OpenAI, Gemini and xAI discovery use model metadata rather
than per-model generation requests, excluding incompatible modalities and explicitly retired
models without verifying individual model access. Their errors include sanitized provider error
messages when available. Other provider errors report the HTTP status without the response body.

For Azure OpenAI, configure `llmBaseUrl` with the Azure resource endpoint and set `llmModel` to
the deployment name. Model discovery is unavailable because listing deployments requires Azure
control-plane authentication rather than the API key used for inference.

Cursor is represented explicitly as `llmProvider: "cursor"`, but its public model and credential
integration is not assumed to be an OpenAI-compatible API. Model discovery is unavailable and no
Cursor model ID is presented as an entitlement or account-access check; configure the model name
manually when the separate Cursor workflow is intended to consume it. The existing `cursorApiKey`
and `cursorModel` fields remain supported for backward compatibility and are distinct from the
general `llmApiKey`/`llmModel` provider contract. `cursorApiKey` is always masked in settings
responses and a blank value in create or update payloads clears it. Cursor credentials must not be
logged or copied into general settings responses.

`POST /system-settings/llm/openai/validate-models` accepts `models` (1–20 unique IDs) and optional
`credential` and `baseUrl`. It sends a minimal, potentially billable Chat Completions request per
model and returns responding model IDs in `models`, the number `checked`, and `inconclusive`. This
checks connectivity, not function calling. Provider errors and timeouts are returned as errors.
Discovery also accepts `baseUrl`. When omitted, the stored OpenAI credential and base URL are used.
The base URL defaults to `https://api.openai.com/v1`; Gemini and xAI URLs fall back to that default.

`POST /system-settings/llm/gemini/validate` accepts a `model` and an optional `credential`.
It sends one potentially billable minimal Gemini text generation request and returns `valid` and
`inconclusive`. This checks connectivity, not function-calling support. If omitted, the stored
Gemini credential is used; an explicitly empty credential is rejected.

`POST /system-settings/llm/anthropic/validate` accepts a `model` and an optional `credential`.
It sends one potentially billable Anthropic Messages tool-calling request and returns `valid`
and `inconclusive`. If omitted, the stored Anthropic credential is used; an explicitly empty
credential is rejected.

`POST /system-settings/llm/xai/validate` accepts a `model` and optional `credential` and `baseUrl`.
It sends one potentially billable minimal Chat Completions request and returns `valid` and
`inconclusive`; it does not verify function calling. The stored xAI credential and base URL are
used when omitted. Discovery also accepts `baseUrl`. The xAI base URL defaults to
`https://api.x.ai/v1` and can be configured with `kubeoptix.llm.xai.base-url`; a stored or
requested base URL takes precedence. An explicitly empty credential is rejected.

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
