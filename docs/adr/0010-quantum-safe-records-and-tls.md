# 0010. Quantum-safe signed records and HTTPS

**Status:** accepted

## Context

An advisory firm must prove for years who approved a trade, at what price, and what a client's
tax year came to. The audit trail is hash-chained, but anyone with superuser access to Postgres can
rebuild the whole chain. Clients, accountants and auditors also need to check a record without
trusting the firm's server. And traffic recorded today could be decrypted once quantum computers
can break today's key exchange.

## Decision

- Sign each booked trade, each approval, each finished year's tax statement and a nightly audit
  checkpoint with **ML-DSA-65** (FIPS 204) through Bouncy Castle. Store the exact signed bytes;
  keep the private key out of the database; trust only public keys listed in configuration, each
  bound to one algorithm.
- Check signatures, and compare the signed facts with the rows, before the tax report and every
  record download. Fail closed with 409 and an alert.
- Serve HTTPS from nginx with the hybrid **X25519MLKEM768** key exchange first, and publish no other
  port.

## Alternatives

- **HMAC.** Simpler, but anyone who can check a record can also forge one, so only the firm could
  check. Rejected: the point is that outsiders check.
- **Classical signatures (Ed25519, ECDSA).** Smaller and in the JDK, but forgeable once quantum
  computers arrive, and these records must last longer than that may take.
- **Upgrade to Java 24 for built-in ML-DSA.** A bigger change than one library; can come later
  without changing any stored record.
- **ML-KEM only, no hybrid.** Rejected: X25519 in the hybrid keeps traffic no worse off if ML-KEM
  is ever broken.

## Consequences

- Signatures are about 3.3 KB each; fine at this volume.
- A deleted record can't be caught by a signature, so record numbers are gapless and the nightly
  integrity report lists gaps.
- Whoever takes over the API server holds the key. `RecordSigner` is the seam for a separate
  signing service.
- SLH-DSA is already allowed as a backup algorithm under a new key id.
