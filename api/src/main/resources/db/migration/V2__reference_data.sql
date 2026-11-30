-- Reference data: a demo user, a 50-stock large-cap universe and its benchmark weights.
-- The benchmark is a cap-weighted "Large Cap 50" index built from APPROXIMATE market caps
-- (USD billions, rounded). It stands in for the S&P 500 so the project stays small.

-- Demo login: demo@rebalancer.local / demo1234 (BCrypt). For local use only.
INSERT INTO app_user (email, password_hash, role)
VALUES ('demo@rebalancer.local', '$2a$10$F1B/N33j/3MYfum4esJGjOCUeBe.KHy.RwkXzRESNYmjvQ2cufCdy', 'USER');

INSERT INTO benchmark (code, name) VALUES ('LC50', 'Large Cap 50 (cap-weighted)');

CREATE TEMP TABLE seed_universe (ticker TEXT, name TEXT, sector TEXT, wash_group TEXT, cap_bn NUMERIC);
INSERT INTO seed_universe VALUES
 ('AAPL','Apple','Information Technology',NULL,3500),
 ('MSFT','Microsoft','Information Technology',NULL,3500),
 ('NVDA','NVIDIA','Information Technology',NULL,4000),
 ('AVGO','Broadcom','Information Technology',NULL,1300),
 ('ORCL','Oracle','Information Technology',NULL,600),
 ('CRM','Salesforce','Information Technology',NULL,250),
 ('ADBE','Adobe','Information Technology',NULL,160),
 ('AMD','Advanced Micro Devices','Information Technology',NULL,250),
 ('CSCO','Cisco Systems','Information Technology',NULL,270),
 ('GOOGL','Alphabet Class A','Communication Services','ALPHABET',1100),
 ('GOOG','Alphabet Class C','Communication Services','ALPHABET',1000),
 ('META','Meta Platforms','Communication Services',NULL,1800),
 ('NFLX','Netflix','Communication Services',NULL,500),
 ('DIS','Walt Disney','Communication Services',NULL,200),
 ('VZ','Verizon','Communication Services',NULL,180),
 ('AMZN','Amazon','Consumer Discretionary',NULL,2300),
 ('TSLA','Tesla','Consumer Discretionary',NULL,1100),
 ('HD','Home Depot','Consumer Discretionary',NULL,380),
 ('MCD','McDonald''s','Consumer Discretionary',NULL,220),
 ('NKE','Nike','Consumer Discretionary',NULL,100),
 ('PG','Procter & Gamble','Consumer Staples',NULL,370),
 ('KO','Coca-Cola','Consumer Staples',NULL,300),
 ('PEP','PepsiCo','Consumer Staples',NULL,200),
 ('WMT','Walmart','Consumer Staples',NULL,800),
 ('COST','Costco','Consumer Staples',NULL,420),
 ('LLY','Eli Lilly','Health Care',NULL,750),
 ('UNH','UnitedHealth','Health Care',NULL,300),
 ('JNJ','Johnson & Johnson','Health Care',NULL,400),
 ('MRK','Merck','Health Care',NULL,220),
 ('ABBV','AbbVie','Health Care',NULL,350),
 ('PFE','Pfizer','Health Care',NULL,140),
 ('TMO','Thermo Fisher','Health Care',NULL,180),
 ('JPM','JPMorgan Chase','Financials',NULL,800),
 ('BAC','Bank of America','Financials',NULL,350),
 ('WFC','Wells Fargo','Financials',NULL,250),
 ('GS','Goldman Sachs','Financials',NULL,220),
 ('MS','Morgan Stanley','Financials',NULL,220),
 ('V','Visa','Financials',NULL,680),
 ('MA','Mastercard','Financials',NULL,530),
 ('BRK.B','Berkshire Hathaway B','Financials',NULL,1050),
 ('XOM','Exxon Mobil','Energy',NULL,480),
 ('CVX','Chevron','Energy',NULL,270),
 ('COP','ConocoPhillips','Energy',NULL,120),
 ('SLB','Schlumberger','Energy',NULL,50),
 ('CAT','Caterpillar','Industrials',NULL,200),
 ('HON','Honeywell','Industrials',NULL,140),
 ('GE','GE Aerospace','Industrials',NULL,270),
 ('UPS','United Parcel Service','Industrials',NULL,80),
 ('NEE','NextEra Energy','Utilities',NULL,160),
 ('DUK','Duke Energy','Utilities',NULL,90);

INSERT INTO security (ticker, name, sector, wash_sale_group)
SELECT ticker, name, sector, wash_group FROM seed_universe;

-- Cap weights, normalised to sum to 1.
INSERT INTO benchmark_weight (benchmark_id, security_id, as_of, weight)
SELECT b.id, s.id, DATE '2023-01-03', u.cap_bn / SUM(u.cap_bn) OVER ()
FROM seed_universe u
JOIN security s ON s.ticker = u.ticker
CROSS JOIN benchmark b
WHERE b.code = 'LC50';

DROP TABLE seed_universe;
