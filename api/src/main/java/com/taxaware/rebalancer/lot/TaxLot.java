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
import java.math.RoundingMode;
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

    /** Start of the holding period: the purchase date, or earlier for a wash-sale replacement or reorg lot. */
    @Column(name = "holding_since", nullable = false)
    private LocalDate holdingSince;

    /** Shares already used as a wash-sale replacement. Matched lots are split off whole, so this is 0 or quantity. */
    @Column(name = "wash_matched_qty", nullable = false)
    private BigDecimal washMatchedQty = BigDecimal.ZERO;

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
        this.holdingSince = acquiredOn;
    }

    /** A lot that carries an earlier holding period (merger or spin-off shares). */
    public TaxLot(Long portfolioId, Instrument instrument, LocalDate acquiredOn, LocalDate holdingSince,
                  BigDecimal quantity, BigDecimal costBasisPerShare) {
        this(portfolioId, instrument, acquiredOn, quantity, costBasisPerShare);
        this.holdingSince = holdingSince;
    }

    /**
     * Move {@code qty} open shares into a new lot with the same purchase date, basis and holding
     * period, so a wash-sale adjustment can apply to exactly the replacement shares. The caller saves it.
     */
    public TaxLot splitOff(BigDecimal qty) {
        if (qty.signum() <= 0 || qty.compareTo(openQty) >= 0) {
            throw new BusinessRuleException("Cannot split " + qty + " shares off lot " + id + " with " + openQty + " open");
        }
        quantity = quantity.subtract(qty);
        openQty = openQty.subtract(qty);
        TaxLot part = new TaxLot(portfolioId, instrument, acquiredOn, holdingSince, qty, costBasisPerShare);
        return part;
    }

    /**
     * This lot replaces shares sold at a loss: the disallowed loss per share is added to its basis
     * and the sold shares' holding period is tacked on (IRC 1091(d), 1223(3)).
     */
    public void absorbWashSale(BigDecimal disallowedPerShare, LocalDate tackedHoldingSince) {
        costBasisPerShare = costBasisPerShare.add(disallowedPerShare).setScale(6, RoundingMode.HALF_EVEN);
        if (tackedHoldingSince.isBefore(holdingSince)) {
            holdingSince = tackedHoldingSince;
        }
        washMatchedQty = quantity;
    }

    /** Used as a replacement, but with no basis adjustment (the replacement is in an IRA). */
    public void markWashMatched() {
        washMatchedQty = quantity;
    }

    public boolean availableAsReplacement() {
        return washMatchedQty.signum() == 0 && isOpen();
    }

    /** Stock split: ratio new shares per old share; total basis unchanged. */
    public void applySplit(BigDecimal ratio) {
        quantity = quantity.multiply(ratio).setScale(6, RoundingMode.HALF_EVEN);
        openQty = openQty.multiply(ratio).setScale(6, RoundingMode.HALF_EVEN);
        washMatchedQty = washMatchedQty.multiply(ratio).setScale(6, RoundingMode.HALF_EVEN);
        costBasisPerShare = costBasisPerShare.divide(ratio, 6, RoundingMode.HALF_EVEN);
    }

    /** Spin-off: the parent keeps (1 - fraction) of its basis. */
    public void keepBasisFraction(BigDecimal fraction) {
        costBasisPerShare = costBasisPerShare.multiply(fraction).setScale(6, RoundingMode.HALF_EVEN);
    }

    /** Stock merger: the shares are exchanged, not sold, so no gain is realised; the lot just ends. */
    public void exchangeOut(LocalDate date) {
        openQty = BigDecimal.ZERO;
        closedOn = date;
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
    public LocalDate getHoldingSince() { return holdingSince; }
    public BigDecimal getWashMatchedQty() { return washMatchedQty; }
}
