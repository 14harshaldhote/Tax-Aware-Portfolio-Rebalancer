package com.taxaware.rebalancer.signing;

/** What a signed record describes. */
public enum RecordKind {
    /** One booked buy or sell, with the lots it closed. */
    TRADE,
    /** A proposal's approval: who proposed it, who approved it and the trades it booked. */
    RUN_APPROVAL,
    /** A household's figures for one finished tax year, as handed to an accountant. */
    TAX_STATEMENT,
    /** The audit chain's last event and hash at a moment, so the chain can't be quietly rebuilt. */
    AUDIT_CHECKPOINT
}
