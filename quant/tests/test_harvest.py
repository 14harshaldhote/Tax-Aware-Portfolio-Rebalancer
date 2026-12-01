from datetime import date

import pandas as pd
import pytest

from app.harvest import Lot, Security, TaxSettings, scan, term

AS_OF = date(2026, 6, 1)
SETTINGS = TaxSettings(rate_short_term=0.37, rate_long_term=0.20, threshold_pct=0.05)
SECURITIES = {
    1: Security(1, "XOM", "Energy"),
    2: Security(2, "CVX", "Energy"),
    3: Security(3, "COP", "Energy"),
    4: Security(4, "GOOGL", "Communication Services", "ALPHABET"),
    5: Security(5, "GOOG", "Communication Services", "ALPHABET"),
    6: Security(6, "META", "Communication Services"),
}
CORR = pd.DataFrame(
    [
        [1, 0.90, 0.80, 0.1, 0.1, 0.1],
        [0.90, 1, 0.85, 0.1, 0.1, 0.1],
        [0.80, 0.85, 1, 0.1, 0.1, 0.1],
        [0.1, 0.1, 0.1, 1, 0.99, 0.6],
        [0.1, 0.1, 0.1, 0.99, 1, 0.6],
        [0.1, 0.1, 0.1, 0.6, 0.6, 1],
    ],
    index=list(SECURITIES),
    columns=list(SECURITIES),
)
PRICES = {1: 90.0, 2: 150.0, 3: 100.0, 4: 80.0, 5: 80.0, 6: 500.0}


def run(lots, recent_buys=None, restricted=None):
    return scan(lots, PRICES, SECURITIES, SETTINGS, AS_OF, CORR, recent_buys or {}, restricted or set())


def test_short_term_loss_saves_tax_at_the_short_term_rate():
    [opp] = run([Lot(10, 1, date(2026, 1, 5), 100, 100.0)])  # bought at 100, now 90: -10%
    assert opp.total_loss == pytest.approx(-1000)
    assert opp.lots[0].term == "ST"
    assert opp.tax_saved == pytest.approx(370)


def test_long_term_loss_uses_the_long_term_rate():
    [opp] = run([Lot(10, 1, date(2024, 1, 5), 100, 100.0)])
    assert opp.lots[0].term == "LT"
    assert opp.tax_saved == pytest.approx(200)


def test_losses_below_the_threshold_and_gains_are_ignored():
    lots = [
        Lot(10, 1, date(2025, 1, 5), 100, 92.0),  # -2.2%: below 5% threshold
        Lot(11, 6, date(2025, 1, 5), 10, 400.0),
    ]  # a gain
    assert run(lots) == []


def test_replacements_are_same_sector_and_most_correlated_first():
    [opp] = run([Lot(10, 1, date(2026, 1, 5), 100, 100.0)])
    assert [r.ticker for r in opp.replacements] == ["CVX", "COP"]


def test_a_share_class_twin_is_never_a_replacement():
    [opp] = run([Lot(10, 4, date(2026, 1, 5), 100, 100.0)])  # GOOGL at a loss
    assert [r.ticker for r in opp.replacements] == ["META"]  # GOOG is substantially identical


def test_restricted_securities_are_not_offered_as_replacements():
    [opp] = run([Lot(10, 1, date(2026, 1, 5), 100, 100.0)], restricted={2})
    assert [r.ticker for r in opp.replacements] == ["COP"]


def test_recent_purchase_blocks_the_harvest_as_a_wash_sale():
    [opp] = run([Lot(10, 1, date(2026, 1, 5), 100, 100.0)], recent_buys={1: date(2026, 5, 20)})
    assert opp.wash_sale_blocked
    assert "XOM" in opp.wash_sale_reason


def test_recent_purchase_of_a_share_class_twin_also_blocks():
    [opp] = run([Lot(10, 4, date(2026, 1, 5), 100, 100.0)], recent_buys={5: date(2026, 5, 25)})
    assert opp.wash_sale_blocked


def test_purchase_more_than_30_days_ago_does_not_block():
    [opp] = run([Lot(10, 1, date(2026, 1, 5), 100, 100.0)], recent_buys={1: date(2026, 4, 30)})
    assert not opp.wash_sale_blocked


def test_opportunities_sorted_by_tax_saved():
    lots = [
        Lot(10, 1, date(2026, 1, 5), 100, 100.0),  # -1000 short-term: saves 370
        Lot(11, 6, date(2026, 1, 5), 20, 600.0),
    ]  # -2000 short-term: saves 740
    assert [o.ticker for o in run(lots)] == ["META", "XOM"]


def test_term_boundaries():
    assert term(date(2025, 6, 1), date(2026, 6, 1)) == "ST"
    assert term(date(2025, 5, 31), date(2026, 6, 1)) == "LT"
    assert term(date(2024, 2, 29), date(2025, 2, 28)) == "ST"
    assert term(date(2024, 2, 29), date(2025, 3, 1)) == "LT"
