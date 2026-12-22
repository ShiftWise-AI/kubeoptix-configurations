# Release Notes

## Unreleased

### Added

- Added provider-aware system settings for OpenAI, Google Gemini, Anthropic, and xAI/Grok.
- Added explicit Cursor provider settings with manual model configuration and backward-compatible legacy Cursor fields.
- Added Azure OpenAI configuration, provider model discovery, and connection validation for OpenAI, Gemini, Anthropic, and xAI.
- Added Cursor SDK model discovery and an explicit, potentially billable model validation endpoint.
- Added provider catalog metadata and an explicit active provider/model contract.
- Added a controlled Analyzer runtime endpoint for retrieving the active provider credential.

### Changed

- General and public settings responses now expose credential metadata instead of raw API keys.
- Legacy `llmApiKey` and `llmModel` settings remain readable during migration and are identified as legacy until an explicit provider is selected.
- Credential updates support explicit set, rotate, and clear actions without letting unrelated PATCH operations overwrite credentials.
- Cursor SDK support requires Python and `cursor-sdk==1.0.37`; container definitions include these dependencies.
- For the active Cursor provider, the Analyzer runtime response falls back to legacy Cursor model and credential fields when the corresponding active fields are absent.

### Security

- Masked credential status replaces raw provider credentials in settings responses.
