package com.taxaware.rebalancer.quant;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import org.springframework.stereotype.Component;

/** The snake_case JSON dialect the Python engine speaks, on the wire and in optimization_run.result. */
@Component
public class QuantJson {

    private final ObjectMapper mapper;

    public QuantJson(ObjectMapper objectMapper) {
        // Omit nulls so the engine applies its own defaults instead of receiving an explicit null.
        this.mapper = objectMapper.copy().setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
                .setSerializationInclusion(JsonInclude.Include.NON_NULL);
    }

    public ObjectMapper mapper() {
        return mapper;
    }

    public String write(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    public <T> T read(String json, Class<T> type) {
        try {
            return mapper.readValue(json, type);
        } catch (JsonProcessingException e) {
            throw new QuantEngineException("Unreadable quant engine JSON: " + e.getOriginalMessage(), e);
        }
    }
}
