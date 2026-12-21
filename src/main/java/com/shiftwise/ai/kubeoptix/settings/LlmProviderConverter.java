package com.shiftwise.ai.kubeoptix.settings;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

@Converter(autoApply = true)
public class LlmProviderConverter implements AttributeConverter<LlmProvider, String> {

    @Override
    public String convertToDatabaseColumn(LlmProvider attribute) {
        return attribute == null ? null : attribute.value();
    }

    @Override
    public LlmProvider convertToEntityAttribute(String dbData) {
        return dbData == null ? null : LlmProvider.fromValue(dbData);
    }
}
