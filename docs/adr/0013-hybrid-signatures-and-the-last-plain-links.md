# 0013: Hybrid signatures, and closing the last plain links

Date: 2026-12-28. Status: accepted.

## Context

After ADRs 0010 to 0012 a review of "where is this not quantum-safe?" found five gaps:

1. Every signature was ML-DSA alone. ML-DSA is new maths with new implementations; a flaw found
   later would make records, proposals and messages forgeable with no second line.
2. nginx talked to the API in plain HTTP inside the network, carrying passwords, tokens and client
   data. ADR 0011 had left it, because Java's own TLS has no ML-KEM.
3. Prometheus scraped the API and the quant engine in plain HTTP, because its Go TLS can't check
   ML-DSA certificates.
4. A browser without ML-KEM fell back to classical X25519 silently.
5. Image signatures on GHCR (cosign) are ECDSA, and the docs didn't say so plainly.

## Decision

- **Hybrid signatures.** New keys are `ML-DSA-65+ED25519`: both signatures over the same bytes,
  joined with a length prefix, and a signature counts only if both verify. Records (`RecordCrypto`),
  service keys (`ServiceKeys`, `app/signing.py`) and the release manifest (`sign-manifest.sh`) all use
  it. The algorithm comes from the key, so a hybrid key never accepts a lone ML-DSA signature.
  Plain ML-DSA keys keep verifying what they signed; the `pki` service adds the Ed25519 half to an
  older volume. We join two standard signatures rather than use the IETF composite format: Python's
  `cryptography` has no composite support, and both sides must make identical bytes.
- **nginx to the API over post-quantum TLS.** Tomcat can take a ready-made SSL context
  (`SSLHostConfigCertificate.setSslContext`), so `ServerTls` gives it a Bouncy Castle context for an
  extra HTTPS connector on 8443: TLS 1.3, X25519MLKEM768 only, the API's ML-DSA certificate. nginx
  checks it against the internal authority. The plain port stays for the health check on 127.0.0.1.
- **Metrics over the post-quantum key exchange.** Prometheus v3 (with `GODEBUG=tlsmlkem=1`) speaks
  X25519MLKEM768. For the identity check it can't do ML-DSA, so the API and the quant engine also
  hold an ECDSA certificate from a separate metrics authority that signs nothing else. The servers'
  TLS picks the certificate by what the client offers.
- **Browser fallback made visible.** nginx answers `/tls-info` with the negotiated group; the
  dashboard warns on every page, sign-in included, when it wasn't post-quantum.
  `PUBLIC_TLS_GROUPS=X25519MLKEM768` (strict mode) refuses such browsers.
- **cosign stated as classical.** The hybrid signed manifest names every image id and is the check
  that stays good; the cosign signature is a convenience.

## Consequences

- Signatures grow from 3,309 to 3,377 bytes. Signing and checking take one Ed25519 operation more,
  far below a millisecond.
- The metrics links prove identity classically. An attacker inside the network with a quantum
  computer could pose as the API to Prometheus and feed it false counters, but could not read or
  change client data. Drop the metrics authority when Go can check ML-DSA.
- Tracing (optional Jaeger) stays plain inside the network: timings and paths, no client data.
- Still not done: an outside review. Nothing here is proven quantum-safe; it rests on NIST's
  standards and the hybrids keep today's protection if they fail.
