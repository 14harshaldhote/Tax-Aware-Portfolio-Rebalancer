package com.taxaware.rebalancer.optimization;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import org.hibernate.annotations.DynamicUpdate;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * One optimisation proposal. Spring creates it, the quant engine fills in the result, a person
 * approves or rejects it. Approval is what turns a proposal into trades.
 *
 * <p>The quant worker writes this row too (status, result, claim columns). {@code @DynamicUpdate}
 * makes Hibernate write only the columns Spring changed, so it can never overwrite the worker's
 * result with stale values it loaded earlier. The claim columns are not mapped at all.
 */
@Entity
@DynamicUpdate
@Table(name = "optimization_run")
public class OptimizationRun {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "portfolio_id", nullable = false)
    private Long portfolioId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private RunKind kind;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private RunStatus status;

    @Column(name = "lambda_tax")
    private BigDecimal lambdaTax;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(columnDefinition = "jsonb")
    private String params;

    @Column(name = "tracking_error_before")
    private BigDecimal trackingErrorBefore;

    @Column(name = "tracking_error_after")
    private BigDecimal trackingErrorAfter;

    @Column(name = "est_tax_cost")
    private BigDecimal estTaxCost;

    @Column(name = "est_tax_saved")
    private BigDecimal estTaxSaved;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(columnDefinition = "jsonb")
    private String result;

    private String error;

    /** The quant engine's signed envelope for the result, its ML-DSA signature and key id (V12). */
    @Column(name = "result_signed", updatable = false, insertable = false)
    private byte[] resultSigned;

    @Column(name = "result_signature", updatable = false, insertable = false)
    private byte[] resultSignature;

    @Column(name = "result_key_id", updatable = false, insertable = false)
    private String resultKeyId;

    @Column(name = "created_at", insertable = false, updatable = false)
    private OffsetDateTime createdAt;

    @Column(name = "completed_at")
    private OffsetDateTime completedAt;

    @Column(name = "based_on_version", updatable = false, insertable = false)
    private Long basedOnVersion;

    /** Maker: who asked for the proposal. */
    @Column(name = "created_by", updatable = false)
    private Long createdBy;

    /** Checker: who approved or rejected it. The database refuses decided_by = created_by. */
    @Column(name = "decided_by")
    private Long decidedBy;

    @Column(name = "decided_at")
    private OffsetDateTime decidedAt;

    protected OptimizationRun() {
    }

    public OptimizationRun(Long portfolioId, RunKind kind, BigDecimal lambdaTax, String params, Long createdBy) {
        this(portfolioId, kind, lambdaTax, params);
        this.createdBy = createdBy;
    }

    public OptimizationRun(Long portfolioId, RunKind kind, BigDecimal lambdaTax, String params) {
        this.portfolioId = portfolioId;
        this.kind = kind;
        this.status = RunStatus.PENDING;
        this.lambdaTax = lambdaTax;
        this.params = params;
    }

    public void markRunning() {
        this.status = RunStatus.RUNNING;
    }

    public void markFailed(String message) {
        this.status = RunStatus.FAILED;
        this.error = message;
        this.completedAt = OffsetDateTime.now();
    }

    public void markDecided(RunStatus decision, Long decidedBy) {
        this.status = decision;
        this.decidedBy = decidedBy;
        this.decidedAt = OffsetDateTime.now();
    }

    public Long getId() { return id; }
    public Long getPortfolioId() { return portfolioId; }
    public Long getBasedOnVersion() { return basedOnVersion; }
    public RunKind getKind() { return kind; }
    public RunStatus getStatus() { return status; }
    public BigDecimal getLambdaTax() { return lambdaTax; }
    public String getParams() { return params; }
    public BigDecimal getTrackingErrorBefore() { return trackingErrorBefore; }
    public BigDecimal getTrackingErrorAfter() { return trackingErrorAfter; }
    public BigDecimal getEstTaxCost() { return estTaxCost; }
    public BigDecimal getEstTaxSaved() { return estTaxSaved; }
    public String getResult() { return result; }

    public byte[] getResultSigned() { return resultSigned == null ? null : resultSigned.clone(); }

    public byte[] getResultSignature() { return resultSignature == null ? null : resultSignature.clone(); }

    public String getResultKeyId() { return resultKeyId; }
    public String getError() { return error; }
    public OffsetDateTime getCreatedAt() { return createdAt; }
    public OffsetDateTime getCompletedAt() { return completedAt; }
    public Long getCreatedBy() { return createdBy; }
    public Long getDecidedBy() { return decidedBy; }
    public OffsetDateTime getDecidedAt() { return decidedAt; }
}
