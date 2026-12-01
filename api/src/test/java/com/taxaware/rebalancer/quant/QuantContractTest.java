package com.taxaware.rebalancer.quant;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import java.io.IOException;
import java.lang.reflect.RecordComponent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Consumer-side contract test. The quant engine's OpenAPI schema is committed at
 * {@code contracts/quant-openapi.json}, and a Python test keeps it in step with the engine. This
 * test checks the Spring side against that file, with no network and no engine running:
 *
 * <ul>
 *   <li>every field a Java response record reads is one the engine sends (otherwise Jackson
 *       quietly leaves it 0 or null);</li>
 *   <li>every field a Java request record sends is one the engine reads (otherwise Pydantic
 *       quietly drops it), and every field the engine requires is sent;</li>
 *   <li>every path {@link QuantClient} calls exists.</li>
 * </ul>
 */
class QuantContractTest {

    private static final Path CONTRACT = Path.of("..", "contracts", "quant-openapi.json");
    private static final PropertyNamingStrategies.SnakeCaseStrategy SNAKE = new PropertyNamingStrategies.SnakeCaseStrategy();

    /** Java record sent to the engine, and the schema it must fit. */
    private static final Map<Class<?>, String> REQUESTS = new LinkedHashMap<>();
    /** Java record read from the engine, and the schema it is read from. */
    private static final Map<Class<?>, String> RESPONSES = new LinkedHashMap<>();

    static {
        REQUESTS.put(QuantDtos.PortfolioRequest.class, "PortfolioRequest");
        REQUESTS.put(QuantDtos.TrackingErrorRequest.class, "TrackingErrorRequest");
        REQUESTS.put(QuantDtos.OptimizeRequest.class, "OptimizeRequest");
        REQUESTS.put(QuantDtos.TradeOptions.class, "OptimizeRequest");
        REQUESTS.put(QuantDtos.FrontierRequest.class, "FrontierRequest");
        REQUESTS.put(QuantDtos.TransitionRequest.class, "TransitionRequest");
        REQUESTS.put(QuantDtos.BacktestRequest.class, "BacktestRequest");
        REQUESTS.put(QuantDtos.AttributionRequest.class, "AttributionRequest");
        REQUESTS.put(QuantDtos.CharityRequest.class, "CharityRequest");

        RESPONSES.put(QuantDtos.TrackingError.class, "TrackingErrorResponse");
        RESPONSES.put(QuantDtos.HarvestLot.class, "HarvestLotOut");
        RESPONSES.put(QuantDtos.Replacement.class, "ReplacementOut");
        RESPONSES.put(QuantDtos.Opportunity.class, "OpportunityOut");
        RESPONSES.put(QuantDtos.HarvestScan.class, "HarvestScanResponse");
        RESPONSES.put(QuantDtos.LotSale.class, "LotSaleOut");
        RESPONSES.put(QuantDtos.Buy.class, "BuyOut");
        RESPONSES.put(QuantDtos.OptimizeResult.class, "OptimizeResponse");
        RESPONSES.put(QuantDtos.FrontierPoint.class, "FrontierPoint");
        RESPONSES.put(QuantDtos.Frontier.class, "FrontierResponse");
        RESPONSES.put(QuantDtos.TransitionYear.class, "TransitionYearOut");
        RESPONSES.put(QuantDtos.TransitionPlan.class, "TransitionResponse");
        RESPONSES.put(QuantDtos.BacktestTaxYear.class, "TaxYearOut");
        RESPONSES.put(QuantDtos.BacktestStrategy.class, "StrategyOut");
        RESPONSES.put(QuantDtos.BacktestPoint.class, "BacktestPoint");
        RESPONSES.put(QuantDtos.Backtest.class, "BacktestResponse");
        RESPONSES.put(QuantDtos.RebalanceCheck.class, "RebalanceCheckResponse");
        RESPONSES.put(QuantDtos.SectorAttribution.class, "SectorAttributionOut");
        RESPONSES.put(QuantDtos.Attribution.class, "AttributionResponse");
        RESPONSES.put(QuantDtos.DonationLot.class, "DonationLotOut");
        RESPONSES.put(QuantDtos.CharityPlan.class, "CharityResponse");
        RESPONSES.put(QuantDtos.MarketDataHealth.class, "MarketDataHealthOut");
    }

    private static JsonNode contract;

    @BeforeAll
    static void load() throws IOException {
        contract = new ObjectMapper().readTree(CONTRACT.toFile());
    }

    @Test
    void responsesOnlyReadFieldsTheEngineSends() {
        RESPONSES.forEach((type, schema) -> assertThat(javaFields(type))
                .as("%s reads fields that %s doesn't have", type.getSimpleName(), schema)
                .isSubsetOf(properties(schema)));
    }

    @Test
    void requestsOnlySendFieldsTheEngineReads() {
        REQUESTS.forEach((type, schema) -> assertThat(javaFields(type))
                .as("%s sends fields that %s ignores", type.getSimpleName(), schema)
                .isSubsetOf(properties(schema)));
    }

    @Test
    void requestsSendEveryRequiredField() {
        REQUESTS.forEach((type, schema) -> {
            if (type == QuantDtos.TradeOptions.class) {
                return; // a fragment of OptimizeRequest, merged in by the worker
            }
            assertThat(javaFields(type))
                    .as("%s is missing fields %s requires", type.getSimpleName(), schema)
                    .containsAll(required(schema));
        });
    }

    /** A new DTO has to be added to the lists above, or it isn't checked at all. */
    @Test
    void everyQuantDtoIsCovered() {
        Set<Class<?>> covered = new java.util.HashSet<>(REQUESTS.keySet());
        covered.addAll(RESPONSES.keySet());
        Set<String> missing = Arrays.stream(QuantDtos.class.getDeclaredClasses())
                .filter(Class::isRecord)
                .filter(c -> !covered.contains(c))
                .map(Class::getSimpleName)
                .collect(Collectors.toCollection(TreeSet::new));
        assertThat(missing).as("QuantDtos records with no contract check").isEmpty();
    }

    @Test
    void everyPathTheClientCallsExists() throws IOException {
        String source = Files.readString(Path.of("src/main/java/com/taxaware/rebalancer/quant/QuantClient.java"));
        Matcher m = Pattern.compile("\"(/[a-z0-9/-]+)\"").matcher(source);
        Set<String> called = new TreeSet<>();
        while (m.find()) {
            called.add(m.group(1));
        }
        Set<String> served = new TreeSet<>();
        contract.get("paths").fieldNames().forEachRemaining(served::add);
        assertThat(called).isNotEmpty().isSubsetOf(served);
    }

    private static Set<String> javaFields(Class<?> record) {
        return Arrays.stream(record.getRecordComponents())
                .map(RecordComponent::getName)
                .map(SNAKE::translate)
                .collect(Collectors.toCollection(TreeSet::new));
    }

    private static Set<String> properties(String schema) {
        JsonNode node = schemaNode(schema).get("properties");
        Set<String> names = new TreeSet<>();
        node.fieldNames().forEachRemaining(names::add);
        return names;
    }

    private static Set<String> required(String schema) {
        Set<String> names = new TreeSet<>();
        JsonNode node = schemaNode(schema).get("required");
        if (node != null) {
            node.forEach(n -> names.add(n.asText()));
        }
        return names;
    }

    private static JsonNode schemaNode(String schema) {
        JsonNode node = contract.path("components").path("schemas").get(schema);
        assertThat(node).as("schema %s in %s", schema, CONTRACT).isNotNull();
        return node;
    }
}
