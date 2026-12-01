package com.taxaware.rebalancer.portfolio;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.math.BigDecimal;
import java.time.OffsetDateTime;

@Entity
@Table(name = "portfolio")
public class Portfolio {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "owner_id", nullable = false)
    private Long ownerId;

    @Column(nullable = false)
    private String name;

    @Column(name = "benchmark_id", nullable = false)
    private Long benchmarkId;

    @Column(nullable = false)
    private BigDecimal cash;

    @Column(name = "tax_rate_st", nullable = false)
    private BigDecimal taxRateSt;

    @Column(name = "tax_rate_lt", nullable = false)
    private BigDecimal taxRateLt;

    @Column(name = "tlh_threshold_pct", nullable = false)
    private BigDecimal tlhThresholdPct;

    @Enumerated(EnumType.STRING)
    @Column(name = "lot_method", nullable = false)
    private LotMethod lotMethod;

    @Column(name = "created_at", insertable = false, updatable = false)
    private OffsetDateTime createdAt;

    /** Bumped by every trade (each one changes cash); proposals are checked against it on approval. */
    @Version
    @Column(nullable = false)
    private Long version;

    /** AES-GCM ciphertext (see FieldCipher); the clear account number is never stored. */
    @Column(name = "household_id", insertable = false, updatable = false)
    private Long householdId;

    @Enumerated(EnumType.STRING)
    @Column(name = "account_type", nullable = false, insertable = false, updatable = false)
    private AccountType accountType;

    @Enumerated(EnumType.STRING)
    @Column(name = "wash_sale_policy", nullable = false, insertable = false, updatable = false)
    private WashSalePolicy washSalePolicy;

    @Column(name = "account_number_enc")
    private String accountNumberEnc;

    protected Portfolio() {
    }

    public void setAccountNumberEnc(String ciphertext) {
        this.accountNumberEnc = ciphertext;
    }

    public void addCash(BigDecimal amount) {
        this.cash = this.cash.add(amount);
    }

    public Long getId() { return id; }
    public Long getVersion() { return version; }
    public Long getOwnerId() { return ownerId; }
    public String getName() { return name; }
    public Long getBenchmarkId() { return benchmarkId; }
    public BigDecimal getCash() { return cash; }
    public BigDecimal getTaxRateSt() { return taxRateSt; }
    public BigDecimal getTaxRateLt() { return taxRateLt; }
    public BigDecimal getTlhThresholdPct() { return tlhThresholdPct; }
    public LotMethod getLotMethod() { return lotMethod; }
    public OffsetDateTime getCreatedAt() { return createdAt; }
    public String getAccountNumberEnc() { return accountNumberEnc; }
    public Long getHouseholdId() { return householdId; }
    public AccountType getAccountType() { return accountType; }
    public WashSalePolicy getWashSalePolicy() { return washSalePolicy; }

    public enum AccountType { TAXABLE, IRA }

    public enum WashSalePolicy {
        /** Allow the trade; carry the disallowed loss into the replacement lot. */
        ADJUST,
        /** Refuse trades that would wash. */
        BLOCK
    }
}
