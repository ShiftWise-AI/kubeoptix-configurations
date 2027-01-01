package com.shiftwise.ai.kubeoptix.settings;

import jakarta.ws.rs.BadRequestException;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SystemSettingsLlmModelValidationTest {
    @Test
    void onlySavesModelsWhoseFunctionCallingWasConfirmed() {
        SystemSettingsResource resource = new SystemSettingsResource();
        resource.geminiModelValidationService = new GeminiModelValidationService() {
            @Override
            public boolean validate(String model, String credential) {
                assertEquals("gemini-verified", model);
                assertEquals("account-key", credential);
                return true;
            }
        };
        assertDoesNotThrow(() -> resource.validateLlmSelection(
                request(LlmProvider.GEMINI, "gemini-verified", "account-key"), null));

        resource.geminiModelValidationService = new GeminiModelValidationService() {
            @Override
            public boolean validate(String model, String credential) {
                return false;
            }
        };
        BadRequestException incompatible = assertThrows(BadRequestException.class,
                () -> resource.validateLlmSelection(request(LlmProvider.GEMINI, "gemini-unsupported", "account-key"),
                        null));
        assertTrue(incompatible.getMessage().contains("connection test"));
    }

    @Test
    void rejectsUnavailableModelsAndProvidersWithoutACompatibilityProbe() {
        SystemSettingsResource resource = new SystemSettingsResource();
        resource.geminiModelValidationService = new GeminiModelValidationService() {
            @Override
            public boolean validate(String model, String credential) {
                throw new LlmModelDiscoveryException(502, 404, "provider model not found");
            }
        };
        BadRequestException unavailable = assertThrows(BadRequestException.class,
                () -> resource.validateLlmSelection(request(LlmProvider.GEMINI, "stale-model", "account-key"), null));
        assertTrue(unavailable.getMessage().contains("no longer available"));

        BadRequestException unsupported = assertThrows(BadRequestException.class,
                () -> resource.validateLlmSelection(request(LlmProvider.AZURE_OPENAI, "deployment", "account-key"),
                        null));
        assertTrue(unsupported.getMessage().contains("verification is unavailable"));
    }

    @Test
    void validatesExistingSelectionWhenItsCredentialChangesButNotForUnrelatedPatches() {
        SystemSettingsResource resource = new SystemSettingsResource();
        SystemSettings existing = new SystemSettings();
        existing.llmProvider = LlmProvider.GEMINI;
        existing.llmModel = "gemini-verified";
        existing.llmApiKey = "old-key";
        resource.geminiModelValidationService = new GeminiModelValidationService() {
            @Override
            public boolean validate(String model, String credential) {
                return "new-key".equals(credential);
            }
        };

        assertDoesNotThrow(() -> resource.validateLlmSelection(
                request(null, null, "new-key", LlmCredentialAction.ROTATE), existing));
        assertDoesNotThrow(() -> resource.validateLlmSelection(
                request(null, null, null, null), existing));
    }

    @Test
    void validatesXaiSelectionWithNewOrStoredBaseUrl() {
        SystemSettingsResource resource = new SystemSettingsResource();
        resource.xAiModelValidationService = new XAiModelValidationService() {
            @Override
            public boolean validate(String model, String credential, String baseUrl) {
                assertEquals("grok-fast", model);
                assertEquals("account-key", credential);
                assertEquals("https://proxy.example/v1", baseUrl);
                return true;
            }
        };
        SystemSettings settings = new SystemSettings();
        settings.llmProvider = LlmProvider.XAI;
        settings.llmModel = "grok-fast";
        settings.llmApiKey = "account-key";
        settings.llmBaseUrl = "https://proxy.example/v1";
        assertDoesNotThrow(() -> resource.validateLlmSelection(
                request(LlmProvider.XAI, "grok-fast", "account-key"), settings));
        SystemSettingsRequest update = new SystemSettingsRequest(null, null, null, "account-key",
                "grok-fast", "https://proxy.example/v1", LlmProvider.XAI, null, null, null, null);
        assertDoesNotThrow(() -> resource.validateLlmSelection(update, null));
    }

    @Test
    void validatesOpenAiSelectionWithNewOrStoredBaseUrl() {
        SystemSettingsResource resource = new SystemSettingsResource();
        resource.openAiModelsValidationService = new OpenAiModelsValidationService() {
            @Override
            public OpenAiModelsValidationResponse validate(List<String> models, String credential, String baseUrl) {
                assertEquals(List.of("gpt-5"), models);
                assertEquals("account-key", credential);
                assertEquals("https://proxy.example/v1", baseUrl);
                return new OpenAiModelsValidationResponse(models, 1, 0);
            }
        };
        SystemSettings settings = new SystemSettings();
        settings.llmProvider = LlmProvider.OPENAI;
        settings.llmModel = "gpt-5";
        settings.llmApiKey = "account-key";
        settings.llmBaseUrl = "https://proxy.example/v1";
        assertDoesNotThrow(() -> resource.validateLlmSelection(
                request(LlmProvider.OPENAI, "gpt-5", "account-key"), settings));
        SystemSettingsRequest update = new SystemSettingsRequest(null, null, null, "account-key",
                "gpt-5", "https://proxy.example/v1", LlmProvider.OPENAI, null, null, null, null);
        assertDoesNotThrow(() -> resource.validateLlmSelection(update, null));
    }

    private static SystemSettingsRequest request(LlmProvider provider, String model, String credential) {
        return request(provider, model, credential, null);
    }

    private static SystemSettingsRequest request(
            LlmProvider provider, String model, String credential, LlmCredentialAction action) {
        return new SystemSettingsRequest(null, null, null, credential, model, null, provider, action, null, null, null);
    }
}
