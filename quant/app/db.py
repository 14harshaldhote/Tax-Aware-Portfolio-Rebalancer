from collections.abc import Iterator
from contextlib import contextmanager
from functools import lru_cache

from sqlalchemy import Connection, Engine, create_engine, text
from sqlalchemy.exc import SQLAlchemyError

from app.config import get_settings


@lru_cache
def get_engine() -> Engine:
    # pool_pre_ping drops dead connections after a Postgres restart instead of failing the request.
    return create_engine(get_settings().database_url, pool_pre_ping=True)


@contextmanager
def snapshot() -> Iterator[Connection]:
    """A read-only REPEATABLE READ transaction: every query inside sees the database as of its first query.

    The optimizer reads lots, cash, prices and restrictions in several queries. Under the default
    READ COMMITTED each query sees the latest commit, so a trade committed between two of them
    would give lots from after the trade and cash from before it. One snapshot rules that out.
    Postgres does this with MVCC, so the snapshot takes no locks and never blocks the API's writes.
    """
    with (
        get_engine().connect().execution_options(isolation_level="REPEATABLE READ", postgresql_readonly=True) as conn,
        conn.begin(),
    ):
        yield conn


def database_is_up() -> bool:
    try:
        with get_engine().connect() as conn:
            conn.execute(text("SELECT 1"))
        return True
    except (SQLAlchemyError, OSError):  # refused, timed out, bad credentials: report down, don't crash /health
        return False
