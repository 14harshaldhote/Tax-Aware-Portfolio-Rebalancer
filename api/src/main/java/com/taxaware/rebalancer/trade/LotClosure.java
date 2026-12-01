package com.taxaware.rebalancer.trade;

import com.taxaware.rebalancer.lot.TaxLot;
import com.taxaware.rebalancer.lot.TaxTerm;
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

/** The audit trail of a sell: which lot, how many shares, and the gain realised on that slice. */
@Entity
@Table(name = "lot_closure")
public class LotClosure {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "trade_id")
    private Trade trade;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "lot_id")
    private TaxLot lot;

    @Column(nullable = false)
    private BigDecimal quantity;

    @Column(name = "cost_basis_per_share", nullable = false)
    private BigDecimal costBasisPerShare;

    @Column(name = "proceeds_per_share", nullable = false)
    private BigDecimal proceedsPerShare;

    @Column(name = "realized_gain", nullable = false)
    private BigDecimal realizedGain;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private TaxTerm term;

    /** Part of the loss deferred by the wash-sale rule (positive). Recognised gain = realizedGain + this. */
    @Column(name = "disallowed_loss", nullable = false)
    private BigDecimal disallowedLoss = BigDecimal.ZERO;

    /** Loss shares already matched to a replacement purchase. */
    @Column(name = "wash_matched_qty", nullable = false)
    private BigDecimal washMatchedQty = BigDecimal.ZERO;

    protected LotClosure() {
    }

    public LotClosure(Trade trade, TaxLot lot, BigDecimal quantity, BigDecimal proceedsPerShare,
                      BigDecimal realizedGain, TaxTerm term) {
        this.trade = trade;
        this.lot = lot;
        this.quantity = quantity;
        this.costBasisPerShare = lot.getCostBasisPerShare();
        this.proceedsPerShare = proceedsPerShare;
        this.realizedGain = realizedGain;
        this.term = term;
    }

    /** {@code shares} of this loss were washed by a replacement; {@code amount} of the loss is deferred. */
    public void disallow(BigDecimal shares, BigDecimal amount) {
        washMatchedQty = washMatchedQty.add(shares);
        disallowedLoss = disallowedLoss.add(amount);
    }

    /** Loss shares not yet matched to a replacement. Zero for a gain. */
    public BigDecimal unmatchedLossShares() {
        return realizedGain.signum() < 0 ? quantity.subtract(washMatchedQty) : BigDecimal.ZERO;
    }

    /** Loss per share as a positive number (zero for a gain). */
    public BigDecimal lossPerShare() {
        return realizedGain.signum() < 0
                ? realizedGain.negate().divide(quantity, 6, java.math.RoundingMode.HALF_EVEN) : BigDecimal.ZERO;
    }

    public BigDecimal recognizedGain() {
        return realizedGain.add(disallowedLoss);
    }

    public Long getId() { return id; }
    public BigDecimal getDisallowedLoss() { return disallowedLoss; }
    public BigDecimal getWashMatchedQty() { return washMatchedQty; }
    public Trade getTrade() { return trade; }
    public TaxLot getLot() { return lot; }
    public BigDecimal getQuantity() { return quantity; }
    public BigDecimal getCostBasisPerShare() { return costBasisPerShare; }
    public BigDecimal getProceedsPerShare() { return proceedsPerShare; }
    public BigDecimal getRealizedGain() { return realizedGain; }
    public TaxTerm getTerm() { return term; }
}
