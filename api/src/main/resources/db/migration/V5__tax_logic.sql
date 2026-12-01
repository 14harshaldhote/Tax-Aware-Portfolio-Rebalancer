-- Tax logic: households, wash-sale basis adjustment, holding-period tacking, corporate actions.

-- ---------------------------------------------------------------- households and account types
-- The wash-sale rule applies to the taxpayer, not the account: a loss in one account is washed by a
-- purchase in any account of the same household (spouse, IRA included). Capital-loss netting and
-- the carryforward are per taxpayer too, so they are computed per household.
CREATE TABLE household (
    id   BIGSERIAL PRIMARY KEY,
    name VARCHAR(120) NOT NULL
);

ALTER TABLE portfolio ADD COLUMN household_id BIGINT REFERENCES household(id);
-- TAXABLE: gains and losses count. IRA: tax-deferred, so gains and losses inside it don't count,
-- and a wash sale whose replacement lands in the IRA loses the loss for good.
ALTER TABLE portfolio ADD COLUMN account_type VARCHAR(10) NOT NULL DEFAULT 'TAXABLE'
    CHECK (account_type IN ('TAXABLE', 'IRA'));
-- ADJUST: allow the trade and carry the disallowed loss into the replacement lot (what brokers do).
-- BLOCK: refuse trades that would wash (the old behaviour; a stricter house policy).
ALTER TABLE portfolio ADD COLUMN wash_sale_policy VARCHAR(10) NOT NULL DEFAULT 'ADJUST'
    CHECK (wash_sale_policy IN ('ADJUST', 'BLOCK'));
CREATE INDEX idx_portfolio_household ON portfolio (household_id);

-- One household per owner for existing portfolios.
INSERT INTO household (name)
SELECT DISTINCT u.email FROM portfolio p JOIN app_user u ON u.id = p.owner_id;
UPDATE portfolio p SET household_id = h.id
FROM app_user u, household h WHERE u.id = p.owner_id AND h.name = u.email;

-- A new portfolio without a household joins its owner's household, or starts one.
CREATE FUNCTION default_household() RETURNS trigger AS $$
DECLARE
    hid BIGINT;
BEGIN
    IF NEW.household_id IS NULL THEN
        SELECT household_id INTO hid FROM portfolio
        WHERE owner_id = NEW.owner_id AND household_id IS NOT NULL ORDER BY id LIMIT 1;
        IF hid IS NULL THEN
            INSERT INTO household (name) SELECT email FROM app_user WHERE id = NEW.owner_id RETURNING id INTO hid;
        END IF;
        NEW.household_id := hid;
    END IF;
    RETURN NEW;
END $$ LANGUAGE plpgsql;
CREATE TRIGGER portfolio_default_household BEFORE INSERT ON portfolio
    FOR EACH ROW EXECUTE FUNCTION default_household();

-- ---------------------------------------------------------------- lots
-- holding_since: when the holding period starts. Normally the purchase date, but a wash-sale
-- replacement inherits the sold shares' holding period, and merger/spin-off lots keep the original.
ALTER TABLE tax_lot ADD COLUMN holding_since DATE;
UPDATE tax_lot SET holding_since = acquired_on;
ALTER TABLE tax_lot ALTER COLUMN holding_since SET NOT NULL;
-- Shares of this lot already used as a wash-sale replacement (each share can replace only once).
ALTER TABLE tax_lot ADD COLUMN wash_matched_qty NUMERIC(18,6) NOT NULL DEFAULT 0 CHECK (wash_matched_qty >= 0);

-- Inserts that don't set holding_since (seed job, tests) get the purchase date.
CREATE FUNCTION default_holding_since() RETURNS trigger AS $$
BEGIN
    NEW.holding_since := COALESCE(NEW.holding_since, NEW.acquired_on);
    RETURN NEW;
END $$ LANGUAGE plpgsql;
CREATE TRIGGER tax_lot_holding_since BEFORE INSERT ON tax_lot
    FOR EACH ROW EXECUTE FUNCTION default_holding_since();

-- realized_gain stays the economic gain; disallowed_loss is the part of a loss the wash-sale rule
-- defers (positive number). Gain recognised for tax = realized_gain + disallowed_loss.
ALTER TABLE lot_closure ADD COLUMN disallowed_loss NUMERIC(18,2) NOT NULL DEFAULT 0 CHECK (disallowed_loss >= 0);
-- Loss shares of this closure already matched to a replacement purchase.
ALTER TABLE lot_closure ADD COLUMN wash_matched_qty NUMERIC(18,6) NOT NULL DEFAULT 0 CHECK (wash_matched_qty >= 0);

-- Every match of a loss sale to a replacement purchase: the paper trail for Form 8949 code "W".
CREATE TABLE wash_sale_event (
    id                 BIGSERIAL PRIMARY KEY,
    household_id       BIGINT        REFERENCES household(id),
    loss_closure_id    BIGINT        NOT NULL REFERENCES lot_closure(id),
    replacement_lot_id BIGINT        NOT NULL REFERENCES tax_lot(id),
    shares             NUMERIC(18,6) NOT NULL CHECK (shares > 0),
    disallowed_loss    NUMERIC(18,2) NOT NULL CHECK (disallowed_loss >= 0),
    -- true when the replacement is in an IRA: no basis to carry the loss into, so it is lost.
    permanent          BOOLEAN       NOT NULL DEFAULT false,
    created_at         TIMESTAMPTZ   NOT NULL DEFAULT now()
);
CREATE INDEX idx_wash_household ON wash_sale_event (household_id, id DESC);

-- ---------------------------------------------------------------- corporate actions
-- SPLIT          ratio = new shares per old share (4 for 4-for-1, 0.1 for 1-for-10); basis per share / ratio.
-- CASH_DIVIDEND  cash_per_share paid on open shares; income, not a capital gain.
-- STOCK_MERGER   old shares become ratio new_security shares; total basis and holding period carry over.
-- SPINOFF        holders get ratio new_security shares per share; basis_allocation of the parent's
--                basis moves to the new lots, holding period carries over.
CREATE TABLE corporate_action (
    id               BIGSERIAL PRIMARY KEY,
    security_id      BIGINT        NOT NULL REFERENCES security(id),
    kind             VARCHAR(20)   NOT NULL CHECK (kind IN ('SPLIT', 'CASH_DIVIDEND', 'STOCK_MERGER', 'SPINOFF')),
    ex_date          DATE          NOT NULL,
    ratio            NUMERIC(18,8) CHECK (ratio > 0),
    cash_per_share   NUMERIC(18,6) CHECK (cash_per_share > 0),
    new_security_id  BIGINT        REFERENCES security(id),
    basis_allocation NUMERIC(8,6)  CHECK (basis_allocation > 0 AND basis_allocation < 1),
    created_by       BIGINT        REFERENCES app_user(id),
    created_at       TIMESTAMPTZ   NOT NULL DEFAULT now(),
    UNIQUE (security_id, kind, ex_date),
    CHECK (kind <> 'SPLIT' OR ratio IS NOT NULL),
    CHECK (kind <> 'CASH_DIVIDEND' OR cash_per_share IS NOT NULL),
    CHECK (kind <> 'STOCK_MERGER' OR (ratio IS NOT NULL AND new_security_id IS NOT NULL)),
    CHECK (kind <> 'SPINOFF' OR (ratio IS NOT NULL AND new_security_id IS NOT NULL AND basis_allocation IS NOT NULL))
);

-- One row per portfolio an action was applied to; the primary key makes applying twice impossible.
CREATE TABLE corporate_action_application (
    action_id    BIGINT        NOT NULL REFERENCES corporate_action(id),
    portfolio_id BIGINT        NOT NULL REFERENCES portfolio(id),
    shares       NUMERIC(18,6) NOT NULL,
    cash_amount  NUMERIC(18,2) NOT NULL DEFAULT 0,
    applied_at   TIMESTAMPTZ   NOT NULL DEFAULT now(),
    PRIMARY KEY (action_id, portfolio_id)
);
