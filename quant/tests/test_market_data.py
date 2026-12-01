"""Trading calendar and the price-freshness check. No database: a fake connection answers the three queries."""

from contextlib import contextmanager
from datetime import UTC, date, datetime
from zoneinfo import ZoneInfo

import pytest
from fastapi.testclient import TestClient

from app import db, market_calendar, market_data
from app.main import app

NY = ZoneInfo("America/New_York")


@pytest.mark.parametrize(
    ("day", "why"),
    [
        (date(2026, 1, 1), "New Year's Day"),
        (date(2026, 1, 19), "MLK Day, 3rd Monday of January"),
        (date(2026, 2, 16), "Washington's Birthday"),
        (date(2026, 4, 3), "Good Friday (Easter is 5 April 2026)"),
        (date(2026, 5, 25), "Memorial Day, last Monday of May"),
        (date(2026, 6, 19), "Juneteenth"),
        (date(2026, 7, 3), "Independence Day observed: 4 July 2026 is a Saturday"),
        (date(2026, 9, 7), "Labor Day"),
        (date(2026, 11, 26), "Thanksgiving, 4th Thursday of November"),
        (date(2026, 12, 25), "Christmas"),
        (date(2027, 12, 24), "Christmas observed: 25 December 2027 is a Saturday"),
        (date(2024, 3, 29), "Good Friday 2024"),
    ],
)
def test_nyse_holidays(day, why):
    assert not market_calendar.is_trading_day(day), why


def test_new_years_day_on_a_saturday_is_not_moved_into_the_old_year():
    # 1 January 2022 was a Saturday; NYSE stayed open on Friday 31 December 2021.
    assert market_calendar.is_trading_day(date(2021, 12, 31))


def test_juneteenth_only_from_2022():
    assert market_calendar.is_trading_day(date(2021, 6, 18))  # would be the observed day if it applied
    assert not market_calendar.is_trading_day(date(2023, 6, 19))


def test_previous_trading_day_skips_weekends_and_holidays():
    assert market_calendar.previous_trading_day(date(2026, 11, 30)) == date(2026, 11, 27)  # Monday -> Friday
    assert market_calendar.previous_trading_day(date(2026, 11, 27)) == date(2026, 11, 25)  # skips Thanksgiving
    assert len(market_calendar.trading_days(date(2026, 12, 21), date(2026, 12, 31))) == 8


def test_expected_close_uses_new_york_time_whatever_the_server_zone():
    # 17:30 in New York on Friday 27 Nov 2026: after the close and the load, so today's close is expected.
    assert market_data.expected_close(datetime(2026, 11, 27, 17, 30, tzinfo=NY)) == date(2026, 11, 27)
    # 10:00 the same morning: still yesterday's (well, Wednesday's: Thursday was Thanksgiving).
    assert market_data.expected_close(datetime(2026, 11, 27, 10, 0, tzinfo=NY)) == date(2026, 11, 25)
    # The same instant as 22:30 UTC, or 04:00 the next day in Mumbai, gives the same answer.
    utc = datetime(2026, 11, 27, 22, 30, tzinfo=UTC)
    assert market_data.expected_close(utc) == date(2026, 11, 27)
    assert market_data.expected_close(utc.astimezone(ZoneInfo("Asia/Kolkata"))) == date(2026, 11, 27)
    # Saturday: Friday's close.
    assert market_data.expected_close(datetime(2026, 11, 28, 12, 0, tzinfo=NY)) == date(2026, 11, 27)


class FakeConn:
    """Answers market_data.check's queries from an in-memory price table."""

    def __init__(self, prices: dict[tuple[int, date], float], securities: dict[int, str]):
        self.prices = prices
        self.securities = securities

    def execute(self, sql, params=None):
        q = str(sql)
        if "MAX(price_date)" in q:
            return Result(scalar=max((d for _, d in self.prices), default=None))
        if "FROM security" in q:
            return Result(rows=list(self.securities.items()))
        dates = sorted({d for _, d in self.prices}, reverse=True)[:2]
        return Result(rows=[(sid, d, c) for (sid, d), c in self.prices.items() if d in dates])


class Result:
    def __init__(self, scalar=None, rows=None):
        self._scalar, self._rows = scalar, rows or []

    def scalar_one(self):
        return self._scalar

    def all(self):
        return self._rows


FRIDAY_EVENING = datetime(2026, 11, 27, 18, 0, tzinfo=NY)
SECURITIES = {1: "AAPL", 2: "MSFT", 3: "XOM"}


def book(latest: date, previous: date, missing=(), moves=None) -> FakeConn:
    prices = {}
    for sid in SECURITIES:
        prices[(sid, previous)] = 100.0
        if sid not in missing:
            prices[(sid, latest)] = 100.0 * (1 + (moves or {}).get(sid, 0.01))
    return FakeConn(prices, SECURITIES)


def test_current_complete_prices_are_ok():
    h = market_data.check(book(date(2026, 11, 27), date(2026, 11, 25)), FRIDAY_EVENING)
    assert h.status == "OK" and h.ok
    assert h.expected_date == date(2026, 11, 27)


def test_a_missed_load_is_stale():
    h = market_data.check(book(date(2026, 11, 25), date(2026, 11, 24)), FRIDAY_EVENING)
    assert h.status == "STALE"
    assert "1 trading day(s) missing" in h.notes[0]  # Thursday was a holiday, so only Friday is missing


def test_a_partial_load_is_incomplete_and_names_the_gaps():
    h = market_data.check(book(date(2026, 11, 27), date(2026, 11, 25), missing={3}), FRIDAY_EVENING)
    assert h.status == "INCOMPLETE"
    assert h.missing_on_latest == ["XOM"]


def test_big_one_day_moves_are_flagged_but_do_not_fail_the_check():
    h = market_data.check(book(date(2026, 11, 27), date(2026, 11, 25), moves={2: -0.5}), FRIDAY_EVENING)
    assert h.status == "OK"
    assert h.suspect_moves == ["MSFT -50%"]


def test_no_prices_at_all():
    assert market_data.check(FakeConn({}, SECURITIES), FRIDAY_EVENING).status == "EMPTY"


def test_health_endpoint(monkeypatch):
    @contextmanager
    def snapshot():
        yield book(date(2026, 11, 27), date(2026, 11, 25))

    monkeypatch.setattr(db, "snapshot", snapshot)
    monkeypatch.setattr(market_data, "_now", lambda: FRIDAY_EVENING)
    body = TestClient(app).get("/market-data/health").json()
    assert body["status"] == "OK"
    assert body["expected_date"] == "2026-11-27"


def test_metrics_are_exposed_for_prometheus():
    client = TestClient(app)
    client.get("/openapi.json")
    text = client.get("/metrics/").text
    assert "quant_http_request_seconds" in text
    assert "quant_solve_seconds" in text
