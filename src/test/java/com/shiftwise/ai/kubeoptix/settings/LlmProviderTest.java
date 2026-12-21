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
        assertThrows(IllegalArgumentException.class, () -> LlmProvider.fromValue("unknown"));
    }

    @Test
    void publicResponseMasksCredentialsAndPreservesLegacyProvider() {
        SystemSettings settings = new SystemSettings();
        settings.llmApiKey = "sk-secret-value";
        settings.llmModel = "legacy-model";

        SystemSettingsResponse response = SystemSettingsResponse.from(settings);

        assertEquals(LlmProvider.LEGACY, response.llmProvider());
        assertEquals("legacy-model", response.llmModel());
        assertTrue(response.llmCredential().configured());
        assertFalse(response.llmCredential().masked().contains("sk-secret"));
        assertTrue(response.llmApiKey() == null);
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
}
