-- PR D: scale and resilience.

-- Transactional outbox. An event is written in the same transaction as the change it announces, so
-- "the run was saved but its message was lost" can't happen: either both commit or neither does.
-- OutboxRelay publishes unpublished rows to Redis and stamps published_at. Delivery is at least
-- once, so consumers stay idempotent (the worker's claim on the run row).
CREATE TABLE outbox_event (
    id           BIGSERIAL PRIMARY KEY,
    stream       VARCHAR(100) NOT NULL,
    payload      JSONB        NOT NULL,
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    published_at TIMESTAMPTZ,
    attempts     INT          NOT NULL DEFAULT 0,
    last_error   TEXT
);
-- The relay only ever looks for unpublished rows: a partial index stays tiny however big the table gets.
CREATE INDEX ix_outbox_unpublished ON outbox_event (id) WHERE published_at IS NULL;

-- ShedLock: a row per scheduled job. Whoever updates lock_until first runs the job; other API
-- instances skip that tick. Times come from the database clock, so instance clocks can't disagree.
CREATE TABLE shedlock (
    name       VARCHAR(64)  PRIMARY KEY,
    lock_until TIMESTAMPTZ  NOT NULL,
    locked_at  TIMESTAMPTZ  NOT NULL,
    locked_by  VARCHAR(255) NOT NULL
);

-- One row per run of a batch job (the nightly rebalance review), for operators and the audit trail.
CREATE TABLE batch_run (
    id                BIGSERIAL PRIMARY KEY,
    job               VARCHAR(64) NOT NULL,
    status            VARCHAR(16) NOT NULL CHECK (status IN ('RUNNING', 'COMPLETED', 'SKIPPED', 'FAILED')),
    started_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
    finished_at       TIMESTAMPTZ,
    triggered_by      BIGINT REFERENCES app_user(id),
    portfolios_seen   INT NOT NULL DEFAULT 0,
    proposals_created INT NOT NULL DEFAULT 0,
    skipped           INT NOT NULL DEFAULT 0,
    failed            INT NOT NULL DEFAULT 0,
    detail            TEXT
);
CREATE INDEX ix_batch_run_job ON batch_run (job, id DESC);

