"""Optimisation worker: takes proposals off the optimization.requested stream and solves them.

    python -m app.worker

Delivery is at-least-once, so handling must be idempotent. Ownership lives in Postgres, not Redis:
a worker first claims the run with one conditional UPDATE (PENDING -> RUNNING, claimed_by = me).
Only the winner solves it, and its result is only written while it still holds the claim. So a
duplicate message, two workers racing, or a slow worker whose message was re-delivered can never
produce two results or overwrite a newer one.

    1. On start, claim messages another consumer left unacknowledged for over a minute (XAUTOCLAIM).
    2. Block on XREADGROUP for new messages.
    3. Mark the run RUNNING, solve, write the result (or FAILED), publish optimization.completed.
    4. XACK. A failing run is acknowledged too: retrying a bad input forever helps nobody, and the
       error is on the run for the user to see. If the worker itself is in trouble (database down),
       the message is left pending and retried after a minute.

Run more than one worker with different WORKER_NAME values and Redis splits the messages.
"""

from __future__ import annotations

import json
import logging
import os
import signal
import socket
import time
from typing import cast

import redis

from app import db, events, repository
from app.main import OptimizeRequest, RunNotOwned, run_optimization

GROUP = "quant"
CLAIM_IDLE_MS = 60_000  # Redis: re-deliver a message nobody acknowledged for a minute
CLAIM_STALE_S = 300  # Postgres: a RUNNING claim this old belongs to a dead worker
log = logging.getLogger("worker")


def _float(v: str | None) -> float | None:
    return float(v) if v not in (None, "") else None


def handle(r: redis.Redis, fields: dict[str, str], worker: str = "worker") -> str:
    """Process one optimization.requested message. Returns the final status, or SKIPPED."""
    run_id = int(fields["run_id"])
    with db.get_engine().begin() as conn:
        claimed = repository.claim_run(conn, run_id, worker, CLAIM_STALE_S)
    if not claimed:
        # Already solved, decided, failed, or being solved right now by a live worker.
        log.info("run_id=%s not claimable by %s; skipping duplicate delivery", run_id, worker)
        return "SKIPPED"
    options = json.loads(fields["options"]) if fields.get("options") else {}
    req = OptimizeRequest(
        portfolio_id=int(fields["portfolio_id"]),
        lambda_tax=float(fields["lambda_tax"]),
        kappa=_float(fields.get("kappa")),
        gain_budget=_float(fields.get("gain_budget")),
        run_id=run_id,
        **options,
    )
    try:
        result = run_optimization(req, worker=worker)
        status, detail = "COMPLETED", f"te {result.tracking_error_before:.4f} -> {result.tracking_error_after:.4f}"
    except RunNotOwned as e:
        log.warning("%s", e)
        return "SKIPPED"
    except Exception as e:  # noqa: BLE001 - any failure is recorded on the run by run_optimization
        status, detail = "FAILED", str(e)[:500]
        log.warning("run_id=%s failed: %s", run_id, e)
    events.publish(
        r,
        events.OPTIMIZATION_COMPLETED,
        {"run_id": run_id, "portfolio_id": req.portfolio_id, "status": status, "detail": detail},
    )
    log.info("run_id=%s %s (%s)", run_id, status, detail)
    return status


def process_batch(r: redis.Redis, consumer: str, block_ms: int = 5000) -> int:
    """Claim stale messages, then read new ones; handle and acknowledge each. Returns messages handled."""
    stream = events.OPTIMIZATION_REQUESTED
    # redis-py annotates sync and async clients together, so its return types say "maybe awaitable": cast.
    _, claimed, *_ = cast(
        list, r.xautoclaim(stream, GROUP, consumer, min_idle_time=CLAIM_IDLE_MS, start_id="0-0", count=10)
    )
    messages = list(claimed)
    if not messages:
        batches = cast(list, r.xreadgroup(GROUP, consumer, {stream: ">"}, count=10, block=block_ms) or [])
        for _, entries in batches:
            messages.extend(entries)
    for message_id, fields in messages:
        if fields:  # a trimmed message comes back with no fields; just acknowledge it
            try:
                handle(r, fields, consumer)
            except Exception:
                # Leave it unacknowledged: XAUTOCLAIM hands it out again after CLAIM_IDLE_MS.
                log.exception("Could not process %s; will retry", message_id)
                continue
        r.xack(stream, GROUP, message_id)
    return len(messages)


def main() -> None:
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s %(message)s")
    consumer = os.environ.get("WORKER_NAME") or f"worker-{socket.gethostname()}"
    r = events.client()
    events.ensure_group(r, events.OPTIMIZATION_REQUESTED, GROUP)
    running = True

    def stop(*_):
        nonlocal running
        running = False

    signal.signal(signal.SIGTERM, stop)
    signal.signal(signal.SIGINT, stop)
    log.info("Worker %s listening on %s", consumer, events.OPTIMIZATION_REQUESTED)
    while running:
        try:
            process_batch(r, consumer)
        except redis.ConnectionError as e:
            log.warning("Redis unavailable (%s); retrying", e)
            time.sleep(2)
        except Exception:
            log.exception("Worker loop error")
            time.sleep(2)


if __name__ == "__main__":
    main()
