package com.java.vidigal.code.request;

import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

/**
 * Represents a response from the DeepL API containing translations.
 * <p>
 * Fields the API may add in the future are ignored during deserialization.
 * </p>
 */
@JsonAutoDetect(fieldVisibility = JsonAutoDetect.Visibility.ANY,
        getterVisibility = JsonAutoDetect.Visibility.NONE)
@JsonIgnoreProperties(ignoreUnknown = true)
public class TranslationResponse {

    @JsonProperty("translations")
    private final List<Translation> translations;

    public TranslationResponse() {
        this.translations = null;
    }

    @JsonCreator
    public TranslationResponse(
            @JsonProperty("translations") List<Translation> translations
    ) {
        this.translations = translations;
    }

    /**
     * Gets the list of translations.
     *
     * @return The translations.
     */
    public List<Translation> getTranslations() {
        return translations;
    }
}
