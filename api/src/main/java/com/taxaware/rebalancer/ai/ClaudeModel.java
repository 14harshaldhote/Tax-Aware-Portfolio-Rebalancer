package com.taxaware.rebalancer.ai;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.core.JsonValue;
import com.anthropic.models.beta.AnthropicBeta;
import com.anthropic.models.beta.messages.BetaContentBlock;
import com.anthropic.models.beta.messages.BetaContentBlockParam;
import com.anthropic.models.beta.messages.BetaMessage;
import com.anthropic.models.beta.messages.BetaMessageParam;
import com.anthropic.models.beta.messages.BetaOutputConfig;
import com.anthropic.models.beta.messages.BetaStopReason;
import com.anthropic.models.beta.messages.BetaTool;
import com.anthropic.models.beta.messages.BetaToolResultBlockParam;
import com.anthropic.models.beta.messages.BetaToolUseBlock;
import com.anthropic.models.beta.messages.MessageCreateParams;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiFunction;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Claude through the official Java SDK. Credentials come from the environment (ANTHROPIC_API_KEY or
 * ANTHROPIC_AUTH_TOKEN), never from configuration files or the database. Refusals are retried on
 * Anthropic's fallback model (server-side fallbacks); any other failure returns empty so the caller's
 * template answers instead.
 */
@Component
public class ClaudeModel implements LanguageModel {

    private static final Logger log = LoggerFactory.getLogger(ClaudeModel.class);
    private static final int MAX_ROUNDS = 6;

    private final AiProperties props;
    private volatile AnthropicClient client;

    public ClaudeModel(AiProperties props) {
        this.props = props;
    }

    @Override
    public boolean available() {
        return props.enabled() && (present("ANTHROPIC_API_KEY") || present("ANTHROPIC_AUTH_TOKEN"));
    }

    @Override
    public String name() {
        return props.model();
    }

    private static boolean present(String name) {
        String v = System.getenv(name);
        return v != null && !v.isBlank();
    }

    private AnthropicClient client() {
        AnthropicClient c = client;
        if (c == null) {
            synchronized (this) {
                if (client == null) {
                    client = AnthropicOkHttpClient.builder().fromEnv().timeout(props.timeout()).build();
                }
                c = client;
            }
        }
        return c;
    }

    @Override
    public Optional<String> complete(String system, String user, List<Tool> tools,
            BiFunction<String, Map<String, Object>, String> runTool) {
        if (!available()) {
            return Optional.empty();
        }
        try {
            List<BetaMessageParam> messages = new ArrayList<>();
            messages.add(BetaMessageParam.ofUser(user));
            for (int round = 0; round < MAX_ROUNDS; round++) {
                MessageCreateParams.Builder b = MessageCreateParams.builder()
                        .model(props.model())
                        .maxTokens(props.maxTokens())
                        .system(system)
                        .outputConfig(BetaOutputConfig.builder().effort(BetaOutputConfig.Effort.of(props.effort())).build())
                        .fallbacksDefault()
                        .addBeta(AnthropicBeta.SERVER_SIDE_FALLBACK_2026_07_01)
                        .messages(messages);
                for (Tool t : tools) {
                    b.addTool(BetaTool.builder()
                            .name(t.name())
                            .description(t.description())
                            .inputSchema(BetaTool.InputSchema.builder()
                                    .properties(JsonValue.from(t.properties()))
                                    .required(t.required())
                                    .putAdditionalProperty("additionalProperties", JsonValue.from(false))
                                    .build())
                            .strict(true)
                            .build());
                }
                BetaMessage reply = client().beta().messages().create(b.build());
                BetaStopReason stop = reply.stopReason().orElse(BetaStopReason.END_TURN);
                if (stop.equals(BetaStopReason.TOOL_USE)) {
                    messages.add(BetaMessageParam.ofAssistantOfContentBlockParams(
                            reply.content().stream().map(BetaContentBlock::toParam).toList()));
                    List<BetaContentBlockParam> results = new ArrayList<>();
                    for (BetaContentBlock block : reply.content()) {
                        Optional<BetaToolUseBlock> use = block.toolUse();
                        if (use.isPresent()) {
                            @SuppressWarnings("unchecked")
                            Map<String, Object> input = use.get()._input().convert(Map.class);
                            results.add(BetaContentBlockParam.ofToolResult(BetaToolResultBlockParam.builder()
                                    .toolUseId(use.get().id())
                                    .content(runTool.apply(use.get().name(), input == null ? Map.of() : input))
                                    .build()));
                        }
                    }
                    messages.add(BetaMessageParam.ofUserOfContentBlockParams(results));
                    continue;
                }
                if (stop.equals(BetaStopReason.PAUSE_TURN)) {
                    messages.add(BetaMessageParam.ofAssistantOfContentBlockParams(
                            reply.content().stream().map(BetaContentBlock::toParam).toList()));
                    continue;
                }
                if (!stop.equals(BetaStopReason.END_TURN)) {
                    // refusal, max_tokens, schema enforcement failure and anything new: use the template
                    log.warn("Claude stopped with {}; the template answers instead", stop);
                    return Optional.empty();
                }
                String text = reply.content().stream().flatMap(c -> c.text().stream())
                        .map(t -> t.text()).collect(Collectors.joining("\n")).strip();
                return text.isEmpty() ? Optional.empty() : Optional.of(text);
            }
            log.warn("Claude used {} rounds without finishing; the template answers instead", MAX_ROUNDS);
            return Optional.empty();
        } catch (RuntimeException e) {
            log.warn("Claude call failed ({}); the template answers instead", e.getClass().getSimpleName());
            return Optional.empty();
        }
    }
}
