# 0011. Post-quantum TLS on every link inside the stack

**Status:** accepted

## Context
ADR 0010 made the browser's connection quantum safe. Behind nginx, the API talked to the quant
engine, Postgres and Redis in plain text. That is fine on one machine, but the same holdings and tax
figures cross those links, and they leave the machine once the database or Redis is a managed cloud
service. Redis also had no authentication at all.

## Decision
- One private certificate authority for the stack, ML-DSA-65, made by a `pki` service into a volume.
- TLS 1.3 with **X25519MLKEM768 only** and ML-DSA certificates on every internal link; no fallback,
  because both ends are ours.
- Mutual TLS to the quant engine and Redis (their only caller check); Postgres keeps its password.
- Java: Bouncy Castle's TLS provider for these links only. Python, Postgres and Redis: OpenSSL 3.5.
- Postgres 16 to 18 for `ssl_groups`, the first version that can be limited to the hybrid.

## Alternatives
- **Classical certificates (P-256) with the ML-KEM hybrid.** Simpler, and enough against recorded
  traffic. Rejected because every component here already handles ML-DSA, and an internal authority
  is the one place where post-quantum certificates work today.
- **A service mesh or sidecars doing TLS.** Hides the settings in another product; still classical
  certificates in most meshes.
- **Wait for Java's own TLS to support ML-KEM.** Keeps the links plain for an unknown time.

## Consequences
- An extra service at start-up and a new volume; internal certificates renew themselves.
- libpq's SCRAM channel binding can't hash an ML-DSA certificate: Python clients disable it.
- Prometheus can't check ML-DSA certificates: the quant engine serves metrics on a plain port.
- nginx to the API stays plain HTTP on the internal network (see docs/signed-records.md).
- Upgrading needs a fresh database volume (Postgres 16 data can't be opened by 18).
