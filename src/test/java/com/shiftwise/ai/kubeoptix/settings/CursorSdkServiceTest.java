package com.shiftwise.ai.kubeoptix.settings;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CursorSdkServiceTest {

    @Test
    void mocksDiscoveryValidationAndSecretSafeFailures() {
        CursorSdkService service = new CursorSdkService();
        service.objectMapper = new ObjectMapper();

        CursorSdkService discovery = new StubCursorSdkService("{\"models\":[{\"id\":\"composer-1\"},{\"id\":\"gpt-5\"}]}");
        discovery.objectMapper = service.objectMapper;
        assertEquals(List.of("composer-1", "gpt-5"), discovery.discoverModels("private-key"));

        CursorSdkService valid = new StubCursorSdkService("{\"valid\":true,\"inconclusive\":false}");
        valid.objectMapper = service.objectMapper;
        CursorModelValidationResponse response = valid.validateModel("composer-1", "private-key");
        assertTrue(response.valid());
        assertFalse(response.inconclusive());

        CursorSdkService inconclusive = new StubCursorSdkService("{\"valid\":false,\"inconclusive\":true}");
        inconclusive.objectMapper = service.objectMapper;
        response = inconclusive.validateModel("composer-1", "private-key");
        assertFalse(response.valid());
        assertTrue(response.inconclusive());

        CursorSdkService timeout = new StubCursorSdkService(null, "timeout");
        timeout.objectMapper = service.objectMapper;
        response = timeout.validateModel("composer-1", "private-key");
        assertFalse(response.valid());
        assertTrue(response.inconclusive());

        CursorSdkService auth = new StubCursorSdkService(null, "auth");
        auth.objectMapper = service.objectMapper;
        LlmModelDiscoveryException exception = assertThrows(LlmModelDiscoveryException.class,
                () -> auth.discoverModels("private-key"));
        assertTrue(exception.getMessage().contains("authentication"));
        assertFalse(exception.getMessage().contains("private-key"));
    }

    private static final class StubCursorSdkService extends CursorSdkService {
        private final String output;
        private final String errorCode;

        private StubCursorSdkService(String output) {
            this(output, null);
        }

        private StubCursorSdkService(String output, String errorCode) {
            this.output = output;
            this.errorCode = errorCode;
        }

        @Override
        CursorSdkResult execute(String operation, String model, String credential) {
            return new CursorSdkResult(output, errorCode);
        }
    }
}
