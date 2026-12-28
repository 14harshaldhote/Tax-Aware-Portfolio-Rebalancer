-- The quant engine's ML-DSA-65 signature on each solved proposal (step 2 of the post-quantum plan).
-- result_signed holds the exact signed bytes: the run id, portfolio id, portfolio version, key id and
-- the result JSON. The API checks it before it shows or approves a proposal.
ALTER TABLE optimization_run
    ADD COLUMN result_signed    BYTEA,
    ADD COLUMN result_signature BYTEA,
    ADD COLUMN result_key_id    TEXT;
