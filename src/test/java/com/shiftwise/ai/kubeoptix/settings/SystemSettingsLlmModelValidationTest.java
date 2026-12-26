package com.shiftwise.ai.kubeoptix.settings;

import jakarta.ws.rs.BadRequestException;
import org.junit.jupiter.api.Test;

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
        assertTrue(incompatible.getMessage().contains("function-calling support"));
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
        assertTrue(unavailable.getMessage().contains("could not be verified"));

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
    void neverReusesStoredCredentialsAcrossProvidersOrForLegacySettings() {
        SystemSettings existing = new SystemSettings();
        existing.llmProvider = LlmProvider.OPENAI;
        existing.llmModel = "gpt";
        existing.llmApiKey = "old-key";
        assertEquals("old-key", SystemSettingsResource.storedCredentialForProvider(existing, LlmProvider.OPENAI));
        assertEquals(null, SystemSettingsResource.storedCredentialForProvider(existing, LlmProvider.GEMINI));
        assertThrows(BadRequestException.class, () -> new SystemSettingsResource().validateLlmSelection(
                request(LlmProvider.GEMINI, "gemini-model", null), existing));
        existing.llmProvider = null;
        assertEquals(null, SystemSettingsResource.storedCredentialForProvider(existing, LlmProvider.OPENAI));
    }

    private static SystemSettingsRequest request(LlmProvider provider, String model, String credential) {
        return request(provider, model, credential, null);
    }

    private static SystemSettingsRequest request(
            LlmProvider provider, String model, String credential, LlmCredentialAction action) {
        return new SystemSettingsRequest(null, null, null, credential, model, null, provider, action, null, null, null);
    }
}
