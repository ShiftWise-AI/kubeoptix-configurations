package com.shiftwise.ai.kubeoptix.settings;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;

import org.eclipse.microprofile.config.inject.ConfigProperty;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.ws.rs.BadRequestException;

@ApplicationScoped
public class AirApiValidationService {

    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(10);
    private static final String DEFAULT_API_URL =
            "https://air-hub-integration-733987688013.us-east4.run.app";

    @ConfigProperty(name = "kubeoptix.air.base-url", defaultValue = DEFAULT_API_URL)
    String apiBaseUrl;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    public AirApiValidationResponse validate(String credential) {
        if (credential == null || credential.isBlank()) {
            throw new BadRequestException("An AIR service token is required.");
        }

        try {
            URI endpoint = endpointForToday();
            HttpRequest request = HttpRequest.newBuilder(endpoint)
                    .timeout(REQUEST_TIMEOUT)
                    .header("Accept", "application/json")
                    .header("Authorization", "Bearer " + credential.trim())
                    .GET()
                    .build();
            HttpResponse<Void> response = httpClient.send(request, HttpResponse.BodyHandlers.discarding());
            int status = response.statusCode();

            if (status == 401) return new AirApiValidationResponse("unauthorized", null);
            if (status == 403) return new AirApiValidationResponse("forbidden", null);
            if (status < 200 || status >= 300) return new AirApiValidationResponse("upstream_error", status);
            return new AirApiValidationResponse("authenticated", null);
        } catch (IOException exception) {
            return new AirApiValidationResponse("unreachable", null);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return new AirApiValidationResponse("unreachable", null);
        }
    }

    private URI endpointForToday() {
        URI base;
        try {
            base = URI.create(apiBaseUrl.trim());
        } catch (IllegalArgumentException exception) {
            throw new IllegalStateException("AIR API base URL is invalid.", exception);
        }
        String scheme = base.getScheme();
        boolean secure = "https".equalsIgnoreCase(scheme);
        boolean localHttp = "http".equalsIgnoreCase(scheme)
                && ("localhost".equalsIgnoreCase(base.getHost())
                        || "127.0.0.1".equals(base.getHost())
                        || "::1".equals(base.getHost()));
        if ((!secure && !localHttp) || base.getHost() == null || base.getUserInfo() != null
                || base.getQuery() != null || base.getFragment() != null
                || (base.getPath() != null && !base.getPath().isEmpty() && !"/".equals(base.getPath()))) {
            throw new IllegalStateException("AIR API base URL must be an HTTPS origin.");
        }

        String date = LocalDate.now(ZoneOffset.UTC).toString();
        String query = "start_date=" + date + "&end_date=" + date + "&limit=1";
        try {
            return new URI(base.getScheme(), null, base.getHost(), base.getPort(),
                    "/api/v1/exports/enterprise-ai-usage", query, null);
        } catch (java.net.URISyntaxException exception) {
            throw new IllegalStateException("AIR API request URL is invalid.", exception);
        }
    }
}
