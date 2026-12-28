#!/usr/bin/env bash
# Checks the running stack's front door (docker compose up first):
#   1. a new client gets the quantum-safe hybrid key exchange X25519MLKEM768,
#   2. an older client that doesn't offer ML-KEM still connects (X25519, and P-256 over TLS 1.2),
#   3. plain HTTP only redirects to HTTPS,
#   4. Spring, the quant engine, Postgres and Redis can't be reached from outside the compose network.
# The TLS probes run OpenSSL 3.5 from the web image itself, so the host's OpenSSL version doesn't matter.
set -u
HOST=${TLS_HOST:-localhost}
PORT=${TLS_PORT:-3443}
IMAGE=${WEB_IMAGE:-tax-aware-portfolio-rebalancer-web}
failures=0

probe() {   # probe <expected group> <openssl s_client options...>
  expected=$1
  shift
  out=$(docker run --rm --network host --entrypoint openssl "$IMAGE" s_client -connect "$HOST:$PORT" \
        -servername "$HOST" "$@" </dev/null 2>&1)
  group=$(printf '%s\n' "$out" | sed -n 's/.*\(Negotiated TLS1.3 group\|Server Temp Key\|Peer Temp Key\): *\([A-Za-z0-9-]*\).*/\2/p' | head -n 1)
  if printf '%s\n' "$out" | grep -q "^CONNECTED" && [ "$group" = "$expected" ]; then
    echo "PASS  $* -> $group"
  else
    echo "FAIL  $* -> expected $expected, got '${group:-no connection}'"
    failures=$((failures + 1))
  fi
}

probe X25519MLKEM768 -tls1_3 -groups X25519MLKEM768:X25519   # what Chrome, Firefox and Safari send
probe X25519        -tls1_3 -groups X25519                   # an older client without ML-KEM
probe X25519        -tls1_2 -groups X25519:P-256             # TLS 1.2 client (P-256 too: the certificate is P-256)
probe ECDH          -tls1_2 -groups P-256                    # an old TLS 1.2 client with only P-256

redirect=$(curl -s -o /dev/null -w '%{http_code} %{redirect_url}' "http://$HOST:3000/" || true)
case "$redirect" in
  "301 https://$HOST:$PORT/") echo "PASS  http://$HOST:3000 redirects to HTTPS" ;;
  *) echo "FAIL  http://$HOST:3000 should redirect to https://$HOST:$PORT/, got '$redirect'"; failures=$((failures + 1)) ;;
esac

for port in 8080 8000 5432 6379; do   # API, quant engine, Postgres, Redis
  if (exec 3<>"/dev/tcp/127.0.0.1/$port") 2>/dev/null || nc -z 127.0.0.1 "$port" 2>/dev/null; then
    echo "FAIL  port $port answers from outside the compose network"
    failures=$((failures + 1))
  else
    echo "PASS  port $port is closed from outside"
  fi
done

[ "$failures" -eq 0 ] && echo "All TLS and port checks passed" || echo "$failures check(s) failed"
exit "$failures"
