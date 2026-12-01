"""Is the price data fit to trade on? Checked before the nightly batch and, optionally, before a solve.

Every answer the engine gives is "as of the latest close". If yesterday's prices never arrived,
the optimizer would happily rebalance against stale numbers. So we compare what we have with
what we should have:

  expected date  The last trading day whose close should be loaded by now, on the exchange's clock
                 (America/New_York, so it is right whether the server runs in UTC, Mumbai or New
                 York, and through daylight-saving changes). Before 16:00 + LOAD_GRACE on a trading
                 day, that is the previous trading day; after it, today.
  STALE          The latest close in the database is older than the expected date.
  INCOMPLETE     Some active securities have no price on the latest date (a partial load).
  suspect moves  Closes that moved more than SUSPECT_MOVE in one day. Not an error by itself (it
                 could be real news), but often a bad tick or an unadjusted split: worth a look.

The check reads the latest two dates only, so it stays cheap on a partitioned price table.
"""

from __future__ import annotations

from dataclasses import dataclass, field
from datetime import date, datetime, time, timedelta
from zoneinfo import ZoneInfo

from sqlalchemy import text
from sqlalchemy.engine import Connection

from app import market_calendar

EXCHANGE_TZ = ZoneInfo("America/New_York")
MARKET_CLOSE = time(16, 0)
LOAD_GRACE = timedelta(minutes=60)  # the end-of-day load usually lands within the hour after the close
SUSPECT_MOVE = 0.25


@dataclass
class Health:
    status: str  # OK, STALE, INCOMPLETE or EMPTY
    expected_date: date
    latest_date: date | None
    trading_day: bool
    exchange_time: str
    stale: list[str] = field(default_factory=list)
    missing_on_latest: list[str] = field(default_factory=list)
    suspect_moves: list[str] = field(default_factory=list)
    notes: list[str] = field(default_factory=list)

    @property
    def ok(self) -> bool:
        return self.status == "OK"


def expected_close(now: datetime) -> date:
    """The latest trading day whose close should be loaded at this moment."""
    local = now.astimezone(EXCHANGE_TZ)
    today = local.date()
    loaded_by = (datetime.combine(today, MARKET_CLOSE) + LOAD_GRACE).time()
    if market_calendar.is_trading_day(today) and local.time() >= loaded_by:
        return today
    return market_calendar.previous_trading_day(today)


def _now() -> datetime:
    return datetime.now(EXCHANGE_TZ)


def check(conn: Connection, now: datetime | None = None) -> Health:
    now = now or _now()
    local = now.astimezone(EXCHANGE_TZ)
    expected = expected_close(now)
    latest = conn.execute(text("SELECT MAX(price_date) FROM price_daily")).scalar_one()
    health = Health(
        status="OK",
        expected_date=expected,
        latest_date=latest,
        trading_day=market_calendar.is_trading_day(local.date()),
        exchange_time=local.isoformat(timespec="minutes"),
    )
    if latest is None:
        health.status = "EMPTY"
        health.notes.append("No prices loaded; run the seed or price job")
        return health

    # Securities still listed on the latest date (delisted names are expected to stop).
    active: dict[int, str] = dict(
        conn.execute(
            text("SELECT id, ticker FROM security WHERE delisted_on IS NULL OR delisted_on > :d"), {"d": latest}
        ).all()
    )
    rows = conn.execute(
        text(
            """
            SELECT security_id, price_date, close FROM price_daily
            WHERE price_date IN (SELECT DISTINCT price_date FROM price_daily
                                 WHERE price_date <= :d ORDER BY price_date DESC LIMIT 2)
            """
        ),
        {"d": latest},
    ).all()
    on_latest = {sid: float(close) for sid, d, close in rows if d == latest}
    before = {sid: float(close) for sid, d, close in rows if d != latest}

    health.missing_on_latest = sorted(t for sid, t in active.items() if sid not in on_latest)
    for sid, close in on_latest.items():
        prev = before.get(sid)
        if prev and abs(close / prev - 1) > SUSPECT_MOVE:
            health.suspect_moves.append(f"{active.get(sid, sid)} {close / prev - 1:+.0%}")
    health.suspect_moves.sort()

    if latest < expected:
        missed = market_calendar.trading_days(latest + timedelta(days=1), expected)
        health.status = "STALE"
        health.stale = sorted(active.values())
        health.notes.append(f"Latest close is {latest}; {len(missed)} trading day(s) missing up to {expected}")
    elif health.missing_on_latest:
        health.status = "INCOMPLETE"
        health.notes.append(f"{len(health.missing_on_latest)} securities have no close on {latest}")
    if latest > expected:
        health.notes.append(f"Latest close {latest} is after the expected {expected} (holiday data or a clock issue)")
    return health
