package com.shiftwise.ai.kubeoptix.settings;

import com.fasterxml.jackson.databind.JsonNode;
import org.eclipse.microprofile.openapi.annotations.Operation;
import org.eclipse.microprofile.openapi.annotations.enums.SchemaType;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.ExampleObject;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.parameters.RequestBody;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;
import org.eclipse.microprofile.openapi.annotations.tags.Tag;
import org.jboss.logging.Logger;

import jakarta.transaction.Transactional;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.PATCH;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.net.URI;
import java.util.List;
import java.util.Map;

import org.eclipse.microprofile.config.inject.ConfigProperty;
import jakarta.inject.Inject;

@Path("/system-settings")
@Consumes(MediaType.APPLICATION_JSON)
@Produces(MediaType.APPLICATION_JSON)
@Tag(name = "System Settings", description = "Manage the single system settings record.")
public class SystemSettingsResource {

    private static final Logger LOG = Logger.getLogger(SystemSettingsResource.class);

    @Inject
    @ConfigProperty(name = "kubeoptix.internal.runtime-token", defaultValue = "disabled")
    String runtimeToken;

    @Inject
    LlmModelDiscoveryService llmModelDiscoveryService;

    @Inject
    OpenAiModelsValidationService openAiModelsValidationService;

    @Inject
    GeminiModelValidationService geminiModelValidationService;

    @Inject
    AnthropicModelValidationService anthropicModelValidationService;

    @Inject
    XAiModelValidationService xAiModelValidationService;

    @PUT
    @Transactional
        @Operation(summary = "Create or update system settings", description = "Creates the only system settings record when it does not exist, or updates the existing record.")
        @RequestBody(required = true, content = @Content(mediaType = MediaType.APPLICATION_JSON, schema = @Schema(implementation = SystemSettingsRequest.class), examples = @ExampleObject(name = "Settings payload", value = """
                        {
                            "language": "pt",
                            "cursorApiKey": "cursor-api-key",
                            "cursorModel": "gpt-4.1",
                            "llmApiKey": "llm-api-key",
                            "llmModel": "llama-3.3-70b",
                            "llmBaseUrl": "https://resource-name.openai.azure.com",
                            "llmProvider": "azure_openai",
                            "status": "active",
                            "defaultExtractionMethod": "llm"
                        }
                        """)))
        @APIResponse(responseCode = "200", description = "System settings saved or updated.", content = @Content(mediaType = MediaType.APPLICATION_JSON, schema = @Schema(implementation = SystemSettingsResponse.class)))
    public SystemSettingsResponse saveOrUpdate(SystemSettingsRequest request) {
        validateAnonymizeApplicationLogs(request);
        SystemSettings settings = findSettings();
        validateLlmSelection(request, settings);
        if (settings == null) {
            settings = new SystemSettings();
            apply(request, settings);
            settings.persist();
            return SystemSettingsResponse.from(settings);
        }

        apply(request, settings);
        return SystemSettingsResponse.from(settings);
    }

    @PATCH
    @Transactional
    @Operation(summary = "Update system settings", description = "Updates the existing system settings record. Only the provided fields are changed.")
    @RequestBody(required = true, content = @Content(mediaType = MediaType.APPLICATION_JSON, schema = @Schema(implementation = SystemSettingsRequest.class), examples = @ExampleObject(name = "Partial settings payload", value = """
                    {
                        "llmModel": "llama-3.3-70b",
                        "status": "inactive"
                    }
                    """)))
    @APIResponse(responseCode = "200", description = "System settings updated.", content = @Content(mediaType = MediaType.APPLICATION_JSON, schema = @Schema(implementation = SystemSettingsResponse.class)))
    @APIResponse(responseCode = "404", description = "System settings were not configured yet.")
    public SystemSettingsResponse update(SystemSettingsRequest request) {
        validateAnonymizeApplicationLogs(request);
        SystemSettings settings = requiredSettings();
        validateLlmSelection(request, settings);
        merge(request, settings);
        return SystemSettingsResponse.from(settings);
    }

    @GET
    @Path("/status")
    @Operation(summary = "Get system settings status", description = "Returns the status field from the single system settings record.")
    @APIResponse(responseCode = "200", description = "Current settings status.", content = @Content(mediaType = MediaType.APPLICATION_JSON, schema = @Schema(implementation = SystemSettingsStatusResponse.class)))
    @APIResponse(responseCode = "404", description = "System settings were not configured yet.")
    public SystemSettingsStatusResponse status() {
        return new SystemSettingsStatusResponse(requiredSettings().status);
    }

    @GET
    @Operation(summary = "Get system settings", description = "Returns all fields from the single system settings record.")
    @APIResponse(responseCode = "200", description = "Current system settings.", content = @Content(mediaType = MediaType.APPLICATION_JSON, schema = @Schema(implementation = SystemSettingsResponse.class)))
    @APIResponse(responseCode = "404", description = "System settings were not configured yet.")
    public SystemSettingsResponse findAllFields() {
        return SystemSettingsResponse.from(requiredSettings());
    }

    @PUT
    @Path("/logo")
    @Transactional
    @Consumes({ "image/png", "image/jpeg", "image/gif", "image/svg+xml", MediaType.APPLICATION_OCTET_STREAM })
    @Operation(summary = "Upload the system logo", description = "Stores the raw image bytes sent in the request body as the system logo.")
    @RequestBody(required = true, description = "Raw image bytes.", content = @Content(mediaType = MediaType.APPLICATION_OCTET_STREAM, schema = @Schema(type = SchemaType.STRING, format = "binary")))
    @APIResponse(responseCode = "200", description = "Logo stored.", content = @Content(mediaType = MediaType.APPLICATION_JSON, schema = @Schema(implementation = SystemSettingsResponse.class)))
    @APIResponse(responseCode = "400", description = "Empty request body.")
    @APIResponse(responseCode = "404", description = "System settings were not configured yet.")
    public SystemSettingsResponse uploadLogo(byte[] logo) {
        if (logo == null || logo.length == 0) {
            throw new BadRequestException("Logo content must not be empty");
        }
        SystemSettings settings = requiredSettings();
        settings.logo = logo;
        return SystemSettingsResponse.from(settings);
    }

    @GET
    @Path("/logo")
    @Produces({ "image/png", "image/jpeg", "image/gif", "image/svg+xml", MediaType.APPLICATION_OCTET_STREAM })
    @Operation(summary = "Download the system logo", description = "Returns the stored logo image bytes.")
    @APIResponse(responseCode = "200", description = "Logo image.", content = @Content(mediaType = MediaType.APPLICATION_OCTET_STREAM, schema = @Schema(type = SchemaType.STRING, format = "binary")))
    @APIResponse(responseCode = "404", description = "System settings or logo were not configured yet.")
    public Response downloadLogo() {
        SystemSettings settings = requiredSettings();
        if (settings.logo == null || settings.logo.length == 0) {
            throw new NotFoundException("System logo was not uploaded yet");
        }
        return Response.ok(settings.logo, detectImageMediaType(settings.logo))
                .header("Content-Disposition", "attachment; filename=\"logo\"")
                .build();
    }

    @DELETE
    @Path("/logo")
    @Transactional
    @Operation(summary = "Remove the system logo", description = "Clears the stored logo image bytes.")
    @APIResponse(responseCode = "204", description = "Logo removed.")
    @APIResponse(responseCode = "404", description = "System settings were not configured yet.")
    public Response deleteLogo() {
        requiredSettings().logo = null;
        return Response.noContent().build();
    }

    @GET
    @Path("/llm/providers")
    @Operation(summary = "List supported LLM provider contracts",
            description = "Lists providers and manual model-ID support. Catalog entries do not prove account access.")
    public List<LlmProviderCatalog> providers() {
        return LlmProviderCatalog.all();
    }

    @GET
    @Path("/llm/providers/{provider}")
    @Operation(summary = "Get one LLM provider contract")
    @APIResponse(responseCode = "400", description = "Unknown provider.")
    public LlmProviderCatalog provider(@jakarta.ws.rs.PathParam("provider") String provider) {
        try {
            return LlmProviderCatalog.forProvider(LlmProvider.fromValue(provider));
        } catch (IllegalArgumentException exception) {
            throw new BadRequestException(exception.getMessage());
        }
    }

    @POST
    @Path("/llm/models")
    @Operation(summary = "Discover available LLM models",
            description = "Returns models reported by the selected provider that are verified against the account with a function-calling request. "
                    + "Verification requests may incur provider charges. Uses the supplied credential or stored credential. "
                    + "X-LLM-Discovery-Inconclusive counts checks that could not confirm compatibility and models not started "
                    + "within the verification budget. An empty array does not establish that discovery was complete.")
    @RequestBody(required = true, content = @Content(mediaType = MediaType.APPLICATION_JSON,
            schema = @Schema(implementation = LlmModelDiscoveryRequest.class)))
    @APIResponse(responseCode = "200", description = "Available model IDs.", content = @Content(mediaType = MediaType.APPLICATION_JSON,
            schema = @Schema(type = SchemaType.ARRAY, implementation = String.class)))
    @APIResponse(responseCode = "400", description = "Invalid provider or missing credential.")
    @APIResponse(responseCode = "502", description = "The provider discovery request failed.")
    @APIResponse(responseCode = "504", description = "The provider catalog exceeded the discovery deadline.")
    public Response discoverLlmModels(LlmModelDiscoveryRequest request) {
        return discoverLlmModels(request, false);
    }

    @POST
    @Path("/llm/models/details")
    @Operation(summary = "Discover available LLM models with details",
            description = "Returns confirmed models and separate counts for attempted, inconclusive and not-started "
                    + "checks. State is complete, partial or unconfirmed; reason is deadline, empty_catalog, "
                    + "no_confirmation, inconclusive_checks or null. Verification may incur provider charges.")
    @RequestBody(required = true, content = @Content(mediaType = MediaType.APPLICATION_JSON,
            schema = @Schema(implementation = LlmModelDiscoveryRequest.class)))
    @APIResponse(responseCode = "200", description = "Detailed discovery result.",
            content = @Content(mediaType = MediaType.APPLICATION_JSON,
                    schema = @Schema(implementation = LlmModelDiscoveryDetailsResponse.class)))
    @APIResponse(responseCode = "400", description = "Invalid provider or missing credential.")
    @APIResponse(responseCode = "502", description = "The provider discovery request failed.")
    @APIResponse(responseCode = "504", description = "The provider catalog exceeded the discovery deadline.")
    public Response discoverLlmModelsWithDetails(LlmModelDiscoveryRequest request) {
        return discoverLlmModels(request, true);
    }

    private Response discoverLlmModels(LlmModelDiscoveryRequest request, boolean detailed) {
        if (request == null || request.provider() == null) {
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity(Map.of("error", "provider must be provided")).build();
        }

        String credential = request.credential();
        if (credential == null || credential.isBlank()) {
            SystemSettings settings = findSettings();
            credential = storedCredentialForProvider(settings, request.provider());
        }

        try {
            LlmModelDiscoveryService.DiscoveryResult result =
                    llmModelDiscoveryService.discover(request.provider(), credential);
            Object entity = detailed ? LlmModelDiscoveryDetailsResponse.from(request.provider(), result)
                    : result.models();
            return Response.ok(entity)
                    .header("X-LLM-Discovery-Inconclusive", result.inconclusive())
                    .build();
        } catch (LlmModelDiscoveryException exception) {
            if (exception.providerStatusCode() == 0) {
                LOG.warnf("Model discovery failed for provider %s: HTTP %d, no provider status",
                        request.provider().value(), exception.statusCode());
            } else {
                LOG.warnf("Model discovery failed for provider %s: HTTP %d, provider HTTP %d",
                        request.provider().value(), exception.statusCode(), exception.providerStatusCode());
            }
            return llmError(exception);
        }
    }

    private Response llmError(LlmModelDiscoveryException exception) {
        Map<String, Object> error = new java.util.LinkedHashMap<>();
        error.put("error", exception.getMessage());
        error.put("category", exception.category());
        if (exception.providerStatusCode() != 0) {
            error.put("providerStatus", exception.providerStatusCode());
        }

        return Response.status(exception.statusCode()).entity(error).build();
    }

    static String storedCredentialForProvider(SystemSettings settings, LlmProvider provider) {
        return settings != null && settings.llmProvider != null && settings.llmProvider == provider
                ? settings.llmApiKey : null;
    }

    @POST
    @Path("/llm/openai/validate-models")
    @Operation(summary = "Validate OpenAI models",
            description = "Tests up to 20 model IDs using billable Chat Completions requests with function calling.")
    @APIResponse(responseCode = "200", description = "Confirmed models and the number of inconclusive checks.")
    @APIResponse(responseCode = "400", description = "Invalid model IDs or missing credential.")
    public Response validateOpenAiModels(OpenAiModelsValidationRequest request) {
        if (request == null) {
            return Response.status(Response.Status.BAD_REQUEST).entity(Map.of("error", "A request is required.")).build();
        }
        String credential = request.credential();
        if (credential == null) {
            SystemSettings settings = findSettings();
            if (settings != null && settings.llmProvider == LlmProvider.OPENAI) {
                credential = settings.llmApiKey;
            }
        }
        try {
            return Response.ok(openAiModelsValidationService.validate(request.models(), credential)).build();
        } catch (LlmModelDiscoveryException exception) {
            return llmError(exception);
        }
    }

    @POST
    @Path("/llm/gemini/validate")
    @Operation(summary = "Validate a Gemini model",
            description = "Tests one model with a potentially billable generateContent function-calling request.")
    @APIResponse(responseCode = "200", description = "Whether the function call was confirmed or inconclusive.")
    @APIResponse(responseCode = "400", description = "Invalid model ID or missing credential.")
    public Response validateGeminiModel(GeminiModelValidationRequest request) {
        if (request == null) {
            return Response.status(Response.Status.BAD_REQUEST).entity(Map.of("error", "A request is required.")).build();
        }
        String credential = request.credential();
        if (credential == null) {
            SystemSettings settings = findSettings();
            if (settings != null && settings.llmProvider == LlmProvider.GEMINI) {
                credential = settings.llmApiKey;
            }
        }
        try {
            boolean valid = geminiModelValidationService.validate(request.model(), credential);
            return Response.ok(Map.of("valid", valid, "inconclusive", !valid)).build();
        } catch (LlmModelDiscoveryException exception) {
            return llmError(exception);
        }
    }

    @POST
    @Path("/llm/anthropic/validate")
    @Operation(summary = "Validate an Anthropic model",
            description = "Tests one model with a potentially billable Messages tool-calling request.")
    @APIResponse(responseCode = "200", description = "Whether the tool call was confirmed or inconclusive.")
    @APIResponse(responseCode = "400", description = "Invalid model ID or missing credential.")
    public Response validateAnthropicModel(AnthropicModelValidationRequest request) {
        if (request == null) {
            return Response.status(Response.Status.BAD_REQUEST).entity(Map.of("error", "A request is required.")).build();
        }
        String credential = request.credential();
        if (credential == null) {
            SystemSettings settings = findSettings();
            if (settings != null && settings.llmProvider == LlmProvider.ANTHROPIC) {
                credential = settings.llmApiKey;
            }
        }
        try {
            boolean valid = anthropicModelValidationService.validate(request.model(), credential);
            return Response.ok(Map.of("valid", valid, "inconclusive", !valid)).build();
        } catch (LlmModelDiscoveryException exception) {
            return llmError(exception);
        }
    }

    @POST
    @Path("/llm/xai/validate")
    @Operation(summary = "Validate an xAI model",
            description = "Tests one model with a potentially billable Responses function-calling request.")
    @APIResponse(responseCode = "200", description = "Whether the function call was confirmed or inconclusive.")
    @APIResponse(responseCode = "400", description = "Invalid model ID or missing credential.")
    public Response validateXAiModel(XAiModelValidationRequest request) {
        if (request == null) {
            return Response.status(Response.Status.BAD_REQUEST).entity(Map.of("error", "A request is required.")).build();
        }
        String credential = request.credential();
        if (credential == null) {
            SystemSettings settings = findSettings();
            if (settings != null && settings.llmProvider == LlmProvider.XAI) {
                credential = settings.llmApiKey;
            }
        }
        try {
            boolean valid = xAiModelValidationService.validate(request.model(), credential);
            return Response.ok(Map.of("valid", valid, "inconclusive", !valid)).build();
        } catch (LlmModelDiscoveryException exception) {
            return llmError(exception);
        }
    }

    @GET
    @Path("/runtime/llm")
    @Operation(summary = "Get the active LLM credential for the Analyzer",
            description = "Internal runtime endpoint. Requires X-KubeOptix-Internal-Token when kubeoptix.internal.runtime-token is configured.")
    public SystemSettingsRuntimeResponse runtimeCredential(
            @HeaderParam("X-KubeOptix-Internal-Token") String suppliedToken) {
        if (runtimeToken != null && !runtimeToken.isBlank() && !"disabled".equalsIgnoreCase(runtimeToken)
                && (suppliedToken == null || !runtimeToken.equals(suppliedToken))) {
            throw new jakarta.ws.rs.ForbiddenException("Invalid internal runtime token");
        }
        return SystemSettingsRuntimeResponse.from(requiredSettings());
    }

    // The content type is derived from the file signature so no extra column is needed.
    private static String detectImageMediaType(byte[] content) {
        if (content.length >= 8 && (content[0] & 0xFF) == 0x89 && content[1] == 'P' && content[2] == 'N'
                && content[3] == 'G') {
            return "image/png";
        }
        if (content.length >= 3 && (content[0] & 0xFF) == 0xFF && (content[1] & 0xFF) == 0xD8
                && (content[2] & 0xFF) == 0xFF) {
            return "image/jpeg";
        }
        if (content.length >= 6 && content[0] == 'G' && content[1] == 'I' && content[2] == 'F') {
            return "image/gif";
        }
        if (content.length >= 4 && content[0] == '<'
                && (content[1] == '?' || (content[1] == 's' && content[2] == 'v' && content[3] == 'g'))) {
            return "image/svg+xml";
        }
        return MediaType.APPLICATION_OCTET_STREAM;
    }

    private static SystemSettings findSettings() {
        return SystemSettings.findAll().firstResult();
    }

    private static SystemSettings requiredSettings() {
        SystemSettings settings = findSettings();
        if (settings == null) {
            throw new NotFoundException("System settings were not configured yet");
        }
        return settings;
    }

    private static void apply(SystemSettingsRequest request, SystemSettings settings) {
        settings.language = request.language() == null ? Language.DEFAULT : validateLanguage(request.language());
        settings.cursorApiKey = request.cursorApiKey() == null || request.cursorApiKey().isBlank()
                ? null
                : request.cursorApiKey();
        settings.cursorModel = request.cursorModel() == null || request.cursorModel().isBlank()
                ? null
                : request.cursorModel();
        applyLlm(request, settings);
        settings.status = request.status() == null ? SettingsStatus.ACTIVE : request.status();
        settings.defaultExtractionMethod = request.defaultExtractionMethod() == null ? ExtractionMethod.ML
                : request.defaultExtractionMethod();
        applyAnonymizeApplicationLogs(request, settings);
    }

    private static void merge(SystemSettingsRequest request, SystemSettings settings) {
        if (request.language() != null) {
            settings.language = validateLanguage(request.language());
        }
        if (request.cursorApiKey() != null) {
            settings.cursorApiKey = request.cursorApiKey().isBlank() ? null : request.cursorApiKey();
        }
        if (request.cursorModel() != null) {
            settings.cursorModel = request.cursorModel().isBlank() ? null : request.cursorModel();
        }
        mergeLlm(request, settings);
        if (request.status() != null) {
            settings.status = request.status();
        }
        if (request.defaultExtractionMethod() != null) {
            settings.defaultExtractionMethod = request.defaultExtractionMethod();
        }
        applyAnonymizeApplicationLogs(request, settings);
    }

    private static void validateAnonymizeApplicationLogs(SystemSettingsRequest request) {
        JsonNode value = request.anonymizeApplicationLogs();
        if (value != null && !value.isNull() && !value.isBoolean()) {
            throw new jakarta.ws.rs.WebApplicationException(Response.status(Response.Status.BAD_REQUEST)
                    .entity(Map.of("error", "anonymizeApplicationLogs must be a boolean or null"))
                    .build());
        }
    }

    private static void applyAnonymizeApplicationLogs(SystemSettingsRequest request, SystemSettings settings) {
        JsonNode value = request.anonymizeApplicationLogs();
        if (value != null && !value.isNull()) {
            settings.anonymizeApplicationLogs = value.booleanValue();
        }
    }

    private static void applyLlm(SystemSettingsRequest request, SystemSettings settings) {
        if (request.llmProvider() != null) {
            settings.llmProvider = request.llmProvider();
        }
        if (request.llmModel() != null) {
            settings.llmModel = validateModel(request.llmModel());
        }
        settings.llmBaseUrl = validateBaseUrl(request.llmBaseUrl());
        applyCredential(request, settings);
    }

    void validateLlmSelection(SystemSettingsRequest request, SystemSettings settings) {
        if (request == null) {
            return;
        }
        LlmProvider provider = request.llmProvider() != null ? request.llmProvider()
                : settings == null ? null : settings.llmProvider;
        String model = request.llmModel() != null ? validateModel(request.llmModel())
                : settings == null ? null : settings.llmModel;
        boolean selectionChanged = settings == null
                ? request.llmProvider() != null || request.llmModel() != null
                : request.llmModel() != null
                        || request.llmProvider() != null && request.llmProvider() != settings.llmProvider
                        || request.llmApiKey() != null || request.llmCredentialAction() != null
                        || request.llmBaseUrl() != null;
        if (model == null || !selectionChanged) {
            return;
        }
        if (provider == null || provider == LlmProvider.LEGACY) {
            throw new BadRequestException("Select a supported LLM provider before saving a model.");
        }

        String credential = request.llmCredentialAction() == LlmCredentialAction.CLEAR
                ? null
                : request.llmApiKey() != null
                        ? request.llmApiKey().isBlank() ? null : request.llmApiKey()
                        : storedCredentialForProvider(settings, provider);
        if (credential == null || credential.isBlank()) {
            throw new BadRequestException("A provider credential is required to verify the selected model.");
        }

        try {
            boolean compatible = switch (provider) {
                case OPENAI -> openAiModelsValidationService.validate(List.of(model), credential).models()
                        .contains(model);
                case GEMINI -> geminiModelValidationService.validate(model, credential);
                case ANTHROPIC -> anthropicModelValidationService.validate(model, credential);
                case XAI -> xAiModelValidationService.validate(model, credential);
                case AZURE_OPENAI, CURSOR -> throw new BadRequestException(
                        "Model verification is unavailable for " + provider.value()
                                + "; select a provider with verified tool-calling support.");
                case LEGACY -> false;
            };
            if (!compatible) {
                throw new BadRequestException("The selected model did not confirm function-calling support. "
                        + "Refresh the model list and select a verified model.");
            }
        } catch (LlmModelDiscoveryException exception) {
            if (exception.providerStatusCode() == 404) {
                throw new BadRequestException("The selected model could not be verified. "
                        + "Check the provider endpoint, model and account, then retry.");
            }
            throw new jakarta.ws.rs.WebApplicationException(Response.status(exception.statusCode())
                    .entity(Map.of("error", "Could not verify the selected model. "
                            + exception.getMessage()))
                    .type(MediaType.APPLICATION_JSON).build());
        }
    }

    private static void mergeLlm(SystemSettingsRequest request, SystemSettings settings) {
        if (request.llmProvider() != null) {
            settings.llmProvider = request.llmProvider();
        }
        if (request.llmModel() != null) {
            settings.llmModel = validateModel(request.llmModel());
        }
        if (request.llmBaseUrl() != null) {
            settings.llmBaseUrl = validateBaseUrl(request.llmBaseUrl());
        }
        applyCredential(request, settings);
    }

    private static void applyCredential(SystemSettingsRequest request, SystemSettings settings) {
        LlmCredentialAction action = request.llmCredentialAction();
        if (action == LlmCredentialAction.CLEAR) {
            settings.llmApiKey = null;
            return;
        }
        if (action == LlmCredentialAction.SET || action == LlmCredentialAction.ROTATE) {
            if (request.llmApiKey() == null || request.llmApiKey().isBlank()) {
                throw new BadRequestException("llmApiKey must not be blank when the credential action is "
                        + action.value());
            }
            settings.llmApiKey = request.llmApiKey();
            return;
        }
        if (request.llmApiKey() != null) {
            if (request.llmApiKey().isBlank()) {
                settings.llmApiKey = null;
                return;
            }
            settings.llmApiKey = request.llmApiKey();
        }
    }

    private static String validateModel(String model) {
        if (model.isBlank()) {
            throw new BadRequestException("llmModel must not be blank");
        }
        return model.trim();
    }

    private static String validateBaseUrl(String baseUrl) {
        if (baseUrl == null || baseUrl.isBlank()) {
            return null;
        }
        String normalized = baseUrl.trim();
        URI uri;
        try {
            uri = URI.create(normalized);
        } catch (IllegalArgumentException exception) {
            throw new BadRequestException("llmBaseUrl must be an absolute HTTP(S) URL");
        }
        if (!("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                || uri.getHost() == null || uri.getUserInfo() != null || uri.getQuery() != null
                || uri.getFragment() != null) {
            throw new BadRequestException(
                    "llmBaseUrl must be an absolute HTTP(S) URL without user info, query, or fragment");
        }
        return normalized;
    }

    private static String validateLanguage(String language) {
        try {
            return Language.validate(language);
        } catch (IllegalArgumentException exception) {
            throw new BadRequestException(exception.getMessage());
        }
    }
}