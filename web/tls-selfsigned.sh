#!/bin/sh
# Runs before nginx starts (from /docker-entrypoint.d). With no certificate mounted at
# /etc/nginx/tls, makes a self-signed one for localhost so the stack works with no setup.
# In production, mount the real certificate and key there instead; this script then does nothing.
set -eu
dir=/etc/nginx/tls
if [ -s "$dir/tls.crt" ] && [ -s "$dir/tls.key" ]; then
  exit 0
fi
mkdir -p "$dir"
openssl req -x509 -newkey ec -pkeyopt ec_paramgen_curve:P-256 -nodes -days 365 \
  -subj "/CN=localhost" -addext "subjectAltName=DNS:localhost,IP:127.0.0.1" \
  -keyout "$dir/tls.key" -out "$dir/tls.crt" 2>/dev/null
chmod 600 "$dir/tls.key"
echo "tls-selfsigned: no certificate mounted, made a self-signed one for localhost (development only)"
