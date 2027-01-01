package com.shiftwise.ai.kubeoptix.settings;

import java.time.LocalDateTime;
import java.util.UUID;

public class SystemSettings {
    public UUID id;
    public String language = Language.DEFAULT;
    public String cursorApiKey;
    public String cursorModel;
    public String llmApiKey;
    public String llmModel;
    public String llmBaseUrl;
    public LlmProvider llmProvider;
    public SettingsStatus status = SettingsStatus.ACTIVE;
    public ExtractionMethod defaultExtractionMethod = ExtractionMethod.ML;
    public boolean anonymizeApplicationLogs = true;
    public byte[] logo;
    public LocalDateTime createdAt;
}
