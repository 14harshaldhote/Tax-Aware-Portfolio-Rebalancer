"""Property-based tests: Hypothesis generates many inputs and checks rules that must always hold.

The example tests show what the code does on hand-picked cases. These check that no
combination of lots, cash and restrictions can make the optimizer break a hard rule
(oversell a lot, overspend cash, buy a restricted stock, trip a wash sale), and that the
trading calendar is consistent for every date from 2000 to 2040.
"""

from datetime import date, timedelta

from hypothesis import HealthCheck, given, settings
from hypothesis import strategies as st

from app import market_calendar as cal
from app.harvest import Lot
from app.optimizer import Params, optimize
from tests.test_optimizer import IDS, SECS, make

DATES = st.dates(min_value=date(2000, 1, 1), max_value=date(2040, 12, 31))


# ---------------------------------------------------------------- trading calendar


@given(DATES)
def test_holidays_are_weekdays_in_their_own_year(d):
    for h in cal.holidays(d.year):
        assert h.year == d.year
        assert h.weekday() < 5


@given(DATES)
def test_previous_trading_day_is_the_closest_one_before(d):
    p = cal.previous_trading_day(d)
    assert p < d
    assert cal.is_trading_day(p)
    assert (d - p).days <= 4  # the longest gap is a long weekend plus a holiday
    gap = p + timedelta(days=1)
    while gap < d:
        assert not cal.is_trading_day(gap)
        gap += timedelta(days=1)


@given(st.integers(min_value=2000, max_value=2040))
def test_a_year_has_about_252_trading_days(year):
    days = cal.trading_days(date(year, 1, 1), date(year, 12, 31))
    assert 249 <= len(days) <= 253
    assert days == sorted(set(days))
    assert all(cal.is_trading_day(d) for d in days)


@given(DATES, st.integers(min_value=0, max_value=60))
def test_trading_days_splits_cleanly(start, length):
    end = start + timedelta(days=length)
    mid = start + timedelta(days=length // 2)
    whole = cal.trading_days(start, end)
    assert whole == cal.trading_days(start, mid) + cal.trading_days(mid + timedelta(days=1), end)


# ---------------------------------------------------------------- optimizer

LONG_TERM = date(2023, 1, 1)
SHORT_TERM = date(2026, 1, 5)


@st.composite
def portfolios(draw):
    n_lots = draw(st.integers(min_value=1, max_value=8))
    lots = [
        Lot(
            j + 1,
            draw(st.sampled_from(IDS)),
            draw(st.sampled_from([LONG_TERM, SHORT_TERM])),
            float(draw(st.integers(min_value=1, max_value=500))),
            float(draw(st.integers(min_value=30, max_value=180))),
        )
        for j in range(n_lots)
    ]
    cash = float(draw(st.integers(min_value=0, max_value=50_000)))
    restricted = draw(st.sets(st.sampled_from(IDS), max_size=2))
    recent = draw(st.sets(st.sampled_from(IDS), max_size=2))
    params = Params(
        lambda_tax=draw(st.sampled_from([0.0, 0.5, 1.0, 5.0])),
        whole_shares=draw(st.booleans()),
    )
    return make(lots, cash=cash, restricted=restricted, recent=recent), params


SOLVER = settings(max_examples=40, deadline=None, suppress_health_check=[HealthCheck.too_slow])


@SOLVER
@given(portfolios())
def test_the_optimizer_never_breaks_a_hard_rule(case):
    problem, params = case
    r = optimize(problem, params)
    lots = {lot.lot_id: lot for lot in problem.lots}

    # Never sell more than a lot holds, and never sell the same lot twice.
    assert len({s.lot_id for s in r.sells}) == len(r.sells)
    for s in r.sells:
        assert 0 < s.shares <= lots[s.lot_id].open_qty

    # Never spend cash that isn't there.
    assert r.cash_after >= -0.01

    # Never buy a restricted security, or its wash-sale twin.
    blocked = {SECS[s].wash_key for s in problem.restricted_ids}
    for b in r.buys:
        assert SECS[b.security_id].wash_key not in blocked
        if params.whole_shares:
            assert b.shares == int(b.shares)

    # Wash sale: no buying back what this proposal sells at a loss...
    harvested = {SECS[s.security_id].wash_key for s in r.sells if s.realized_gain < 0}
    assert not harvested & {SECS[b.security_id].wash_key for b in r.buys}
    # ...and no selling at a loss what was bought in the last 30 days.
    recent = {SECS[s].wash_key for s in problem.recently_bought_ids}
    for s in r.sells:
        if s.cost_basis > s.price:
            assert SECS[s.security_id].wash_key not in recent

    # The reported totals match the trades.
    st_sum = sum(s.realized_gain for s in r.sells if s.term == "ST")
    lt_sum = sum(s.realized_gain for s in r.sells if s.term == "LT")
    assert abs(r.realized_short_term - st_sum) < 0.02
    assert abs(r.realized_long_term - lt_sum) < 0.02
    assert r.harvested_losses <= 0
