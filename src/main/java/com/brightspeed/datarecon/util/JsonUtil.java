package com.brightspeed.datarecon.util;

import com.brightspeed.datarecon.exception.ValidationException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

/** Single shared, thread-safe Jackson mapper plus the two conversions the API needs. */
public final class JsonUtil {

    private static final ObjectMapper MAPPER = new ObjectMapper()
            .registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            // Unknown request fields are ignored so the UI can evolve without breaking the API.
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);

    private JsonUtil() {
    }

    public static ObjectMapper mapper() {
        return MAPPER;
    }

    public static byte[] toBytes(Object value) {
        try {
            return MAPPER.writeValueAsBytes(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialise response object of type "
                    + (value == null ? "null" : value.getClass().getName()), e);
        }
    }

    /** Parses a request body, turning malformed JSON into a 400 rather than a 500. */
    public static <T> T parse(byte[] body, Class<T> type) {
        if (body == null || body.length == 0) {
            throw new ValidationException("Request body is empty. Expected JSON such as {\"bans\":[\"BAN001\"]}.");
        }
        try {
            T parsed = MAPPER.readValue(body, type);
            if (parsed == null) {
                throw new ValidationException("Request body parsed to null. Expected a JSON object.");
            }
            return parsed;
        } catch (JsonProcessingException e) {
            throw new ValidationException("Request body is not valid JSON: " + e.getOriginalMessage());
        } catch (java.io.IOException e) {
            throw new ValidationException("Could not read the request body: " + e.getMessage());
        }
    }
}
