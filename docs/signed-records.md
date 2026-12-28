# Quantum-safe records and connections

Two additions protect what an advisory firm has to be able to prove for years:

| What | In plain words | How |
| --- | --- | --- |
| **Quantum-safe HTTPS** | Traffic between the browser and the app can't be recorded now and decrypted later by a quantum computer | nginx offers the hybrid key exchange **X25519MLKEM768** (ML-KEM-768, FIPS 203, plus X25519) |
| **Quantum-safe signed records** | Every trade, approval, yearly tax statement and audit checkpoint carries a signature, so a change made in the database is caught | **Hybrid ML-DSA-65 (FIPS 204) + Ed25519** signatures, both checked, via Bouncy Castle |

## The truth about the database

**Signing does not stop the database from being broken into.** It makes any change to a signed
record, or to the rows it describes, **show up**, because the attacker doesn't have the signing key.

| Danger | What protects against it |
| --- | --- |
| Someone breaks into the database | Parameterised queries, Postgres not published outside the compose network, least-privilege accounts, strong passwords |
| Someone edits a trade, a lot closure or an approver | **Hybrid ML-DSA + Ed25519 signature** over the facts, checked against the rows before every report and download |
| Someone reads stolen data | Encrypted client fields (`FieldCipher`, AES-256-GCM) and encrypted backups |
| Someone records traffic to decrypt later | **ML-KEM HTTPS** |

The private key is never stored in Postgres, so this works the same on any database.

## Why and where

| Where | Why | Change |
| --- | --- | --- |
| Browser to nginx | Sign-ins, holdings and tax data can be recorded now and decrypted later | ML-KEM + X25519 |
| Inside the stack (nginx, API, quant engine, worker, Postgres, Redis) | The same data crosses these links, and they leave the machine once the database or Redis is a cloud service | ML-KEM key exchange and ML-DSA certificates, mutual |
| Proposals from the quant engine, queue messages | Whoever can write to Postgres or Redis could change a proposal before approval, or queue fake work | ML-DSA + Ed25519, per service key |
| Database backups | Kept for years and copied off the machine, so "record now, decrypt later" applies most of all | age to an ML-KEM-768 + X25519 key, private half offline ([operations.md](operations.md#backups)) |
| Container images | Proves the image you run is the one CI built, with the parts its SBOM lists | ML-DSA + Ed25519 over the SBOM manifest; cosign (ECDSA, classical) on GHCR ([supply-chain.md](supply-chain.md)) |
| Booked trades and approvals | A firm must prove for years who approved what, at what price | ML-DSA + Ed25519 |
| Yearly tax statement | An accountant relies on it without trusting the firm's server | ML-DSA + Ed25519 |
| Audit trail | Hash-chained already; a superuser could rebuild the chain, a signed checkpoint can't be rebuilt | ML-DSA + Ed25519 |
| Passwords (BCrypt), field encryption (AES-256), session tokens (HMAC-SHA256) | Symmetric and hash-based: not broken by known quantum attacks | Leave |
| TLS certificate, a future identity provider | Depend on certificate authorities and other companies | Leave, and say so |

## What is signed

| Record | Signed when | Holds | Checked before |
| --- | --- | --- | --- |
| `TRADE` | Every buy or sell booked through the API, in the same transaction | Trade id, account, security, side, quantity, price, date, reason, run, who placed it, each lot closed (quantity, basis, proceeds, gain, term) | The tax report, the record download |
| `RUN_APPROVAL` | When a proposal is approved | Proposer, approver, decision time, the trades it booked, the estimates shown to the approver | The tax report, the record download |
| `TAX_STATEMENT` | On request, once, for a finished year | The household's netted figures for that year | The statement download |
| `AUDIT_CHECKPOINT` | Nightly (and on demand by an admin) | Last audit event id, its hash, the number of events up to it | The integrity report |

Each record's payload is canonical JSON: sorted keys, decimals without trailing zeros, UTC times.
It holds a gapless **record number**, the **key id**, the **algorithm**, the **subject** (for
example `trade:42`) and the facts. Those exact bytes are stored with the signature in
`signed_record`. A record can be checked by anyone who has the public key.

Facts that legitimately change later are left out: a wash-sale deferral can grow when a later
purchase matches a loss, and a lot's basis can be adjusted. The yearly statement covers the result.

## How a check works

Before a report or a download, each record must pass every step:

1. It exists and is signed.
2. Its key id is one the app's **configuration** trusts (not the database).
3. The signature verifies with the algorithm **configured for that key id**.
4. The payload names this very subject, record number and key.
5. The facts in it still match the rows in Postgres.

Any failure blocks the action (409), writes `RECORD_CHECK_FAILED` to the audit trail in its own
transaction, logs on the `SECURITY_ALERT` logger and raises the `SignedRecordCheckFailed`
Prometheus alert. `GET /api/v1/admin/integrity` checks everything at once, and runs nightly.

## How someone may try to get around it

| Attack | What blocks it |
| --- | --- |
| Change a price, quantity or gain in Postgres | The record no longer matches the rows: blocked |
| Change the payload or signature | The signature fails |
| Copy a valid record onto another trade | The trade id is inside the signed payload: blocked |
| Swap in their own public key | Public keys come from app configuration, never from the database |
| Re-sign with their own key | Their key id isn't trusted, or the trusted key doesn't verify it |
| Remove the signature | No signature, no pass |
| Ask for a weaker algorithm | The algorithm is fixed per key id in configuration; Bouncy Castle refuses a key of another parameter set |
| Change who approved a proposal | The approval record names proposer and approver: blocked |
| Delete a record | A signature can't catch this, so record numbers have no gaps and the integrity report lists any missing one. The table is also append-only by trigger |
| Switch `record_required` off on a trade | Records already issued for the account are checked anyway; a deleted one leaves a gap |
| Rebuild the hash-chained audit trail | The signed nightly checkpoint no longer matches |
| Skip nginx and talk to Spring directly | Spring, the quant engine, Postgres and Redis have no published ports |
| Listen on the network inside the stack | Every link there is TLS 1.3 with X25519MLKEM768 and ML-DSA certificates, nginx to the API included; the metrics scrapes use the same key exchange |
| Pose as the quant engine, Postgres or Redis | Clients check the server's ML-DSA certificate against the internal authority and its host name |
| Call the quant engine or queue a job in Redis from a container that shouldn't | Both require a client certificate from the internal authority; Redis has no plain port |
| Take over the API server | **Not stopped:** whoever runs code there holds the key and can sign fakes. A separate signing service with its own key, limits and log reduces the damage (`RecordSigner` is the seam for it) |

## Backup plans

| If this fails | Use |
| --- | --- |
| ML-KEM is broken | X25519 is still in the hybrid, so traffic is no worse off than today |
| ML-DSA is broken | Every new signature is hybrid, so the Ed25519 half still has to be forged: a broken ML-DSA alone forges nothing, against anyone without a quantum computer. To get post-quantum strength back, SLH-DSA (FIPS 205, hash based, different maths, bigger signatures) is already allowed: make a new key with `RecordTool keygen k2 SLH-DSA-SHA2-128S` (see Keys) |
| A key is stolen | Make a new key id, switch to it, keep the old public key only to read history; review records signed since the theft against broker statements |
| Signing is down | The trade is still booked; its record is kept as PENDING and signed within a minute of signing coming back, but only if the facts still match. Downloads answer 503 meanwhile |

## Keys

**Development:** with no key configured, the app makes one and keeps it in the file named by
`SIGNING_DEV_KEY_FILE` (Compose puts it on the `signing-dev` volume), so records survive a restart.
Tests use a key that lives only in memory.

**Production:** make a key, put the private half in a secret store, and refuse to start without it.

```bash
# from the API image (no database needed)
docker compose run --rm --no-deps --entrypoint java api \
  -Dloader.main=com.taxaware.rebalancer.signing.tool.RecordTool -cp /app/app.jar \
  org.springframework.boot.loader.launch.PropertiesLauncher keygen k1
```

It prints `SIGNING_CURRENT_KEY_ID`, `SIGNING_PRIVATE_KEY` (secret store only, never git) and the
public key as `REBALANCER_SIGNING_KEYS_K1_ALGORITHM` / `REBALANCER_SIGNING_KEYS_K1_PUBLICKEY`
(app configuration). Also set `SIGNING_KEY_REQUIRED=true`. On start the app checks that the
private key matches its public key.

**Key change:** make `k2`, add its public key, point `SIGNING_CURRENT_KEY_ID` at it, and keep
`k1`'s public key listed so old records still verify.

## Checking a record without trusting the server

1. Get the public keys: `GET /api/v1/signing-keys` (no sign-in). An auditor should get them from
   the firm through a second channel too, so a compromised server can't hand out its own.
2. Download a record: `GET /api/v1/portfolios/{id}/trades/{tradeId}/record`,
   `GET /api/v1/optimizations/{runId}/record` or `GET /api/v1/portfolios/{id}/tax-statements/{year}`.
3. Check it offline:

```bash
docker compose run --rm --no-deps -v "$PWD:/work" --entrypoint java api \
  -Dloader.main=com.taxaware.rebalancer.signing.tool.RecordTool -cp /app/app.jar \
  org.springframework.boot.loader.launch.PropertiesLauncher verify /work/record.json /work/keys.json
```

It prints `VALID` with the signed content, or `INVALID` and why.

## Quantum-safe HTTPS

`web/nginx.conf` offers `ssl_ecdh_curve X25519MLKEM768:X25519:secp256r1:secp384r1` (needs OpenSSL
3.5, which the nginx Alpine image has). Current Chrome, Edge, Firefox and Safari negotiate
`X25519MLKEM768`; older clients fall back to X25519 or P-256 and still connect. Port 3000 only
redirects to `https://localhost:3443`. With no certificate mounted at `/etc/nginx/tls`, a
self-signed one for `localhost` is made at start-up; in production mount the real one there.

`ops/tls/check-quantum-safe-tls.sh` proves it against the running stack, and runs in CI:

```
PASS  -tls1_3 -groups X25519MLKEM768:X25519 -> X25519MLKEM768
PASS  -tls1_3 -groups X25519 -> X25519
PASS  -tls1_2 -groups X25519:P-256 -> X25519
PASS  -tls1_2 -groups P-256 -> ECDH
PASS  http://localhost:3000 redirects to HTTPS
PASS  port 8080 is closed from outside
PASS  port 8000 is closed from outside
PASS  port 5432 is closed from outside
PASS  port 6379 is closed from outside
```

The certificate's own signature is still classical (ECDSA P-256): post-quantum certificates depend
on certificate authorities and browsers, which don't issue or accept them yet. That only matters
for an attacker who can break it **during** a connection, which a recording attacker can't.

## Inside the stack

Every link inside the Compose network is post-quantum on both counts: **X25519MLKEM768** agrees the
key and **ML-DSA-65** certificates prove who is on each end. There is no fallback here, because
every client and server is ours: TLS 1.3 and the hybrid group only.

| Link | Server | Client checks | Server checks |
| --- | --- | --- | --- |
| API to quant engine | uvicorn (OpenSSL 3.5) | ML-DSA certificate, name `quant` | client certificate from the internal authority |
| API, worker, seed job to Postgres 18 | Postgres, `ssl_groups=X25519MLKEM768`, `hostssl` only | ML-DSA certificate, name `postgres` (`verify-full`) | password (SCRAM) |
| API, quant engine, worker to Redis | Redis, TLS port only | ML-DSA certificate, name `redis` | client certificate (Redis's only authentication here) |
| nginx to the API | Spring on 8443 (Bouncy Castle TLS in Tomcat); plain 8080 listens on 127.0.0.1 only | ML-DSA certificate, name `api` | the API's own sign-in |
| Prometheus to the API and the quant engine | API 8443, quant engine 9100 | ECDSA certificate from the metrics authority (see below) | nothing: metrics only |

- **The authority:** `ops/pki/make-internal-certs.sh`, run once by the `pki` service, makes an
  ML-DSA-65 certificate authority and one certificate per service in the `pki` volume. Each service
  mounts only its own folder; the authority's key stays in `/pki/ca`. Certificates last a year and
  are renewed on start when under 30 days are left.
- **Java:** Java 21's own TLS has neither ML-KEM nor ML-DSA, so `pqtls/PqTls` builds a context on
  Bouncy Castle's TLS provider and hands it to the three clients: the JDBC driver (through
  `PostgresSocketFactory`, named in the JDBC URL), Lettuce for Redis, and the quant client. Nothing
  is registered globally.
- **Python and Redis:** OpenSSL 3.5 does both already; `ops/tls/openssl-internal.cnf` (via
  `OPENSSL_CONF`) takes away everything but TLS 1.3 and the hybrid group.
- **Two catches:** libpq's SCRAM channel binding needs a hash from the certificate's signature, and
  ML-DSA has none, so Python clients set `channel_binding=disable` (the certificate is still checked
  in full). Prometheus's Go TLS can't check ML-DSA certificates yet: see the metrics links below.
- **nginx to the API:** `pqtls/ServerTls` gives Tomcat a Bouncy Castle TLS context for an extra
  HTTPS connector on 8443 (`rebalancer.server-tls`), TLS 1.3 and X25519MLKEM768 only. nginx checks
  the API's ML-DSA certificate against the internal authority (`proxy_ssl_verify`, signature
  algorithms `mldsa65:mldsa87:mldsa44`). The plain port 8080 listens on 127.0.0.1 only, for the
  container's health check.
- **The metrics links:** Prometheus (v3, `GODEBUG=tlsmlkem=1`) scrapes the API on 8443 and the
  quant engine on 9100 with the X25519MLKEM768 key exchange, so nothing scraped can be recorded now
  and decrypted later. Go's TLS can't check ML-DSA certificates yet, so both servers also hold an
  ECDSA certificate from a separate **metrics authority** (in the `pki` volume, signs nothing else),
  and a client that only offers ECDSA signatures gets that one. Only who the server is gets proven
  classically on these links. When Go can check ML-DSA, drop the metrics authority.
- **Tracing** (the optional Jaeger link) is plain HTTP inside the network: it carries timings and
  request paths, not client data.

## Signed results and queue messages

TLS protects a link, not what is stored at either end or what waits in Redis. So the services also
sign the data itself with a **hybrid ML-DSA-65 + Ed25519** signature (see below), each with its own
key from the `pki` service (`/pki/keys`; each service gets its private key as `sign.key` and every
public key under `trusted/`, each file holding the ML-DSA block then the Ed25519 block). The quant
engine and its worker sign as `quant`, the API as `api`.

- **Results:** the quant engine signs each solved proposal together with the run id, portfolio id,
  portfolio version and key id (`optimization_run.result_signed`, `result_signature`,
  `result_key_id`, migration V12). The API checks it before it shows or approves a proposal: signed
  by `quant`, for this very run, and the same as the stored result. Approval books the trades from
  the signed copy. Anything else is refused with 409 and written to the audit trail as
  `RESULT_CHECK_FAILED`, so a proposal edited in Postgres can't be approved.
- **Queue messages:** every message on every stream carries `sk` (key id), `mid` (unique id), `ts`
  (time) and `sig` (over every other field and the stream name). The worker takes
  `optimization.requested` only from `api`; the API takes `optimization.completed` and
  `prices.eod.loaded` only from `quant` (or its own replays). A message that is unsigned, changed,
  from the wrong service, older than a week or a copy of one already seen (Redis remembers each
  `mid` for a week) is not handled: it is parked on the dead-letter stream with a `refused:` error
  and logged as `SECURITY_ALERT FORGED_MESSAGE`. Such a message can't be replayed, because replay
  would sign it with the API's key and make it genuine.
- **The encoding:** sorted `len:key,len:value,` pairs after `v1;`, lengths in UTF-8 bytes
  (`SignedMap` in Java, `encode` in `app/signing.py`). A shared test vector keeps both sides equal.
- **Off switch:** `rebalancer.service-keys.enabled` (API) and `SIGNING_KEY_FILE` (Python). Compose
  turns both on; with them off nothing is signed or checked.

`ops/tls/check-quantum-safe-tls.sh` checks all of this against the running stack: each server
negotiates X25519MLKEM768 with an ML-DSA certificate (ECDSA on the metrics links), and each refuses
a plain connection, a classical-only client and a client without a certificate.

## Hybrid signatures

New keys sign with **ML-DSA-65 and Ed25519 together** (`ML-DSA-65+ED25519`): both signatures over
the same bytes, joined as a 4-byte big-endian length, the ML-DSA part, then the Ed25519 part, and a
signature counts only if both parts verify. The same rule holds for records, proposals, queue
messages and the release manifest.

- **Why:** ML-DSA protects against a quantum computer; Ed25519 has had decades of attacks. If a flaw
  turns up in ML-DSA (it is new maths, and new implementations), the Ed25519 half still has to be
  forged, which today nobody can. Breaking these records needs both a working quantum computer and a
  flaw in ML-DSA.
- **No downgrade:** the algorithm comes from the key, never from the record or message. A key that
  is hybrid only verifies hybrid signatures; a lone ML-DSA signature, a cut-off signature or either
  half from another key is refused (`HybridSignatureTest`, `HybridServiceKeysTest`,
  `tests/test_signing.py`).
- **Older keys:** a record signed with a plain ML-DSA-65 key keeps verifying with that key, and a
  `pki` volume made before this change gets the Ed25519 half added on the next start.
- **Size:** 3,377 bytes a signature (3,309 for ML-DSA-65, 64 for Ed25519, 4 for the length).

## Tests

`SignedRecordsTests`, `SigningOutageTests` and `RecordCryptoTest` (22 tests) cover the plan:

- A real record passes, on the server, with the published key and in the offline checker
- One changed byte, an attacker's key, an unknown key id or a deleted record fails
- A record copied onto another trade fails
- A price edited directly in Postgres blocks the tax report and the download, with an alert
- Another user's record is refused
- A swapped approver is caught
- A tax statement stops downloading once the ledger under it changes; only finished years, once
- A rebuilt audit chain is caught by the signed checkpoint
- Old records pass after a key change; a weaker algorithm under the same key id is refused
- SLH-DSA works as the backup
- Signing down: the trade is kept, the record waits, and is signed later only if nothing changed
- All 134 tests that existed before still pass
- `InternalTlsTest` (10 tests): mutual TLS with ML-KEM and ML-DSA connects; a server without the
  hybrid group, a classical certificate, another authority's certificate, the wrong host name and a
  client without a certificate are all refused; HTTP to the quant engine works over it
- `SignedResultsTest`, `MessageSigningTest`, `SignedMapTest` (22 tests) and `test_signing.py`
  (13 tests): a properly signed proposal is approved; an unsigned one, one edited in the database,
  one signed for another run, one signed by the API's key and one signed by a stranger are refused
  with an alert; a changed, moved, unsigned, old or replayed message and a stranger using a trusted
  key name are refused; the worker parks a forged request without solving it; a forged message
  can't be replayed; Java and Python make the same bytes

## The thinking behind it

- **Assume the database will be breached.** Then ask what the attacker still can't do.
- **Keep the lock and the key apart:** data in Postgres, key in a secret store, public keys in config.
- **Don't trust one algorithm:** every record names a key id, so the algorithm can change later.
- **Change only what's at risk:** symmetric crypto and hashes stay as they are.

**A likely interview question:** "Why not just use HMAC?" If only the firm ever checks its own
records, HMAC is enough and simpler. ML-DSA is worth it because **clients, accountants and
auditors** check these records: they need only the public key, and holding it doesn't let them
forge one. That's why the public key download and the offline checker exist.
