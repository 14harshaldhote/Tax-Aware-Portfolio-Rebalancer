#!/usr/bin/env bash
# Checks the running stack's front door (docker compose up first):
#   1. a new client gets the quantum-safe hybrid key exchange X25519MLKEM768,
#   2. an older client that doesn't offer ML-KEM still connects (X25519, and P-256 over TLS 1.2),
#   3. plain HTTP only redirects to HTTPS,
#   4. Spring, the quant engine, Postgres and Redis can't be reached from outside the compose network,
#   5. inside the network, Postgres, Redis and the quant engine speak only TLS 1.3 with X25519MLKEM768
#      and ML-DSA certificates, and refuse plain connections, classical-only clients and clients
#      without a certificate from the internal authority.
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

# --- Inside the compose network, from the seed service's container (OpenSSL 3.5, the worker's certificate).
inside() { docker compose run --rm --no-deps -T --entrypoint sh seed -c "$1" 2>/dev/null; }

internal() {   # internal <name> <host:port> <extra s_client options>
  out=$(inside "openssl s_client -connect $2 -CAfile /pki/ca.crt -verify_hostname ${2%%:*} $3 </dev/null 2>&1")
  group=$(printf '%s\n' "$out" | sed -n 's/.*Negotiated TLS1.3 group: *\([A-Za-z0-9-]*\).*/\1/p' | head -n 1)
  sig=$(printf '%s\n' "$out" | sed -n 's/.*Peer signature type: *\([a-z0-9]*\).*/\1/p' | head -n 1)
  verified=$(printf '%s\n' "$out" | grep -c "Verify return code: 0 (ok)")
  if [ "$group" = X25519MLKEM768 ] && [ "$sig" = mldsa65 ] && [ "$verified" -ge 1 ]; then
    echo "PASS  inside: $1 -> $group, certificate $sig, verified"
  else
    echo "FAIL  inside: $1 -> group '${group:-none}', certificate '${sig:-none}'"
    failures=$((failures + 1))
  fi
}

refused() {   # refused <what> <python statement that must fail>
  if inside "python -c \"$2\"" >/dev/null; then
    echo "FAIL  inside: $1 was accepted"
    failures=$((failures + 1))
  else
    echo "PASS  inside: $1 is refused"
  fi
}

internal "Postgres"            postgres:5432 "-starttls postgres"
internal "Redis"               redis:6379    "-cert /pki/tls.crt -key /pki/tls.key"
internal "quant engine"        quant:8000    "-cert /pki/tls.crt -key /pki/tls.key"

PG="import psycopg; psycopg.connect('postgresql://rebalancer:rebalancer@postgres:5432/rebalancer"
refused "Postgres without TLS"               "$PG?sslmode=disable')"
refused "Redis without TLS"                  "import redis; redis.Redis(host='redis').ping()"
refused "Redis without a client certificate" "import redis; redis.Redis(host='redis', ssl=True, ssl_ca_certs='/pki/ca.crt').ping()"
refused "quant engine without TLS"           "import urllib.request; urllib.request.urlopen('http://quant:8000/health', timeout=5)"
refused "quant engine without a client certificate" "import ssl, urllib.request; urllib.request.urlopen('https://quant:8000/health', timeout=5, context=ssl.create_default_context(cafile='/pki/ca.crt'))"
for target in "postgres:5432 -starttls postgres" "redis:6379" "quant:8000"; do   # a client without ML-KEM
  out=$(inside "openssl s_client -connect $target -groups X25519:P-256 -cert /pki/tls.crt -key /pki/tls.key </dev/null 2>&1")
  if printf '%s\n' "$out" | grep -Eq "Negotiated TLS1.3 group: (X25519|secp256r1)|Server Temp Key"; then
    echo "FAIL  inside: ${target%% *} accepted a classical key exchange"
    failures=$((failures + 1))
  else
    echo "PASS  inside: ${target%% *} refuses a classical key exchange"
  fi
done

[ "$failures" -eq 0 ] && echo "All TLS and port checks passed" || echo "$failures check(s) failed"
exit "$failures"
