"""NYSE trading calendar: which days the US equity market is open.

Rule-based, so it needs no data feed and works for any year. Full-day closures:

    New Year's Day, Martin Luther King Jr. Day (3rd Monday of January), Washington's Birthday
    (3rd Monday of February), Good Friday, Memorial Day (last Monday of May), Juneteenth (June 19,
    from 2022), Independence Day, Labor Day (1st Monday of September), Thanksgiving (4th Thursday
    of November), Christmas.

A fixed-date holiday on a Saturday is observed on the Friday before, on a Sunday the Monday after.
The exception is New Year's Day on a Saturday: NYSE does not close on Friday December 31 (it
would cut into the previous year's last trading day), so there is simply no holiday that year.

Not modelled: early closes (13:00 on the day after Thanksgiving, Christmas Eve), which don't
change which date's close we expect, and one-off closures (national days of mourning, 9/11).
"""

from __future__ import annotations

from datetime import date, timedelta
from functools import lru_cache


def _nth_weekday(year: int, month: int, weekday: int, n: int) -> date:
    """The n-th given weekday (Monday = 0) of a month."""
    first = date(year, month, 1)
    return first + timedelta(days=(weekday - first.weekday()) % 7 + 7 * (n - 1))


def _last_weekday(year: int, month: int, weekday: int) -> date:
    nxt = date(year + (month == 12), month % 12 + 1, 1)
    last = nxt - timedelta(days=1)
    return last - timedelta(days=(last.weekday() - weekday) % 7)


def _easter(year: int) -> date:
    """Western Easter Sunday (anonymous Gregorian algorithm)."""
    a = year % 19
    b, c = divmod(year, 100)
    d, e = divmod(b, 4)
    f = (b + 8) // 25
    g = (b - f + 1) // 3
    h = (19 * a + b - d - g + 15) % 30
    i, k = divmod(c, 4)
    m = (32 + 2 * e + 2 * i - h - k) % 7
    n = (a + 11 * h + 22 * m) // 451
    month, day = divmod(h + m - 7 * n + 114, 31)
    return date(year, month, day + 1)


def _observed(d: date) -> date | None:
    if d.weekday() == 5:  # Saturday -> Friday
        friday = d - timedelta(days=1)
        return None if (d.month, d.day) == (1, 1) else friday
    if d.weekday() == 6:  # Sunday -> Monday
        return d + timedelta(days=1)
    return d


@lru_cache(maxsize=64)
def holidays(year: int) -> frozenset[date]:
    days: list[date | None] = [
        _observed(date(year, 1, 1)),
        _nth_weekday(year, 1, 0, 3),
        _nth_weekday(year, 2, 0, 3),
        _easter(year) - timedelta(days=2),
        _last_weekday(year, 5, 0),
        _observed(date(year, 7, 4)),
        _nth_weekday(year, 9, 0, 1),
        _nth_weekday(year, 11, 3, 4),
        _observed(date(year, 12, 25)),
    ]
    if year >= 2022:
        days.append(_observed(date(year, 6, 19)))
    # Next year's New Year's Day never moves into this year (see module docstring).
    return frozenset(d for d in days if d is not None and d.year == year)


def is_trading_day(d: date) -> bool:
    return d.weekday() < 5 and d not in holidays(d.year)


def previous_trading_day(d: date) -> date:
    """The last trading day strictly before d."""
    d -= timedelta(days=1)
    while not is_trading_day(d):
        d -= timedelta(days=1)
    return d


def trading_days(start: date, end: date) -> list[date]:
    """Trading days from start to end, both included."""
    out = []
    d = start
    while d <= end:
        if is_trading_day(d):
            out.append(d)
        d += timedelta(days=1)
    return out
