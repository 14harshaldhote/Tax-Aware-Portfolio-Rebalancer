package com.taxaware.rebalancer.trade;

import com.taxaware.rebalancer.instrument.Instrument;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;

@Entity
@Table(name = "trade")
public class Trade {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "portfolio_id", nullable = false)
    private Long portfolioId;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "security_id")
    private Instrument instrument;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private TradeSide side;

    @Column(nullable = false)
    private BigDecimal quantity;

    @Column(nullable = false)
    private BigDecimal price;

    @Column(name = "trade_date", nullable = false)
    private LocalDate tradeDate;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private TradeReason reason;

    @Column(name = "run_id")
    private Long runId;

    /** Who placed it (null for system jobs). Kept with the trade for the audit trail. */
    @Column(name = "executed_by", updatable = false)
    private Long executedBy;

    @Column(name = "created_at", insertable = false, updatable = false)
    private OffsetDateTime createdAt;

    /** Booked through the API, so it must have a signed record (imported rows default to false). */
    @Column(name = "record_required", nullable = false, updatable = false)
    private boolean recordRequired = true;

    protected Trade() {
    }

    public Trade(Long portfolioId, Instrument instrument, TradeSide side, BigDecimal quantity, BigDecimal price,
                 LocalDate tradeDate, TradeReason reason, Long runId) {
        this.portfolioId = portfolioId;
        this.instrument = instrument;
        this.side = side;
        this.quantity = quantity;
        this.price = price;
        this.tradeDate = tradeDate;
        this.reason = reason;
        this.runId = runId;
        this.executedBy = com.taxaware.rebalancer.security.CurrentUser.find()
                .map(com.taxaware.rebalancer.security.CurrentUser::id).orElse(null);
    }

    public Long getId() { return id; }
    public Long getPortfolioId() { return portfolioId; }
    public Instrument getInstrument() { return instrument; }
    public TradeSide getSide() { return side; }
    public BigDecimal getQuantity() { return quantity; }
    public BigDecimal getPrice() { return price; }
    public LocalDate getTradeDate() { return tradeDate; }
    public TradeReason getReason() { return reason; }
    public Long getRunId() { return runId; }
    public Long getExecutedBy() { return executedBy; }
}
