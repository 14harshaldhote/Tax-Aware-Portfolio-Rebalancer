# 0003. Proposals are asynchronous (202 + worker)

**Status:** accepted

## Context
A solve takes about 0.1 s on the demo book, and it grows with lots and names. A synchronous HTTP
call would tie up an API thread per solve, and a client that times out would retry and start a
second solve.

## Decision
`POST /optimizations` stores a PENDING run, publishes `optimization.requested` and returns 202. A
worker claims the run with one conditional `UPDATE`, solves it in a REPEATABLE READ snapshot, and
saves the result only while it still owns the claim. The dashboard polls the run. A sweeper
re-queues runs stuck for 2 minutes and fails them after 30.

## Consequences
- The API stays responsive, and solving scales out with `--scale quant-worker=N`.
- A duplicate message or a crashed worker can't produce two results.
- The client has to poll. Server-sent events would avoid that, but polling a 1-second endpoint is
  simpler and good enough here.
