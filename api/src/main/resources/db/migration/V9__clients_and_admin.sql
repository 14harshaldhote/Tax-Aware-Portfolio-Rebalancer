-- Client book and user administration: names, an on/off switch for logins, last sign-in, and
-- three more demo client households so the advisor's client list has something to switch between.

ALTER TABLE app_user ADD COLUMN full_name     VARCHAR(100);
ALTER TABLE app_user ADD COLUMN active        BOOLEAN NOT NULL DEFAULT TRUE;
ALTER TABLE app_user ADD COLUMN last_login_at TIMESTAMPTZ;

UPDATE app_user SET full_name = CASE email
    WHEN 'demo@rebalancer.local'     THEN 'Eleanor Hart'
    WHEN 'advisor@rebalancer.local'  THEN 'Maya Patel'
    WHEN 'approver@rebalancer.local' THEN 'James Okoro'
    WHEN 'viewer@rebalancer.local'   THEN 'Lena Fischer'
    WHEN 'admin@rebalancer.local'    THEN 'Sam Rivera'
    ELSE split_part(email, '@', 1) END;

-- A client segment for the client book (who the household is, in one word).
ALTER TABLE household ADD COLUMN segment VARCHAR(30);
UPDATE household SET name = 'Hart Family', segment = 'Private client' WHERE name = 'demo@rebalancer.local';
INSERT INTO household (name, segment)
SELECT 'Hart Family', 'Private client' WHERE NOT EXISTS (SELECT 1 FROM household WHERE name = 'Hart Family');

-- More demo clients, password demo1234. Their portfolios come from the seed job.
INSERT INTO app_user (email, password_hash, full_name) VALUES
    ('chen@rebalancer.local',   '$2a$10$F1B/N33j/3MYfum4esJGjOCUeBe.KHy.RwkXzRESNYmjvQ2cufCdy', 'Robert Chen'),
    ('okafor@rebalancer.local', '$2a$10$F1B/N33j/3MYfum4esJGjOCUeBe.KHy.RwkXzRESNYmjvQ2cufCdy', 'Grace Okafor'),
    ('romero@rebalancer.local', '$2a$10$F1B/N33j/3MYfum4esJGjOCUeBe.KHy.RwkXzRESNYmjvQ2cufCdy', 'Sofia Romero');
INSERT INTO user_role (user_id, role)
SELECT id, 'CLIENT' FROM app_user
WHERE email IN ('chen@rebalancer.local', 'okafor@rebalancer.local', 'romero@rebalancer.local');

INSERT INTO household (name, segment) VALUES
    ('Chen Holdings',       'Founder'),
    ('Okafor Family Trust', 'Trust'),
    ('Romero Household',    'Emerging wealth');

-- The household a client's first portfolio joins: named here, not after the email.
CREATE TABLE household_owner (
    household_id BIGINT NOT NULL REFERENCES household(id) ON DELETE CASCADE,
    user_id      BIGINT NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
    PRIMARY KEY (user_id)
);
INSERT INTO household_owner (household_id, user_id)
SELECT h.id, u.id FROM household h JOIN app_user u ON
    (h.name, u.email) IN (('Hart Family', 'demo@rebalancer.local'), ('Chen Holdings', 'chen@rebalancer.local'),
                          ('Okafor Family Trust', 'okafor@rebalancer.local'), ('Romero Household', 'romero@rebalancer.local'));

-- New portfolios join the owner's named household first, then an existing one, then a new one.
CREATE OR REPLACE FUNCTION default_household() RETURNS trigger AS $$
DECLARE
    hid BIGINT;
BEGIN
    IF NEW.household_id IS NULL THEN
        SELECT household_id INTO hid FROM household_owner WHERE user_id = NEW.owner_id;
        IF hid IS NULL THEN
            SELECT household_id INTO hid FROM portfolio
            WHERE owner_id = NEW.owner_id AND household_id IS NOT NULL ORDER BY id LIMIT 1;
        END IF;
        IF hid IS NULL THEN
            INSERT INTO household (name) SELECT coalesce(full_name, email) FROM app_user WHERE id = NEW.owner_id
            RETURNING id INTO hid;
        END IF;
        NEW.household_id := hid;
    END IF;
    RETURN NEW;
END $$ LANGUAGE plpgsql;
