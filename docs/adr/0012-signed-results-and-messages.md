# 0012: The services sign their results and queue messages with ML-DSA

Date: 2026-12-28. Status: accepted; the keys are hybrid ML-DSA + Ed25519 since [0013](0013-hybrid-signatures-and-the-last-plain-links.md).

## Context

ADR 0011 made every link inside the stack post-quantum TLS. TLS protects data while it moves. It
does not protect a proposal while it sits in `optimization_run.result` waiting for approval, or a
message while it waits in a Redis stream. Anyone who can write to Postgres or Redis (a leaked
password, a misconfigured cloud service, an insider) could change the trades in a proposal before a
checker approves it, or queue work that looks like it came from the API.

## Decision

Each service has its own ML-DSA-65 key, made by the `pki` service next to the TLS certificates. The
quant engine and its worker share the `quant` key; the API has `api`.

- The quant engine signs every solved proposal with the run id, portfolio id, portfolio version and
  key id. The API checks the signature before showing or approving it and books the trades from the
  signed copy. A failure is refused with 409 and written to the audit trail.
- Every queue message is signed by its sender, with a unique id and a time. Each stream accepts
  only the services that send on it. Unsigned, changed, old or replayed messages are parked unhandled
  and raised as a security alert; they can't be replayed from the dead-letter stream.
- Both sides sign the same length-prefixed encoding of a flat string map, so no JSON canonical form
  is needed across Java and Python.

## Consequences

- Seed-only PKCS#8 keys, the one form both Bouncy Castle and Python's `cryptography` read.
- Each message grows by about 4.5 KB (the ML-DSA-65 signature in base64). The streams are capped and
  carry a few messages per proposal, so this is small.
- Tests that insert runs straight into the database run with service keys off, the default. Compose
  turns them on.
- Key rotation is the same as for the certificates: delete `/pki/keys/<id>.key` and restart the
  stack; every service picks up the new public key.
