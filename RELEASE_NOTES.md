# Release Notes

## Unreleased

### Added

- Added file-backed settings, documents, drafts, and version history on the shared harvester PVC, with atomic writes and storage readiness checks.
- Added checksum validation for existing report and package manifests, and explicit namespace validation against harvester collection manifests.
- Added document identities, mutable drafts, immutable published versions, metadata snapshots, and checksummed component manifests.
- Added transactional, idempotent document publication and full-version restoration, plus legacy document migration endpoints.
- Added provider-aware system settings for OpenAI, Google Gemini, Anthropic, and xAI/Grok.
- Added explicit Cursor provider settings with manual model configuration and backward-compatible legacy Cursor fields.
- Added Azure OpenAI configuration, provider model discovery, and connection validation for OpenAI, Gemini, Anthropic, and xAI.
- Added provider catalog metadata and an explicit active provider/model contract.
- Added a controlled Analyzer runtime endpoint for retrieving the active provider credential.

### Changed

- Removed PostgreSQL, Hibernate, and JDBC from the runtime, CI, and installation assets. Existing database data is not migrated; retain the database and PVC until backup and cutover are confirmed.
- The installer provisions the settings encryption Secret for an empty configuration directory and preserves existing Secrets; direct Helm installations require the Secret to be provisioned separately.
- The configurations chart mounts the existing `harvester-app-data` claim at `/app/data` and uses an OpenShift image trigger and an always-pull default to avoid stale images.
- General and public settings responses now expose credential metadata instead of raw API keys.
- Legacy `llmApiKey` and `llmModel` settings remain readable during migration and are identified as legacy until an explicit provider is selected.
- Credential updates support explicit set, rotate, and clear actions without letting unrelated PATCH operations overwrite credentials.
- Anthropic discovery uses the paginated model catalog without per-model probes. Connection checks use bounded tool-calling requests, with shared concurrency limits and explicit provider error handling.
- OpenAI discovery follows catalog pagination and filters incompatible or retired models without per-model probes. Connection checks use bounded Chat Completions requests, with model-specific token parameters and a retry when `max_completion_tokens` is required.
- OpenAI base URLs are normalized, with a safe default for empty URLs or URLs belonging to Gemini or xAI. Provider errors include sanitized messages without exposing credentials.
- Gemini discovery now uses its paginated model catalog and metadata filters instead of a validation request for every listed model; connection checks use a bounded minimal generation request.
- xAI discovery now uses catalog metadata without per-model probes, retaining active text models while excluding retired and non-text models. Connection checks use a minimal Chat Completions request with bounded timeouts.
- xAI base URLs are normalized, with a safe default for empty URLs or URLs belonging to OpenAI or Gemini.
- System settings saves accept full form payloads that include read-only response fields and retain the configured LLM base URL when it is omitted.
- Saving a changed LLM model/provider/credential now requires a successful compatibility probe. Azure OpenAI and Cursor manual model selection is disabled until those providers can be verified.
- The installer now checks the BuildConfig output ImageStreamTag when detecting a new image and triggers a workload rollout when the built image changes.

### Security

- Updated Eclipse Parsson to address CVE-2026-9563.
- Provider credentials stored in settings are encrypted using a separately mounted key; back up the Secret to retain access after redeployment.
- Masked credential status replaces raw provider credentials in settings responses.
- xAI provider errors include sanitized messages without exposing API credentials.
- Anthropic provider errors omit credentials and private response data.
