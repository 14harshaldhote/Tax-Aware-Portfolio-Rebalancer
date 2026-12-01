package com.taxaware.rebalancer.backtest;

import com.taxaware.rebalancer.common.NotFoundException;
import com.taxaware.rebalancer.config.CacheConfig;
import com.taxaware.rebalancer.portfolio.PortfolioRepository;
import com.taxaware.rebalancer.quant.QuantClient;
import com.taxaware.rebalancer.quant.QuantDtos.Backtest;
import com.taxaware.rebalancer.quant.QuantDtos.BacktestRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;

/**
 * Runs backtests through the quant engine and caches them in Redis.
 *
 * A backtest replays two years of prices with 25 optimiser solves, so it takes about a second and
 * its answer only changes when prices or the portfolio's tax settings change. That makes it the
 * ideal thing to cache: key = every input, eviction = the "prices loaded" event.
 */
@Service
public class BacktestService {

    private static final Logger log = LoggerFactory.getLogger(BacktestService.class);

    private final QuantClient quant;
    private final PortfolioRepository portfolios;

    public BacktestService(QuantClient quant, PortfolioRepository portfolios) {
        this.quant = quant;
        this.portfolios = portfolios;
    }

    // sync = true: if ten requests miss at once, one computes and nine wait for it (per API instance)
    // instead of ten identical 1-second backtests hitting the quant engine (a "cache stampede").
    @Cacheable(cacheNames = CacheConfig.BACKTEST, sync = true,
            key = "#portfolioId + ':' + #lambdaTax + ':' + #rebalanceDays + ':' + #initialValue + ':' + #spreadBps + ':' + #trigger")
    public Backtest run(long portfolioId, double lambdaTax, int rebalanceDays, double initialValue, double spreadBps,
                        String trigger) {
        if (!portfolios.existsById(portfolioId)) {
            throw new NotFoundException("Portfolio " + portfolioId + " not found");
        }
        log.info("Backtest cache miss: portfolio={} lambda={} rebalanceDays={}", portfolioId, lambdaTax, rebalanceDays);
        return quant.backtest(new BacktestRequest(portfolioId, initialValue, rebalanceDays, lambdaTax, spreadBps,
                trigger));
    }

    @CacheEvict(cacheNames = CacheConfig.BACKTEST, allEntries = true)
    public void evictAll() {
        log.info("Backtest cache cleared");
    }
}
