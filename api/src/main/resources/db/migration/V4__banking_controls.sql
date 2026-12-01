-- Banking controls: roles, portfolio membership, maker-checker, audit trail, idempotency,
-- refresh tokens and an encrypted client field.

-- ---------------------------------------------------------------- roles
-- A user can hold several roles; they travel in the JWT "roles" claim.
--   CLIENT    owns portfolios: view, propose, trade manually
--   ADVISOR   manages clients' portfolios: view, propose, trade manually
--   APPROVER  the "checker": approves or rejects proposals made by someone else
--   VIEWER    read-only (e.g. auditors, relationship managers)
--   ADMIN     everything, on every portfolio
CREATE TABLE user_role (
    user_id BIGINT      NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
    role    VARCHAR(20) NOT NULL CHECK (role IN ('CLIENT', 'ADVISOR', 'APPROVER', 'VIEWER', 'ADMIN')),
    PRIMARY KEY (user_id, role)
);
INSERT INTO user_role (user_id, role)
SELECT id, CASE role WHEN 'ADMIN' THEN 'ADMIN' ELSE 'CLIENT' END FROM app_user;
ALTER TABLE app_user DROP COLUMN role;

-- Which portfolios a user may see at all (roles say what they may do there).
CREATE TABLE portfolio_member (
    portfolio_id BIGINT NOT NULL REFERENCES portfolio(id) ON DELETE CASCADE,
    user_id      BIGINT NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
    PRIMARY KEY (portfolio_id, user_id)
);
CREATE INDEX idx_member_user ON portfolio_member (user_id);
INSERT INTO portfolio_member (portfolio_id, user_id) SELECT id, owner_id FROM portfolio;

-- Every new portfolio's owner is a member automatically, whoever inserts it (API or seed job).
CREATE FUNCTION add_owner_member() RETURNS trigger AS $$
BEGIN
    INSERT INTO portfolio_member (portfolio_id, user_id) VALUES (NEW.id, NEW.owner_id) ON CONFLICT DO NOTHING;
    RETURN NEW;
END $$ LANGUAGE plpgsql;
CREATE TRIGGER portfolio_owner_member AFTER INSERT ON portfolio FOR EACH ROW EXECUTE FUNCTION add_owner_member();

-- Demo staff, all with password demo1234. The advisor and approver can see every portfolio.
INSERT INTO app_user (email, password_hash) VALUES
    ('advisor@rebalancer.local',  '$2a$10$F1B/N33j/3MYfum4esJGjOCUeBe.KHy.RwkXzRESNYmjvQ2cufCdy'),
    ('approver@rebalancer.local', '$2a$10$F1B/N33j/3MYfum4esJGjOCUeBe.KHy.RwkXzRESNYmjvQ2cufCdy'),
    ('viewer@rebalancer.local',   '$2a$10$F1B/N33j/3MYfum4esJGjOCUeBe.KHy.RwkXzRESNYmjvQ2cufCdy'),
    ('admin@rebalancer.local',    '$2a$10$F1B/N33j/3MYfum4esJGjOCUeBe.KHy.RwkXzRESNYmjvQ2cufCdy');
INSERT INTO user_role (user_id, role)
SELECT id, upper(split_part(email, '@', 1)) FROM app_user
WHERE email IN ('advisor@rebalancer.local', 'approver@rebalancer.local', 'viewer@rebalancer.local',
                'admin@rebalancer.local');

-- Staff (advisor, approver, viewer) cover every portfolio, now and later.
CREATE FUNCTION add_staff_members() RETURNS trigger AS $$
BEGIN
    INSERT INTO portfolio_member (portfolio_id, user_id)
    SELECT NEW.id, u.id FROM app_user u
    WHERE u.email IN ('advisor@rebalancer.local', 'approver@rebalancer.local', 'viewer@rebalancer.local')
    ON CONFLICT DO NOTHING;
    RETURN NEW;
END $$ LANGUAGE plpgsql;
CREATE TRIGGER portfolio_staff_members AFTER INSERT ON portfolio FOR EACH ROW EXECUTE FUNCTION add_staff_members();
INSERT INTO portfolio_member (portfolio_id, user_id)
SELECT p.id, u.id FROM portfolio p CROSS JOIN app_user u
WHERE u.email IN ('advisor@rebalancer.local', 'approver@rebalancer.local', 'viewer@rebalancer.local')
ON CONFLICT DO NOTHING;

-- ---------------------------------------------------------------- maker-checker
-- Who made a proposal and who decided it. The database itself refuses a self-approval, so the
-- rule holds even if a bug (or a direct SQL session) gets past the service layer.
ALTER TABLE optimization_run ADD COLUMN created_by BIGINT REFERENCES app_user(id);
ALTER TABLE optimization_run ADD COLUMN decided_by BIGINT REFERENCES app_user(id);
ALTER TABLE optimization_run ADD COLUMN decided_at TIMESTAMPTZ;
ALTER TABLE optimization_run ADD CONSTRAINT run_four_eyes
    CHECK (decided_by IS NULL OR created_by IS NULL OR decided_by <> created_by);
ALTER TABLE trade ADD COLUMN executed_by BIGINT REFERENCES app_user(id);

-- ---------------------------------------------------------------- audit trail
-- Append-only and hash-chained: each row stores the SHA-256 of its content plus the previous
-- row's hash, so editing or deleting a past row breaks every hash after it (tamper-evident).
-- The trigger below also refuses UPDATE and DELETE outright.
CREATE TABLE audit_event (
    id           BIGSERIAL PRIMARY KEY,
    occurred_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    actor_id     BIGINT,
    actor_email  VARCHAR(255),
    action       VARCHAR(50)  NOT NULL,
    entity_type  VARCHAR(50),
    entity_id    BIGINT,
    portfolio_id BIGINT,
    details      JSONB        NOT NULL DEFAULT '{}'::jsonb,
    prev_hash    CHAR(64)     NOT NULL,
    hash         CHAR(64)     NOT NULL
);
CREATE INDEX idx_audit_portfolio ON audit_event (portfolio_id, id DESC);

CREATE FUNCTION audit_is_append_only() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'audit_event is append-only';
END $$ LANGUAGE plpgsql;
CREATE TRIGGER audit_no_update BEFORE UPDATE OR DELETE ON audit_event
    FOR EACH ROW EXECUTE FUNCTION audit_is_append_only();

-- ---------------------------------------------------------------- idempotency keys
-- A client that retries a POST (timeout, flaky network) sends the same Idempotency-Key; the API
-- replays the first response instead of trading twice.
CREATE TABLE idempotency_key (
    user_id         BIGINT      NOT NULL,
    idem_key        VARCHAR(100) NOT NULL,
    request_hash    CHAR(64)    NOT NULL,
    status          VARCHAR(12) NOT NULL CHECK (status IN ('IN_PROGRESS', 'DONE')),
    response_status INT,
    response_body   TEXT,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (user_id, idem_key)
);

-- ---------------------------------------------------------------- refresh tokens
-- Access tokens (JWT) are short-lived; a refresh token (opaque, stored only as a hash) gets a new
-- one. Each use rotates it. Using an already-rotated token means it was stolen, so the whole
-- family is revoked.
CREATE TABLE refresh_token (
    id          BIGSERIAL PRIMARY KEY,
    user_id     BIGINT      NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
    family_id   UUID        NOT NULL,
    token_hash  CHAR(64)    NOT NULL UNIQUE,
    expires_at  TIMESTAMPTZ NOT NULL,
    revoked_at  TIMESTAMPTZ,
    replaced_by BIGINT REFERENCES refresh_token(id),
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_refresh_family ON refresh_token (family_id);

-- ---------------------------------------------------------------- encrypted client data
-- The custodian account number is personal data: stored AES-256-GCM encrypted by the API
-- ("v1:" + base64(iv || ciphertext)), shown masked. The database never sees the clear text.
ALTER TABLE portfolio ADD COLUMN account_number_enc TEXT;
