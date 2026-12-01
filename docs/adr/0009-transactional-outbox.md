# 0009. A transactional outbox for every event the API emits

**Status:** accepted (supersedes the "best effort" publishing in ADR 0003)

## Context
Proposing a run writes to Postgres and then publishes to Redis. The two can't share a transaction.
A crash between them left a run nobody would solve, and the API answered 503 when Redis was
briefly down even though the run was saved. A sweeper repaired the first case after two minutes.

## Decision
Write each event to an `outbox_event` table inside the business transaction. Publish it right
after commit, and run a relay every 2 seconds that publishes anything older than 5 seconds that is
still unpublished, using `FOR UPDATE SKIP LOCKED` so every instance can run it.

## Consequences
* An event can no longer be lost between the two stores, and a Redis blip no longer fails the
  user's request: the run is accepted and the message follows when Redis is back.
* Delivery is at least once, so consumers must stay idempotent (they already were: the worker's
  conditional claim).
* One more table and a small polling query. A partial index on unpublished rows keeps the query
  cheap however large the table grows, and published rows are purged after 7 days.
* The sweeper stays for what the outbox can't cover: a message lost inside Redis, or a dead worker.
