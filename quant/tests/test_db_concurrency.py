"""Claiming and guarded writes against a real Postgres (schema from the Spring migrations).

Skipped unless TEST_DATABASE_URL points at a database with the Flyway migrations applied (CI
applies them with psql), e.g.
    TEST_DATABASE_URL=postgresql+psycopg://rebalancer:rebalancer@localhost:5432/rebalancer pytest
"""

import os
import threading

import pytest
from sqlalchemy import create_engine, text

from app import repository

URL = os.environ.get("TEST_DATABASE_URL")
pytestmark = pytest.mark.skipif(not URL, reason="needs TEST_DATABASE_URL (a migrated Postgres)")


@pytest.fixture
def engine():
    return create_engine(URL)


@pytest.fixture
def run_id(engine):
    with engine.begin() as c:
        pid = c.execute(
            text(
                "INSERT INTO portfolio (owner_id, name, benchmark_id, cash) "
                "SELECT u.id, 'claim test', b.id, 0 FROM app_user u, benchmark b LIMIT 1 "
                "RETURNING id"
            )
        ).scalar_one()
        rid = c.execute(
            text(
                "INSERT INTO optimization_run (portfolio_id, status, lambda_tax) "
                "VALUES (:p, 'PENDING', 0.05) RETURNING id"
            ),
            {"p": pid},
        ).scalar_one()
    yield rid
    with engine.begin() as c:
        c.execute(text("DELETE FROM optimization_run WHERE id = :id"), {"id": rid})
        c.execute(text("DELETE FROM portfolio WHERE id = :id"), {"id": pid})


def test_only_one_of_many_racing_workers_claims_a_run(engine, run_id):
    barrier = threading.Barrier(8)
    wins = []

    def attempt(name):
        with engine.connect() as c:
            barrier.wait()
            with c.begin():
                if repository.claim_run(c, run_id, name, 300):
                    wins.append(name)

    threads = [threading.Thread(target=attempt, args=(f"w{i}",)) for i in range(8)]
    for t in threads:
        t.start()
    for t in threads:
        t.join()

    assert len(wins) == 1


def test_a_worker_that_lost_its_claim_cannot_write_a_result(engine, run_id):
    with engine.begin() as c:
        assert repository.claim_run(c, run_id, "slow", 300)
        # Pretend the claim went stale and another worker took over.
        c.execute(
            text("UPDATE optimization_run SET claimed_at = now() - interval '10 minutes' WHERE id = :id"),
            {"id": run_id},
        )
        assert repository.claim_run(c, run_id, "fast", 300)

    with engine.begin() as c:
        assert not repository.save_run_result(c, run_id, "{}", 0.02, 0.01, 0, 0, 1, owner="slow")
        assert repository.save_run_result(c, run_id, "{}", 0.02, 0.01, 0, 0, 1, owner="fast")
        row = c.execute(
            text("SELECT status, claimed_by, based_on_version FROM optimization_run WHERE id = :id"), {"id": run_id}
        ).one()
    assert tuple(row) == ("COMPLETED", "fast", 1)


def test_a_completed_run_cannot_be_claimed_again(engine, run_id):
    with engine.begin() as c:
        repository.claim_run(c, run_id, "w1", 300)
        repository.save_run_result(c, run_id, "{}", 0.02, 0.01, 0, 0, 1, owner="w1")
        assert not repository.claim_run(c, run_id, "w2", 0)
