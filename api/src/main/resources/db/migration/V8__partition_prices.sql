-- Partition price_daily by year.
--
-- It is the one table that grows without limit: every security, every trading day. 3,000 securities
-- for 20 years is about 15 million rows. Range partitions by price_date mean:
--   * queries for a date range (a backtest window, "latest close") read only the years they need
--     (partition pruning), and each partition's indexes are small enough to stay in memory;
--   * old years can be detached and archived in one cheap step instead of a huge DELETE;
--   * the nightly load writes into one small, hot partition.
-- Nothing that reads or writes the table changes: the name, columns and primary key are the same.
-- The primary key must include the partition key, and (security_id, price_date) already does.

ALTER TABLE price_daily RENAME TO price_daily_unpartitioned;
ALTER INDEX price_daily_pkey RENAME TO price_daily_unpartitioned_pkey;
ALTER INDEX ix_price_date RENAME TO ix_price_date_unpartitioned;

CREATE TABLE price_daily (
    security_id BIGINT NOT NULL REFERENCES security(id),
    price_date  DATE   NOT NULL,
    close       NUMERIC(18,6) NOT NULL CHECK (close > 0),
    adj_close   NUMERIC(18,6) NOT NULL CHECK (adj_close > 0),  -- split/dividend adjusted: use for returns
    PRIMARY KEY (security_id, price_date)
) PARTITION BY RANGE (price_date);

-- One partition per year from 2000 to 2040. A row outside that range lands in the default
-- partition instead of failing; ops/runbook says to add the next decade's partitions well before 2040.
DO $$
BEGIN
    FOR y IN 2000..2040 LOOP
        EXECUTE format('CREATE TABLE price_daily_%s PARTITION OF price_daily FOR VALUES FROM (%L) TO (%L)',
                       y, make_date(y, 1, 1), make_date(y + 1, 1, 1));
    END LOOP;
END $$;
CREATE TABLE price_daily_default PARTITION OF price_daily DEFAULT;

-- Declared on the parent, created on every partition.
CREATE INDEX ix_price_date ON price_daily (price_date);

INSERT INTO price_daily (security_id, price_date, close, adj_close)
SELECT security_id, price_date, close, adj_close FROM price_daily_unpartitioned;

DROP TABLE price_daily_unpartitioned;
ANALYZE price_daily;
