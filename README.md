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
| System settings | `/system-settings`, `/system-settings/status`, `/system-settings/logo`, `/system-settings/llm/providers`, `/system-settings/llm/models`, `/system-settings/llm/cursor/validate`, `/system-settings/runtime/llm` | Read/update global settings, provider metadata, model discovery, status, logo, Cursor validation, and the controlled runtime credential |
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
If the provider rejects the request, the `502` JSON response reports the provider's HTTP status
without exposing its response body or the credential. For the recognized xAI invalid-key error,
the response also indicates that the API key was rejected.

For Azure OpenAI, configure `llmBaseUrl` with the Azure resource endpoint and set `llmModel` to
the deployment name. Model discovery is unavailable because listing deployments requires Azure
control-plane authentication rather than the API key used for inference.

Cursor is represented explicitly as `llmProvider: "cursor"` and uses the supported
`cursor-sdk==1.0.37` Python SDK rather than an assumed OpenAI-compatible API. Discovery calls
`Cursor.models.list` and returns account-specific SDK model IDs. Catalog membership is not treated
as evidence that inference is available.

The existing `cursorApiKey` and `cursorModel` fields remain supported for backward compatibility and
are separate from the general `llmApiKey`/`llmModel` provider contract. For an active Cursor provider,
the runtime prefers `llmApiKey` and `llmModel`, then falls back to the legacy Cursor fields. The
stored credential resolution is: active Cursor `llmApiKey`, otherwise legacy `cursorApiKey`.
`cursorApiKey` is always masked in settings responses. Explicit masked values such as `****` are
rejected rather than replaced by a stored credential. Credentials are passed to the SDK through the
`CURSOR_API_KEY` process environment, never command-line arguments or logs.

`POST /system-settings/llm/cursor/validate` accepts `model` and an optional `credential`. It invokes
the Cursor SDK with no built-in tools and no local or cloud workspace options. A successful response
requires a completed SDK run; catalog membership alone is insufficient. `valid: true` and
`valid: false, inconclusive: true` distinguish confirmation from timeout or interrupted/unconfirmed
requests. Authentication, permission, unsupported-model, rate-limit, malformed-response, and
unavailable-SDK failures are returned as secret-safe errors. The bounded inference request can incur
Cursor charges.

The container includes Python and `cursor-sdk==1.0.37`. `KUBEOPTIX_CURSOR_SDK_EXECUTABLE`,
`KUBEOPTIX_CURSOR_SDK_HELPER`, and `KUBEOPTIX_CURSOR_TIMEOUT_SECONDS` can override the SDK runtime
and timeout for local development or deployment.
Live credential verification requires a Cursor account/API key and is intentionally not executed by
automated tests; SDK interactions are covered with deterministic mocks.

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
