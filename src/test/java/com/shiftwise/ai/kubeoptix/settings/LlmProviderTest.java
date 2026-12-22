package com.shiftwise.ai.kubeoptix.settings;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LlmProviderTest {

    @Test
    void aliasesNormalizeProviderNames() {
        assertEquals(LlmProvider.GEMINI, LlmProvider.fromValue("google"));
        assertEquals(LlmProvider.XAI, LlmProvider.fromValue("grok"));
        assertEquals(LlmProvider.AZURE_OPENAI, LlmProvider.fromValue("azure"));
        assertThrows(IllegalArgumentException.class, () -> LlmProvider.fromValue("unknown"));
    }

    @Test
    void azureOpenAiAllowsManualDeploymentNamesWithoutCatalogDiscovery() {
        LlmProviderCatalog catalog = LlmProviderCatalog.forProvider(LlmProvider.AZURE_OPENAI);

        assertFalse(catalog.discoveryAvailable());
        assertTrue(catalog.manualModelAllowed());
        assertTrue(catalog.examples().isEmpty());
        assertTrue(LlmProviderCatalog.all().stream()
                .anyMatch(entry -> entry.provider() == LlmProvider.AZURE_OPENAI));
    }

    @Test
    void publicResponseMasksCredentialsAndPreservesLegacyProvider() {
        SystemSettings settings = new SystemSettings();
        settings.llmApiKey = "sk-secret-value";
        settings.airApiKey = "air-service-secret";
        settings.llmModel = "legacy-model";
        settings.llmBaseUrl = "https://resource-name.openai.azure.com";

        SystemSettingsResponse response = SystemSettingsResponse.from(settings);

        assertEquals(LlmProvider.LEGACY, response.llmProvider());
        assertEquals("legacy-model", response.llmModel());
        assertTrue(response.llmCredential().configured());
        assertFalse(response.llmCredential().masked().contains("sk-secret"));
        assertTrue(response.llmApiKey() == null);
        assertTrue(response.airApiCredential().configured());
        assertEquals("********", response.airApiCredential().masked());
        assertFalse(response.airApiCredential().masked().contains("air-service-secret"));
        assertEquals(settings.llmBaseUrl, response.llmBaseUrl());
    }

    @Test
    void airCredentialStatusDoesNotExposeAnyTokenCharacters() {
        assertEquals(new AirApiCredentialStatus(false, null), AirApiCredentialStatus.from(null));
        assertEquals(new AirApiCredentialStatus(true, "********"),
                AirApiCredentialStatus.from("air-service-secret"));
    }

    @Test
    void runtimeSettingsIncludeProviderBaseUrl() {
        SystemSettings settings = new SystemSettings();
        settings.llmProvider = LlmProvider.AZURE_OPENAI;
        settings.llmModel = "deployment-name";
        settings.llmBaseUrl = "https://resource-name.openai.azure.com";
        settings.llmApiKey = "test-key";

        SystemSettingsRuntimeResponse response = SystemSettingsRuntimeResponse.from(settings);

        assertEquals(LlmProvider.AZURE_OPENAI, response.provider());
        assertEquals("deployment-name", response.model());
        assertEquals(settings.llmBaseUrl, response.baseUrl());
        assertEquals("test-key", response.apiKey());
    }

    @Test
    void credentialStatusHandlesClearAndReplacement() {
        assertFalse(LlmCredentialStatus.from(null).configured());
        assertFalse(LlmCredentialStatus.from("  ").configured());
        assertTrue(LlmCredentialStatus.from("replacement-key").configured());
    }

    @Test
    void discoveryRequestAcceptsProviderAliases() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        LlmModelDiscoveryRequest request = mapper.readValue(
                "{\"llmProvider\":\"gemini\",\"llmApiKey\":\"test-key\"}",
                LlmModelDiscoveryRequest.class);

        assertEquals(LlmProvider.GEMINI, request.provider());
        assertEquals("test-key", request.credential());
    }

    @Test
    void settingsRequestAcceptsAzureOpenAiEndpoint() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        SystemSettingsRequest request = mapper.readValue(
                "{\"llmProvider\":\"azure_openai\",\"llmModel\":\"deployment-name\","
                        + "\"llmBaseUrl\":\"https://resource-name.openai.azure.com\"}",
                SystemSettingsRequest.class);

        assertEquals(LlmProvider.AZURE_OPENAI, request.llmProvider());
        assertEquals("deployment-name", request.llmModel());
        assertEquals("https://resource-name.openai.azure.com", request.llmBaseUrl());
    }
}
