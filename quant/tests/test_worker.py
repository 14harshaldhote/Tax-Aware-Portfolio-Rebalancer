"""Worker loop against an in-memory Redis (fakeredis); the database calls are stubbed."""

import fakeredis
import pytest

from app import events, worker


class FakeResult:
    tracking_error_before = 0.03
    tracking_error_after = 0.01


@pytest.fixture
def r():
    client = fakeredis.FakeRedis(decode_responses=True)
    events.ensure_group(client, events.OPTIMIZATION_REQUESTED, worker.GROUP)
    return client


@pytest.fixture
def runs(monkeypatch):
    """In-memory optimization_run statuses instead of Postgres."""
    statuses: dict[int, str] = {}

    class Conn:
        def __enter__(self):
            return self

        def __exit__(self, *a):
            return False

    class Engine:
        def begin(self):
            return Conn()

    monkeypatch.setattr(worker.db, "get_engine", lambda: Engine())
    def claim(conn, run_id, w, stale_after_s):
        # Same rule as the SQL: PENDING, or RUNNING with a stale claim (marked "RUNNING-stale" here).
        if statuses.get(run_id) in ("PENDING", "RUNNING-stale"):
            statuses[run_id] = "RUNNING"
            owners[run_id] = w
            return True
        return False

    owners: dict[int, str] = {}
    monkeypatch.setattr(worker.repository, "claim_run", claim)
    return statuses


def request(r, run_id, **extra):
    fields = {"run_id": run_id, "portfolio_id": 15, "lambda_tax": 0.05, "kappa": "", "gain_budget": "", **extra}
    events.publish(r, events.OPTIMIZATION_REQUESTED, fields)


def completed(r):
    return [fields for _, fields in r.xrange(events.OPTIMIZATION_COMPLETED)]


def test_solves_acknowledges_and_announces(r, runs, monkeypatch):
    seen = []

    def fake_run(req, worker=None):
        seen.append((req, worker))
        runs[req.run_id] = "COMPLETED"
        return FakeResult()

    monkeypatch.setattr(worker, "run_optimization", fake_run)
    runs[7] = "PENDING"
    request(r, 7)

    assert worker.process_batch(r, "w1", block_ms=10) == 1

    req, owner = seen[0]
    assert req.run_id == 7 and req.kappa is None and req.gain_budget is None
    assert owner == "w1"  # results are written only while this worker owns the run
    assert completed(r) == [{"run_id": "7", "portfolio_id": "15", "status": "COMPLETED",
                             "detail": "te 0.0300 -> 0.0100"}]
    assert r.xpending(events.OPTIMIZATION_REQUESTED, worker.GROUP)["pending"] == 0


def test_duplicate_delivery_is_skipped(r, runs, monkeypatch):
    monkeypatch.setattr(worker, "run_optimization", lambda req, worker=None: pytest.fail("must not solve twice"))
    runs[8] = "COMPLETED"
    request(r, 8)

    worker.process_batch(r, "w1", block_ms=10)

    assert completed(r) == []
    assert r.xpending(events.OPTIMIZATION_REQUESTED, worker.GROUP)["pending"] == 0


def test_failure_is_announced_and_acknowledged(r, runs, monkeypatch):
    def boom(req, worker=None):
        raise RuntimeError("solver blew up")

    monkeypatch.setattr(worker, "run_optimization", boom)
    runs[9] = "PENDING"
    request(r, 9, gain_budget="25000")

    worker.process_batch(r, "w1", block_ms=10)

    assert completed(r)[0]["status"] == "FAILED"
    assert "solver blew up" in completed(r)[0]["detail"]
    assert r.xpending(events.OPTIMIZATION_REQUESTED, worker.GROUP)["pending"] == 0


def test_message_left_by_a_crashed_worker_is_reclaimed(r, runs, monkeypatch):
    runs[10] = "RUNNING-stale"  # the crashed worker claimed it in Postgres long ago
    request(r, 10)
    r.xreadgroup(worker.GROUP, "crashed", {events.OPTIMIZATION_REQUESTED: ">"}, count=1)  # read, never acked
    monkeypatch.setattr(worker, "CLAIM_IDLE_MS", 0)
    monkeypatch.setattr(worker, "run_optimization",
                        lambda req, worker=None: runs.__setitem__(req.run_id, "COMPLETED") or FakeResult())

    assert worker.process_batch(r, "w2", block_ms=10) == 1

    assert runs[10] == "COMPLETED"
    assert r.xpending(events.OPTIMIZATION_REQUESTED, worker.GROUP)["pending"] == 0


def test_infrastructure_error_leaves_the_message_pending_for_retry(r, runs, monkeypatch):
    def db_down(conn, run_id):  # noqa: ARG001
        raise ConnectionError("database down")

    monkeypatch.setattr(worker.repository, "claim_run", lambda conn, run_id, w, s: db_down(conn, run_id))
    request(r, 11)

    worker.process_batch(r, "w1", block_ms=10)

    assert r.xpending(events.OPTIMIZATION_REQUESTED, worker.GROUP)["pending"] == 1
    assert completed(r) == []


def test_a_run_another_live_worker_is_solving_is_left_alone(r, runs, monkeypatch):
    runs[12] = "RUNNING"  # claimed a moment ago by a live worker
    monkeypatch.setattr(worker, "run_optimization", lambda req, worker=None: pytest.fail("must not solve"))
    request(r, 12)

    worker.process_batch(r, "w2", block_ms=10)

    assert completed(r) == []
    assert r.xpending(events.OPTIMIZATION_REQUESTED, worker.GROUP)["pending"] == 0


def test_losing_the_claim_mid_solve_discards_the_result(r, runs, monkeypatch):
    from app.main import RunNotOwned

    def slow_then_lost(req, worker=None):
        raise RunNotOwned(req.run_id)

    runs[13] = "PENDING"
    monkeypatch.setattr(worker, "run_optimization", slow_then_lost)
    request(r, 13)

    worker.process_batch(r, "w1", block_ms=10)

    assert completed(r) == []  # the new owner announces its own result
    assert r.xpending(events.OPTIMIZATION_REQUESTED, worker.GROUP)["pending"] == 0
