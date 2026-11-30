-- Core schema for the tax-aware rebalancer.
-- Money and quantities are NUMERIC, never floating point: tax reports must not drift by rounding.

CREATE TABLE app_user (
    id            BIGSERIAL PRIMARY KEY,
    email         VARCHAR(255) NOT NULL UNIQUE,
    password_hash VARCHAR(100) NOT NULL,
    role          VARCHAR(20)  NOT NULL DEFAULT 'USER',
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE TABLE benchmark (
    id   BIGSERIAL PRIMARY KEY,
    code VARCHAR(30)  NOT NULL UNIQUE,
    name VARCHAR(120) NOT NULL
);

CREATE TABLE security (
    id       BIGSERIAL PRIMARY KEY,
    ticker   VARCHAR(12)  NOT NULL UNIQUE,
    name     VARCHAR(120) NOT NULL,
    sector   VARCHAR(60)  NOT NULL,
    -- Securities the IRS may treat as "substantially identical" share a group (e.g. GOOG and GOOGL).
    wash_sale_group VARCHAR(30)
);

CREATE TABLE benchmark_weight (
    benchmark_id BIGINT NOT NULL REFERENCES benchmark(id),
    security_id  BIGINT NOT NULL REFERENCES security(id),
    as_of        DATE   NOT NULL,
    weight       NUMERIC(12,10) NOT NULL CHECK (weight >= 0 AND weight <= 1),
    PRIMARY KEY (benchmark_id, security_id, as_of)
);

CREATE TABLE price_daily (
    security_id BIGINT NOT NULL REFERENCES security(id),
    price_date  DATE   NOT NULL,
    close       NUMERIC(18,6) NOT NULL CHECK (close > 0),
    adj_close   NUMERIC(18,6) NOT NULL CHECK (adj_close > 0),  -- split/dividend adjusted: use for returns
    PRIMARY KEY (security_id, price_date)
);
CREATE INDEX ix_price_date ON price_daily (price_date);

CREATE TABLE portfolio (
    id                BIGSERIAL PRIMARY KEY,
    owner_id          BIGINT       NOT NULL REFERENCES app_user(id),
    name              VARCHAR(120) NOT NULL,
    benchmark_id      BIGINT       NOT NULL REFERENCES benchmark(id),
    cash              NUMERIC(18,2) NOT NULL DEFAULT 0,
    tax_rate_st       NUMERIC(5,4) NOT NULL DEFAULT 0.3700,   -- short-term: held 365 days or less
    tax_rate_lt       NUMERIC(5,4) NOT NULL DEFAULT 0.2000,   -- long-term: held more than 365 days
    tlh_threshold_pct NUMERIC(5,4) NOT NULL DEFAULT 0.0500,   -- harvest a lot when its loss is at least 5%
    lot_method        VARCHAR(10)  NOT NULL DEFAULT 'HIFO' CHECK (lot_method IN ('FIFO', 'HIFO')),
    created_at        TIMESTAMPTZ  NOT NULL DEFAULT now()
);

-- One purchase still (partly) held. A sell reduces open_qty; lot_closure records the detail.
CREATE TABLE tax_lot (
    id                   BIGSERIAL PRIMARY KEY,
    portfolio_id         BIGINT NOT NULL REFERENCES portfolio(id),
    security_id          BIGINT NOT NULL REFERENCES security(id),
    acquired_on          DATE   NOT NULL,
    quantity             NUMERIC(18,6) NOT NULL CHECK (quantity > 0),
    open_qty             NUMERIC(18,6) NOT NULL CHECK (open_qty >= 0),
    cost_basis_per_share NUMERIC(18,6) NOT NULL CHECK (cost_basis_per_share >= 0),
    closed_on            DATE,
    CHECK (open_qty <= quantity)
);
-- Keeps "open lots for this stock" fast even after years of closed lots pile up.
CREATE INDEX ix_lot_open ON tax_lot (portfolio_id, security_id) WHERE open_qty > 0;

CREATE TABLE optimization_run (
    id                    BIGSERIAL PRIMARY KEY,
    portfolio_id          BIGINT      NOT NULL REFERENCES portfolio(id),
    kind                  VARCHAR(20) NOT NULL DEFAULT 'REBALANCE' CHECK (kind IN ('REBALANCE', 'HARVEST', 'TRANSITION')),
    status                VARCHAR(20) NOT NULL DEFAULT 'PENDING'
                          CHECK (status IN ('PENDING', 'RUNNING', 'COMPLETED', 'FAILED', 'APPROVED', 'REJECTED')),
    lambda_tax            NUMERIC(12,6),
    params                JSONB,
    tracking_error_before NUMERIC(12,8),
    tracking_error_after  NUMERIC(12,8),
    est_tax_cost          NUMERIC(18,2),
    est_tax_saved         NUMERIC(18,2),
    result                JSONB,        -- proposed trades, filled by the quant engine
    error                 TEXT,
    created_at            TIMESTAMPTZ NOT NULL DEFAULT now(),
    completed_at          TIMESTAMPTZ
);

CREATE TABLE trade (
    id           BIGSERIAL PRIMARY KEY,
    portfolio_id BIGINT      NOT NULL REFERENCES portfolio(id),
    security_id  BIGINT      NOT NULL REFERENCES security(id),
    side         VARCHAR(4)  NOT NULL CHECK (side IN ('BUY', 'SELL')),
    quantity     NUMERIC(18,6) NOT NULL CHECK (quantity > 0),
    price        NUMERIC(18,6) NOT NULL CHECK (price > 0),
    trade_date   DATE        NOT NULL,
    reason       VARCHAR(20) NOT NULL CHECK (reason IN ('INITIAL', 'REBALANCE', 'HARVEST', 'REPLACE', 'TRANSITION', 'MANUAL')),
    run_id       BIGINT REFERENCES optimization_run(id),
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now()
);
-- Wash-sale checks ask "was this security bought within 30 days of date X?"
CREATE INDEX ix_trade_wash ON trade (portfolio_id, security_id, trade_date) WHERE side = 'BUY';

-- Which lots a sell consumed. This is the audit trail, and what makes FIFO vs HIFO switchable.
CREATE TABLE lot_closure (
    id                   BIGSERIAL PRIMARY KEY,
    trade_id             BIGINT NOT NULL REFERENCES trade(id),
    lot_id               BIGINT NOT NULL REFERENCES tax_lot(id),
    quantity             NUMERIC(18,6) NOT NULL CHECK (quantity > 0),
    cost_basis_per_share NUMERIC(18,6) NOT NULL,
    proceeds_per_share   NUMERIC(18,6) NOT NULL,
    realized_gain        NUMERIC(18,2) NOT NULL,
    term                 VARCHAR(2)    NOT NULL CHECK (term IN ('ST', 'LT'))
);
CREATE INDEX ix_closure_trade ON lot_closure (trade_id);

-- Securities a portfolio may not buy until a date (31 days after a loss sale: wash-sale protection).
CREATE TABLE restricted_security (
    portfolio_id BIGINT      NOT NULL REFERENCES portfolio(id),
    security_id  BIGINT      NOT NULL REFERENCES security(id),
    until_date   DATE        NOT NULL,
    reason       VARCHAR(40) NOT NULL DEFAULT 'WASH_SALE',
    PRIMARY KEY (portfolio_id, security_id)
);
