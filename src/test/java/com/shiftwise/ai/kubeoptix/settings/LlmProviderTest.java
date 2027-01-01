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
        assertEquals(LlmProvider.CURSOR, LlmProvider.fromValue("cursor"));
        assertEquals(LlmProvider.CURSOR, LlmProvider.fromValue("cursor_ai"));
        assertThrows(IllegalArgumentException.class, () -> LlmProvider.fromValue("unknown"));
    }

    @Test
    void azureOpenAiDoesNotAllowUnverifiedManualDeploymentNames() {
        LlmProviderCatalog catalog = LlmProviderCatalog.forProvider(LlmProvider.AZURE_OPENAI);

        assertFalse(catalog.discoveryAvailable());
        assertFalse(catalog.manualModelAllowed());
        assertTrue(catalog.examples().isEmpty());
        assertTrue(LlmProviderCatalog.all().stream()
                .anyMatch(entry -> entry.provider() == LlmProvider.AZURE_OPENAI));
    }

    @Test
    void cursorDoesNotAllowUnverifiedManualModels() {
        LlmProviderCatalog catalog = LlmProviderCatalog.forProvider(LlmProvider.CURSOR);

        assertFalse(catalog.discoveryAvailable());
        assertFalse(catalog.manualModelAllowed());
        assertTrue(catalog.examples().isEmpty());
        assertTrue(LlmProviderCatalog.all().stream()
                .anyMatch(entry -> entry.provider() == LlmProvider.CURSOR));
    }

    @Test
    void cursorSecretsRemainMaskedAndLegacyFieldsStaySeparate() {
        SystemSettings settings = new SystemSettings();
        settings.cursorApiKey = "cursor-secret";
        settings.cursorModel = "existing-cursor-model";
        settings.llmProvider = LlmProvider.CURSOR;
        settings.llmModel = "manual-cursor-model";

        SystemSettingsResponse response = SystemSettingsResponse.from(settings);

        assertEquals("****", response.cursorApiKey());
        assertEquals("existing-cursor-model", response.cursorModel());
        assertEquals(LlmProvider.CURSOR, response.llmProvider());
        assertEquals("manual-cursor-model", response.llmModel());
        assertTrue(response.llmApiKey() == null);
        assertFalse(response.toString().contains("cursor-secret"));
    }

    @Test
    void publicResponseMasksCredentialsAndPreservesLegacyProvider() {
        SystemSettings settings = new SystemSettings();
        settings.llmApiKey = "sk-secret-value";
        settings.llmModel = "legacy-model";
        settings.llmBaseUrl = "https://resource-name.openai.azure.com";

        SystemSettingsResponse response = SystemSettingsResponse.from(settings);

        assertEquals(LlmProvider.LEGACY, response.llmProvider());
        assertEquals("legacy-model", response.llmModel());
        assertTrue(response.llmCredential().configured());
        assertFalse(response.llmCredential().masked().contains("sk-secret"));
        assertTrue(response.llmApiKey() == null);
        assertEquals(settings.llmBaseUrl, response.llmBaseUrl());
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

    @Test
    void settingsRequestAcceptsCursorProviderAndSecretAction() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        SystemSettingsRequest request = mapper.readValue(
                "{\"llmProvider\":\"cursor\",\"llmModel\":\"manual-model\","
                        + "\"llmCredentialAction\":\"set\",\"llmApiKey\":\"cursor-provider-secret\"}",
                SystemSettingsRequest.class);

        assertEquals(LlmProvider.CURSOR, request.llmProvider());
        assertEquals("manual-model", request.llmModel());
        assertEquals(LlmCredentialAction.SET, request.llmCredentialAction());
        assertEquals("cursor-provider-secret", request.llmApiKey());
    }

    @Test
    void settingsRequestAcceptsAFullFormResponse() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        SystemSettingsRequest request = mapper.readValue("""
                {
                  "id":"7a0c6a7a-01b7-4da8-8c8a-d4389f693d78",
                  "language":"pt-BR",
                  "cursorApiKey":null,
                  "cursorModel":"gpt-4.1",
                  "llmApiKey":null,
                  "llmModel":"gemini-2.5-flash",
                  "llmBaseUrl":"https://generativelanguage.googleapis.com",
                  "llmProvider":"gemini",
                  "llmCredential":{"configured":true,"masked":"****"},
                  "status":"active",
                  "defaultExtractionMethod":"llm",
                  "anonymizeApplicationLogs":true,
                  "hasLogo":false,
                  "createdAt":"2026-08-22T21:30:00"
                }
                """, SystemSettingsRequest.class);

        assertEquals("pt-BR", request.language());
        assertEquals("gemini-2.5-flash", request.llmModel());
        assertEquals(LlmProvider.GEMINI, request.llmProvider());
        assertEquals(true, request.anonymizeApplicationLogs().booleanValue());
    }
}
