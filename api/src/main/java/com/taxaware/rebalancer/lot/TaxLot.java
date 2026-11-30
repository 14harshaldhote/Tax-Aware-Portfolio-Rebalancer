package com.taxaware.rebalancer.lot;

import com.taxaware.rebalancer.common.BusinessRuleException;
import com.taxaware.rebalancer.instrument.Instrument;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.LocalDate;

/** One purchase of a stock. A sell reduces {@code openQty}; the lot closes when it reaches zero. */
@Entity
@Table(name = "tax_lot")
public class TaxLot {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "portfolio_id", nullable = false)
    private Long portfolioId;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "security_id")
    private Instrument instrument;

    @Column(name = "acquired_on", nullable = false)
    private LocalDate acquiredOn;

    @Column(nullable = false)
    private BigDecimal quantity;

    @Column(name = "open_qty", nullable = false)
    private BigDecimal openQty;

    @Column(name = "cost_basis_per_share", nullable = false)
    private BigDecimal costBasisPerShare;

    @Column(name = "closed_on")
    private LocalDate closedOn;

    protected TaxLot() {
    }

    public TaxLot(Long portfolioId, Instrument instrument, LocalDate acquiredOn, BigDecimal quantity,
                  BigDecimal costBasisPerShare) {
        this.portfolioId = portfolioId;
        this.instrument = instrument;
        this.acquiredOn = acquiredOn;
        this.quantity = quantity;
        this.openQty = quantity;
        this.costBasisPerShare = costBasisPerShare;
    }

    /** Sell {@code qty} shares out of this lot on {@code date}. */
    public void consume(BigDecimal qty, LocalDate date) {
        if (qty.signum() <= 0 || qty.compareTo(openQty) > 0) {
            throw new BusinessRuleException("Cannot consume " + qty + " from lot " + id + " with " + openQty + " open");
        }
        openQty = openQty.subtract(qty);
        if (openQty.signum() == 0) {
            closedOn = date;
        }
    }

    public boolean isOpen() {
        return openQty.signum() > 0;
    }

    public Long getId() { return id; }
    public Long getPortfolioId() { return portfolioId; }
    public Instrument getInstrument() { return instrument; }
    public LocalDate getAcquiredOn() { return acquiredOn; }
    public BigDecimal getQuantity() { return quantity; }
    public BigDecimal getOpenQty() { return openQty; }
    public BigDecimal getCostBasisPerShare() { return costBasisPerShare; }
    public LocalDate getClosedOn() { return closedOn; }
}
