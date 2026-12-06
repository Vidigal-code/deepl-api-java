package com.java.vidigal.code.test.request;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.java.vidigal.code.request.Translation;
import com.java.vidigal.code.request.TranslationRequest;
import com.java.vidigal.code.request.TranslationResponse;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Tests for the JSON contract of the request and response types exchanged with the DeepL API.
 */
class TranslationRequestTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    private static List<String> fieldNames(JsonNode json) {
        List<String> names = new ArrayList<>();
        json.fieldNames().forEachRemaining(names::add);
        return names;
    }

    @Test
    void shouldSerializeOnlyDeepLFields() throws Exception {
        TranslationRequest request = new TranslationRequest(List.of("Hello", "World"), "ES", "EN");

        JsonNode json = objectMapper.readTree(objectMapper.writeValueAsString(request));

        assertEquals(List.of("text", "target_lang", "source_lang"), fieldNames(json));
        assertEquals("Hello", json.get("text").get(0).asText());
        assertEquals("World", json.get("text").get(1).asText());
        assertEquals("ES", json.get("target_lang").asText());
        assertEquals("EN", json.get("source_lang").asText());
    }

    @Test
    void shouldOmitSourceLanguageWhenAutoDetecting() throws Exception {
        TranslationRequest request = new TranslationRequest(List.of("Hello"), "ES", null);

        JsonNode json = objectMapper.readTree(objectMapper.writeValueAsString(request));

        assertEquals(List.of("text", "target_lang"), fieldNames(json));
    }

    @Test
    void shouldNotBeAffectedByLaterChangesToTheSourceList() {
        List<String> texts = new ArrayList<>(List.of("one"));
        TranslationRequest request = new TranslationRequest(texts, "ES", null);

        texts.add("two");

        assertEquals(List.of("one"), request.getTextSegments());
        List<String> segments = request.getTextSegments();
        assertThrows(UnsupportedOperationException.class, () -> segments.add("three"));
    }

    @Test
    void shouldDeserializeApiResponse() throws Exception {
        String body = "{\"translations\":[{\"detected_source_language\":\"EN\",\"text\":\"Hola\"},{\"text\":\"Mundo\"}]}";

        TranslationResponse response = objectMapper.readValue(body, TranslationResponse.class);

        assertEquals(2, response.getTranslations().size());
        assertEquals("Hola", response.getTranslations().get(0).getText());
        assertEquals("EN", response.getTranslations().get(0).getDetectedSourceLanguage());
        assertNull(response.getTranslations().get(1).getDetectedSourceLanguage());
    }

    @Test
    void shouldRoundTripResponseWithApiFieldNames() throws Exception {
        TranslationResponse original = new TranslationResponse(List.of(new Translation("Hola", "EN")));

        JsonNode json = objectMapper.readTree(objectMapper.writeValueAsString(original));

        assertEquals(List.of("text", "detected_source_language"), fieldNames(json.get("translations").get(0)));
        TranslationResponse restored = objectMapper.treeToValue(json, TranslationResponse.class);
        assertEquals("Hola", restored.getTranslations().getFirst().getText());
    }
}
