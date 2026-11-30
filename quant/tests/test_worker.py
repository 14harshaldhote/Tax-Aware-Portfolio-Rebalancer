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
    monkeypatch.setattr(worker.repository, "run_status", lambda conn, run_id: statuses.get(run_id))
    monkeypatch.setattr(worker.repository, "mark_run", lambda conn, run_id, s, e=None: statuses.__setitem__(run_id, s))
    return statuses


def request(r, run_id, **extra):
    fields = {"run_id": run_id, "portfolio_id": 15, "lambda_tax": 0.05, "kappa": "", "gain_budget": "", **extra}
    events.publish(r, events.OPTIMIZATION_REQUESTED, fields)


def completed(r):
    return [fields for _, fields in r.xrange(events.OPTIMIZATION_COMPLETED)]


def test_solves_acknowledges_and_announces(r, runs, monkeypatch):
    seen = []

    def fake_run(req):
        seen.append(req)
        runs[req.run_id] = "COMPLETED"
        return FakeResult()

    monkeypatch.setattr(worker, "run_optimization", fake_run)
    runs[7] = "PENDING"
    request(r, 7)

    assert worker.process_batch(r, "w1", block_ms=10) == 1

    assert seen[0].run_id == 7 and seen[0].kappa is None and seen[0].gain_budget is None
    assert completed(r) == [{"run_id": "7", "portfolio_id": "15", "status": "COMPLETED",
                             "detail": "te 0.0300 -> 0.0100"}]
    assert r.xpending(events.OPTIMIZATION_REQUESTED, worker.GROUP)["pending"] == 0


def test_duplicate_delivery_is_skipped(r, runs, monkeypatch):
    monkeypatch.setattr(worker, "run_optimization", lambda req: pytest.fail("must not solve twice"))
    runs[8] = "COMPLETED"
    request(r, 8)

    worker.process_batch(r, "w1", block_ms=10)

    assert completed(r) == []
    assert r.xpending(events.OPTIMIZATION_REQUESTED, worker.GROUP)["pending"] == 0


def test_failure_is_announced_and_acknowledged(r, runs, monkeypatch):
    def boom(req):
        raise RuntimeError("solver blew up")

    monkeypatch.setattr(worker, "run_optimization", boom)
    runs[9] = "PENDING"
    request(r, 9, gain_budget="25000")

    worker.process_batch(r, "w1", block_ms=10)

    assert completed(r)[0]["status"] == "FAILED"
    assert "solver blew up" in completed(r)[0]["detail"]
    assert r.xpending(events.OPTIMIZATION_REQUESTED, worker.GROUP)["pending"] == 0


def test_message_left_by_a_crashed_worker_is_reclaimed(r, runs, monkeypatch):
    runs[10] = "RUNNING"
    request(r, 10)
    r.xreadgroup(worker.GROUP, "crashed", {events.OPTIMIZATION_REQUESTED: ">"}, count=1)  # read, never acked
    monkeypatch.setattr(worker, "CLAIM_IDLE_MS", 0)
    monkeypatch.setattr(worker, "run_optimization", lambda req: runs.__setitem__(req.run_id, "COMPLETED") or FakeResult())

    assert worker.process_batch(r, "w2", block_ms=10) == 1

    assert runs[10] == "COMPLETED"
    assert r.xpending(events.OPTIMIZATION_REQUESTED, worker.GROUP)["pending"] == 0


def test_infrastructure_error_leaves_the_message_pending_for_retry(r, runs, monkeypatch):
    def db_down(conn, run_id):
        raise ConnectionError("database down")

    monkeypatch.setattr(worker.repository, "run_status", db_down)
    request(r, 11)

    worker.process_batch(r, "w1", block_ms=10)

    assert r.xpending(events.OPTIMIZATION_REQUESTED, worker.GROUP)["pending"] == 1
    assert completed(r) == []
