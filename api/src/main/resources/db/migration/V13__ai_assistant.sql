-- Plain-words help from Claude: every question and answer is kept, and a proposal's explanation is a
-- draft until someone with approval rights signs it off. Clients only ever see approved explanations.

-- One row per call, Claude or the built-in template, so anyone can see what was asked and what came back.
CREATE TABLE ai_log (
    id           BIGSERIAL PRIMARY KEY,
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    actor_id     BIGINT,
    portfolio_id BIGINT,
    feature      VARCHAR(20)  NOT NULL CHECK (feature IN ('EXPLAIN_RUN', 'TAX_LETTER', 'ASK')),
    subject      VARCHAR(80)  NOT NULL,           -- "run:7", "tax:2025", "ask"
    source       VARCHAR(10)  NOT NULL CHECK (source IN ('CLAUDE', 'TEMPLATE')),
    model        VARCHAR(60),
    prompt       TEXT         NOT NULL,           -- the instructions and the data exactly as sent
    answer       TEXT         NOT NULL,           -- what was shown
    claude_answer TEXT,                           -- what Claude wrote, when it was held back
    unchecked_numbers TEXT,                       -- numbers in Claude's answer that are not in the data
    note         VARCHAR(200)                     -- why the template was used, if it was
);
CREATE INDEX ai_log_portfolio ON ai_log (portfolio_id, created_at DESC);

CREATE TABLE ai_note (
    id           BIGSERIAL PRIMARY KEY,
    run_id       BIGINT       NOT NULL REFERENCES optimization_run (id),
    portfolio_id BIGINT       NOT NULL,
    text         TEXT         NOT NULL,
    source       VARCHAR(10)  NOT NULL CHECK (source IN ('CLAUDE', 'TEMPLATE')),
    status       VARCHAR(10)  NOT NULL CHECK (status IN ('DRAFT', 'APPROVED')),
    edited       BOOLEAN      NOT NULL DEFAULT false,
    log_id       BIGINT       REFERENCES ai_log (id),
    created_by   BIGINT       NOT NULL,
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    approved_by  BIGINT,
    approved_at  TIMESTAMPTZ,
    CHECK ((status = 'APPROVED') = (approved_by IS NOT NULL))
);
CREATE INDEX ai_note_run ON ai_note (run_id, id DESC);
