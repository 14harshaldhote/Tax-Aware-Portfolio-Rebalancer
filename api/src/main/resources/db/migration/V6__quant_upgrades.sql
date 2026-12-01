-- Quant upgrades: delisted securities (for survivorship-free backtests) and per-portfolio exclusions.

-- The last day a security traded. A backtest sells it on this day instead of pretending it survived.
ALTER TABLE security ADD COLUMN delisted_on DATE;

-- Names a client won't hold (ESG screens, employer stock, personal restrictions). The optimizer never
-- buys them and drops them from the benchmark it tracks; existing holdings are wound down, not dumped.
CREATE TABLE portfolio_exclusion (
    portfolio_id BIGINT      NOT NULL REFERENCES portfolio(id) ON DELETE CASCADE,
    security_id  BIGINT      NOT NULL REFERENCES security(id),
    reason       VARCHAR(60) NOT NULL DEFAULT 'ESG',
    created_by   BIGINT REFERENCES app_user(id),
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (portfolio_id, security_id)
);
