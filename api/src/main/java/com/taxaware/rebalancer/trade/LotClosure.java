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

    public Long getId() { return id; }
    public Trade getTrade() { return trade; }
    public TaxLot getLot() { return lot; }
    public BigDecimal getQuantity() { return quantity; }
    public BigDecimal getCostBasisPerShare() { return costBasisPerShare; }
    public BigDecimal getProceedsPerShare() { return proceedsPerShare; }
    public BigDecimal getRealizedGain() { return realizedGain; }
    public TaxTerm getTerm() { return term; }
}
