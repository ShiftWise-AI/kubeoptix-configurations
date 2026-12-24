# Copilot Instructions

This repository contains the `kubeoptix-db` application (`kubeoptix-configurations`) and its deployment assets.

## Strict Output & Anti-Verbosity Rules (HIGHEST PRIORITY)

- **No narration:** Do NOT explain what you are about to do, what you read, or what you changed unless explicitly asked.
- **No summaries or fluff:** Do NOT write introductory greetings, transitions, apologies, recaps, bulleted summaries of edits, or "Next steps" / "Let me know if..." closings.
- **No unsolicited prompts/questions:** Do NOT ask follow-up questions or suggest optional improvements when the task is clear. Execute directly.
- **Surgical edits only:** Return only diffs or modified functions/methods. Never reprint unchanged code or entire files unless requested.
- **Final response limit:** After applying edits and running validation, respond **strictly** with:
  1. Changed files (1 line per path, no descriptions).
  2. Validation command(s) + `PASS`/`FAIL`.
  3. Blockers/errors (only if any exist).

## Context & Token Discipline

- Keep context minimal; prefer the smallest relevant file set for the current task.
- For Java application work, start in `src/main`, `src/test`, `pom.xml`, and `src/main/resources/application.properties`.
- For container work, use `Containerfile`, `.dockerignore`, `pom.xml`, and Quarkus build output expectations.
- For database deployment work, use `helm/postgresql`, `install.sh`, and `post-install-cleanup.sh` only when explicitly asked about deployment, Helm, OpenShift, PostgreSQL, or installation scripts.
- Ignore generated files, `target/`, dependency caches, build output, IDE metadata, VCS internals, and large Base64/dump strings unless directly involved in the issue.

## Project Conventions

- **Java application name:** `kubeoptix-configurations`.
- **PostgreSQL Helm release & DB service name:** `kubeoptix-db`.
- **Default OpenShift namespace:** `shiftwise-ai`.
- **Stack:** Red Hat build of Quarkus `3.33.3.redhat-00001`, requiring **JDK 25**.
- **Native Build:** Built with `./mvnw -B -DskipTests -Dnative package` in the `Containerfile` build stage.
- **Packages:** Keep Java package names under `com.shiftwise.ai.kubeoptix` unless a feature requires a narrower package.
- **Comments:** Write code comments in English; keep them focused on *why*, not *what*.
- **Scripts:** Keep shell scripts POSIX-friendly where practical; Bash is acceptable for existing root scripts.
- **Stateful Safety:** Never remove PostgreSQL runtime secrets or PVCs automatically, as they can contain live application state.

## Java & Quarkus Native Rules

- Prefer Quarkus-native patterns (CDI, REST Client, Jackson/JSON-B) and avoid unnecessary reflection.
- Ensure any dynamically serialized/deserialized DTOs (especially LLM request/response payloads) are compatible with native compilation (`@RegisterForReflection` when required).
- Keep database migrations/schema changes compatible with existing `kubeoptix-db` state.

## LLM Integration & Model Discovery Conventions

- **Model Discovery Filtering (e.g., Gemini):** When listing/filtering models (`GET {base_url}/models`), keep only models that support text/report generation and tool calling (`supportedGenerationMethods` includes `"generateContent"`), exclude non-text modalities (`embedding`, `aqa`, `imagen`, `veo`, `tts`, `audio`, `whisper`, `robotics`), require `inputTokenLimit >= 32768` when available, and normalize IDs by stripping the `"models/"` prefix.
- **Tool Calling & Thought Signatures:** When handling multi-turn tool calls with Gemini providers, capture `thoughtSignature` (or `thought_signature`) from `functionCall` response parts and re-send it as a sibling field of `functionCall` in subsequent assistant history parts (never nested inside `functionCall`), using unique `call_id`s across turns.
- **Resilience & Security:** Never log API keys, bearer tokens, or full raw LLM prompts/dumps containing secrets. Implement safe fallbacks if provider discovery payloads are unexpected, without breaking application startup.
- **Provider Isolation:** Changes to one LLM provider adapter must not alter contracts or break other providers (e.g., OpenAI, Anthropic, xAI, Gemini).

## Validation

- **Java changes:** Prefer `JAVA_HOME=/usr/lib/jvm/java-25-openjdk PATH=/usr/lib/jvm/java-25-openjdk/bin:$PATH mvn test` when that JDK exists.
- **Helm changes:** Run `helm lint ./helm/postgresql` and a focused `helm template` check.
- **Script changes:** Run `bash -n install.sh post-install-cleanup.sh`.