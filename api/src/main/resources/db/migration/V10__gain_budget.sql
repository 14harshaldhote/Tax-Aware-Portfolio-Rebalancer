-- A yearly capital-gains budget per account: the most net gain the client agrees to realise in a
-- calendar year. NULL means no budget. The dashboard meters realised gains against it, the attention
-- list flags accounts near it, and a proposal shows how much of it the trades would use.
ALTER TABLE portfolio ADD COLUMN gain_budget NUMERIC(18,2) CHECK (gain_budget IS NULL OR gain_budget >= 0);
