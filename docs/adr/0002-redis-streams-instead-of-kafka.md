# 0002. Redis Streams instead of Kafka

**Status:** accepted

## Context
Proposals run in a background worker, and a few other events (prices loaded, trades executed) need
fan-out. Kafka is the usual answer in banking. Here the volume is a few hundred events a night, the
project must run on a laptop, and every tool must be free.

## Decision
Use Redis Streams, which is already deployed for caching. Each reader is a consumer group,
`XAUTOCLAIM` hands out a dead worker's message after 60 s, and streams are trimmed to about 10,000
entries.

## Consequences
- One less moving part: no ZooKeeper or KRaft, no extra 1 GB container.
- The semantics are the same ones Kafka would need: at-least-once delivery with consumer groups, so
  handlers are idempotent (an atomic claim on the run row).
- Given up: long retention and replay, partitions for ordering at scale, and the Kafka ecosystem
  (Connect, schema registry). Moving to Kafka changes `StreamPublisher`, `StreamConsumers` and
  `worker.py`, and nothing else.
