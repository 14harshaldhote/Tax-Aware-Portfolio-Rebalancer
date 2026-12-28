-- Quantum-safe signed records (ML-DSA, FIPS 204).
--
-- Assume the database will be breached, then ask what the attacker still can't do. Every booked
-- trade, every approval decision, every yearly tax statement and a daily checkpoint of the audit
-- chain is signed with a private key that is never stored here. Editing a signed record, or the
-- rows it describes, makes its signature or its comparison with those rows fail.
--
-- What is stored per record: the exact bytes that were signed (payload), the signature, the key id
-- and a gapless record number. The algorithm is NOT stored: the application fixes it for each key id
-- in its own configuration, so a row can't ask for a weaker one. Public keys live in configuration
-- too, so an attacker can't swap in their own.
CREATE TABLE signed_record (
    id            BIGSERIAL PRIMARY KEY,
    record_number BIGINT       NOT NULL UNIQUE CHECK (record_number > 0),
    kind          VARCHAR(20)  NOT NULL CHECK (kind IN ('TRADE', 'RUN_APPROVAL', 'TAX_STATEMENT', 'AUDIT_CHECKPOINT')),
    subject       VARCHAR(80)  NOT NULL,          -- "trade:42", "run:7", "tax:household:3:2025", "audit:981"
    portfolio_id  BIGINT,                         -- for listing a portfolio's records; not trusted on its own
    key_id        VARCHAR(40)  NOT NULL,
    status        VARCHAR(10)  NOT NULL CHECK (status IN ('SIGNED', 'PENDING')),
    payload       BYTEA        NOT NULL,
    signature     BYTEA,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    signed_at     TIMESTAMPTZ,
    CONSTRAINT signed_record_subject UNIQUE (kind, subject),
    CONSTRAINT signed_record_complete CHECK (status = 'PENDING' OR signature IS NOT NULL)
);
CREATE INDEX idx_signed_record_portfolio ON signed_record (portfolio_id, kind);

-- Record numbers have no gaps: the next number comes from this one locked row, inside the same
-- transaction as the record, so a rolled-back trade gives its number back. A missing number later
-- means a record was deleted, which a signature alone could never show.
CREATE TABLE signed_record_counter (
    id          SMALLINT PRIMARY KEY CHECK (id = 1),
    last_number BIGINT   NOT NULL
);
INSERT INTO signed_record_counter (id, last_number) VALUES (1, 0);

-- Records are never deleted, and a signed record never changes. Only a PENDING record (signing was
-- down when the trade was booked) may be completed once.
CREATE FUNCTION signed_record_guard() RETURNS trigger AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        RAISE EXCEPTION 'signed_record is append-only';
    END IF;
    IF OLD.status <> 'PENDING' OR NEW.status <> 'SIGNED' OR NEW.payload <> OLD.payload
       OR NEW.record_number <> OLD.record_number OR NEW.kind <> OLD.kind OR NEW.subject <> OLD.subject THEN
        RAISE EXCEPTION 'a signed record cannot be changed';
    END IF;
    RETURN NEW;
END $$ LANGUAGE plpgsql;
CREATE TRIGGER signed_record_append_only BEFORE UPDATE OR DELETE ON signed_record
    FOR EACH ROW EXECUTE FUNCTION signed_record_guard();

-- Trades booked through the API must have a signed record. Trades loaded straight into the table
-- (the demo seed, an import from another system) keep the default and are shown as "imported,
-- not signed" instead of being silently trusted.
ALTER TABLE trade ADD COLUMN record_required BOOLEAN NOT NULL DEFAULT false;
