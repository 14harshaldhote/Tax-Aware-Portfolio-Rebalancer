#!/usr/bin/env bash
# Copies the API's, the quant engine's and the worker's internal certificates out of the pki volume into ./.pki
# (git-ignored), so a service run by hand on this machine can reach the Compose Postgres, Redis and
# quant engine, which accept only post-quantum TLS. Start the stack with docker-compose.dev.yml
# first, so their ports are published on 127.0.0.1. Prints the environment to use.
set -euo pipefail
cd "$(dirname "$0")/../.."
mkdir -p .pki
docker compose run --rm --no-deps -T -v "$PWD/.pki:/out" --entrypoint sh pki -c \
  "cp -r /pki/api /pki/quant /pki/worker /out/ && chown -R $(id -u):$(id -g) /out && chmod 600 /out/*/tls.key"
P=$PWD/.pki
cat <<EOF
# Spring API (mvn spring-boot:run):
export SPRING_DATASOURCE_URL='jdbc:postgresql://localhost:5432/rebalancer?sslmode=verify-full&sslfactory=com.taxaware.rebalancer.pqtls.PostgresSocketFactory'
export QUANT_BASE_URL=https://localhost:8000
export REBALANCER_INTERNAL_TLS_ENABLED=true
export REBALANCER_INTERNAL_TLS_CA_FILE=$P/api/ca.crt
export REBALANCER_INTERNAL_TLS_CERT_FILE=$P/api/tls.crt
export REBALANCER_INTERNAL_TLS_KEY_FILE=$P/api/tls.key

# Python (quant engine, worker, seed, psql):
export DATABASE_URL='postgresql+psycopg://rebalancer:rebalancer@localhost:5432/rebalancer?sslmode=verify-full&sslrootcert=$P/worker/ca.crt&channel_binding=disable'
export REDIS_URL=rediss://localhost:6379/0
export TLS_CA_FILE=$P/worker/ca.crt TLS_CERT_FILE=$P/worker/tls.crt TLS_KEY_FILE=$P/worker/tls.key
# uvicorn app.main:app --reload --ssl-certfile $P/quant/tls.crt --ssl-keyfile $P/quant/tls.key --ssl-ca-certs $P/quant/ca.crt --ssl-cert-reqs 2
# psql "host=localhost dbname=rebalancer user=rebalancer sslmode=verify-full sslrootcert=$P/worker/ca.crt channel_binding=disable"
# redis-cli --tls --cacert $P/worker/ca.crt --cert $P/worker/tls.crt --key $P/worker/tls.key
EOF
