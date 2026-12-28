package com.taxaware.rebalancer.quant;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.taxaware.rebalancer.common.NotFoundException;
import com.taxaware.rebalancer.quant.QuantDtos.Attribution;
import com.taxaware.rebalancer.quant.QuantDtos.AttributionRequest;
import com.taxaware.rebalancer.quant.QuantDtos.Backtest;
import com.taxaware.rebalancer.quant.QuantDtos.BacktestRequest;
import com.taxaware.rebalancer.quant.QuantDtos.CharityPlan;
import com.taxaware.rebalancer.quant.QuantDtos.CharityRequest;
import com.taxaware.rebalancer.quant.QuantDtos.Frontier;
import com.taxaware.rebalancer.quant.QuantDtos.FrontierRequest;
import com.taxaware.rebalancer.quant.QuantDtos.HarvestScan;
import com.taxaware.rebalancer.quant.QuantDtos.MarketDataHealth;
import com.taxaware.rebalancer.quant.QuantDtos.OptimizeRequest;
import com.taxaware.rebalancer.quant.QuantDtos.OptimizeResult;
import com.taxaware.rebalancer.quant.QuantDtos.PortfolioRequest;
import com.taxaware.rebalancer.quant.QuantDtos.RebalanceCheck;
import com.taxaware.rebalancer.quant.QuantDtos.TrackingError;
import com.taxaware.rebalancer.quant.QuantDtos.TrackingErrorRequest;
import com.taxaware.rebalancer.quant.QuantDtos.TransitionPlan;
import com.taxaware.rebalancer.quant.QuantDtos.TransitionRequest;
import com.taxaware.rebalancer.pqtls.PqTls;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.time.Duration;
import java.util.Map;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLSocketFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/**
 * HTTP client for the internal quant engine. Spring never re-implements the maths; it asks.
 * Timeouts are explicit so a slow solve cannot hang an API thread forever, and every call goes
 * through {@link QuantResilience} (retry for blips, a circuit breaker for outages).
 */
@Component
public class QuantClient {

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(3);

    private final RestClient http;
    private final QuantResilience resilience;

    @Autowired
    public QuantClient(RestClient.Builder builder, QuantJson json, QuantResilience resilience,
                       @Value("${quant.base-url}") String baseUrl, @Value("${quant.timeout:30s}") Duration timeout,
                       ObjectProvider<PqTls> internalTls) {
        this.resilience = resilience;
        ClientHttpRequestFactory factory = requestFactory(internalTls.getIfAvailable(), baseUrl, timeout);
        this.http = snakeCase(builder, json.mapper()).baseUrl(baseUrl).requestFactory(factory).build();
    }

    /**
     * With internal TLS on, every call goes over mutual TLS with ML-KEM and ML-DSA certificates, and
     * a plain http:// address is refused at start-up rather than silently used.
     */
    public static ClientHttpRequestFactory requestFactory(PqTls tls, String baseUrl, Duration readTimeout) {
        SimpleClientHttpRequestFactory factory;
        if (tls == null) {
            factory = new SimpleClientHttpRequestFactory();
        } else {
            if (!baseUrl.startsWith("https://")) {
                throw new IllegalStateException(
                        "Internal TLS is on, so quant.base-url must be https:// (is " + baseUrl + ")");
            }
            SSLSocketFactory sockets = tls.layeredSocketFactory();
            factory = new SimpleClientHttpRequestFactory() {
                @Override
                protected void prepareConnection(HttpURLConnection connection, String httpMethod) throws IOException {
                    super.prepareConnection(connection, httpMethod);
                    if (connection instanceof HttpsURLConnection https) {
                        https.setSSLSocketFactory(sockets);
                    }
                }
            };
        }
        factory.setConnectTimeout((int) CONNECT_TIMEOUT.toMillis());
        factory.setReadTimeout((int) readTimeout.toMillis());
        return factory;
    }

    /** Python speaks snake_case JSON; convert at this boundary only. */
    static RestClient.Builder snakeCase(RestClient.Builder builder, ObjectMapper snake) {
        return builder.messageConverters(converters -> {
            converters.removeIf(c -> c instanceof MappingJackson2HttpMessageConverter);
            converters.addFirst(new MappingJackson2HttpMessageConverter(snake));
        });
    }

    /** For tests: use a pre-built client (e.g. bound to MockRestServiceServer). */
    QuantClient(RestClient http) {
        this(http, QuantResilience.none());
    }

    QuantClient(RestClient http, QuantResilience resilience) {
        this.http = http;
        this.resilience = resilience;
    }

    public HarvestScan harvestScan(long portfolioId) {
        return post("/harvest/scan", new PortfolioRequest(portfolioId, null), HarvestScan.class);
    }

    public OptimizeResult optimize(OptimizeRequest request) {
        return post("/optimize", request, OptimizeResult.class);
    }

    public Frontier frontier(long portfolioId) {
        return post("/optimize/frontier", new FrontierRequest(portfolioId, null, null), Frontier.class);
    }

    public TransitionPlan transition(TransitionRequest request) {
        return post("/transition", request, TransitionPlan.class);
    }

    public Backtest backtest(BacktestRequest request) {
        return post("/backtest", request, Backtest.class);
    }

    public RebalanceCheck rebalanceCheck(long portfolioId) {
        return post("/rebalance-check", new PortfolioRequest(portfolioId, null), RebalanceCheck.class);
    }

    public Attribution attribution(AttributionRequest request) {
        return post("/attribution", request, Attribution.class);
    }

    public CharityPlan charity(CharityRequest request) {
        return post("/charity", request, CharityPlan.class);
    }

    public TrackingError trackingError(long portfolioId, Map<Long, Double> weights) {
        return post("/risk/tracking-error", new TrackingErrorRequest(portfolioId, null, weights), TrackingError.class);
    }

    public MarketDataHealth marketDataHealth() {
        return resilience.call(() -> http.get().uri("/market-data/health").retrieve()
                .onStatus(s -> s.isError(), (req, res) -> {
                    throw new QuantEngineException("Quant engine /market-data/health failed with " + res.getStatusCode(),
                            res.getStatusCode().value());
                })
                .body(MarketDataHealth.class));
    }

    private <T> T post(String path, Object body, Class<T> type) {
        return resilience.call(() -> http.post().uri(path).body(body).retrieve()
                .onStatus(s -> s.value() == HttpStatus.NOT_FOUND.value(), (req, res) -> {
                    throw new NotFoundException("Quant engine: " + path + " returned 404");
                })
                .onStatus(s -> s.isError(), (req, res) -> {
                    throw new QuantEngineException("Quant engine " + path + " failed with " + res.getStatusCode(),
                            res.getStatusCode().value());
                })
                .body(type));
    }
}
