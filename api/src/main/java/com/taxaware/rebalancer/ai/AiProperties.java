package com.taxaware.rebalancer.ai;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Settings for the plain-words features. {@code enabled=false} keeps Claude off even when an API key is
 * set; the built-in templates still answer. The flag is read at run time, never at build time, so the
 * ahead-of-time compiled image honours it.
 */
@ConfigurationProperties("rebalancer.ai")
public record AiProperties(Boolean enabled, String model, String effort, Integer maxTokens, Duration timeout) {

    public AiProperties {
        enabled = enabled == null ? Boolean.TRUE : enabled;
        model = model == null || model.isBlank() ? "claude-opus-5-6" : model;
        effort = effort == null || effort.isBlank() ? "medium" : effort;
        maxTokens = maxTokens == null ? Integer.valueOf(4000) : maxTokens;
        timeout = timeout == null ? Duration.ofSeconds(90) : timeout;
    }
}
