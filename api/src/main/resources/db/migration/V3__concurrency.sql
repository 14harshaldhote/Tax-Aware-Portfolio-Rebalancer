-- Concurrency controls between the Spring API and the quant worker, which both write to Postgres.

-- Optimistic version of a portfolio's holdings. Every trade changes cash, so JPA (@Version) bumps
-- this on every trade. A proposal records the version it was solved against; approval refuses a
-- proposal whose portfolio has traded since (it was optimised for holdings that no longer exist).
ALTER TABLE portfolio ADD COLUMN version BIGINT NOT NULL DEFAULT 0;
ALTER TABLE optimization_run ADD COLUMN based_on_version BIGINT;

-- Which worker owns a run, and since when. Claiming is one conditional UPDATE, so two workers that
-- receive the same message (Redis delivers at least once) cannot both solve it, and a run whose
-- worker died can be taken over once its claim is old.
ALTER TABLE optimization_run ADD COLUMN claimed_by VARCHAR(100);
ALTER TABLE optimization_run ADD COLUMN claimed_at TIMESTAMPTZ;

-- The sweeper looks for runs stuck in PENDING or RUNNING.
CREATE INDEX idx_run_open ON optimization_run (created_at) WHERE status IN ('PENDING', 'RUNNING');
