package com.taxaware.rebalancer.ai;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiFunction;

/** What the AI features need from a model. {@link ClaudeModel} is the real one; tests swap in their own. */
public interface LanguageModel {

    /** False when no credentials are set or the features are switched off: callers use their template. */
    boolean available();

    /** The model id that answers, for the log. */
    String name();

    /**
     * One answer to one prompt. Tools are optional; when given, {@code runTool} answers each call with
     * JSON. Empty when the model refused, failed or ran out of rounds: callers fall back to the template.
     */
    Optional<String> complete(String system, String user, List<Tool> tools, BiFunction<String, Map<String, Object>, String> runTool);

    /** A read-only tool: a name, what it gives, and its parameters as JSON Schema properties. */
    record Tool(String name, String description, Map<String, Object> properties, List<String> required) {
    }
}
