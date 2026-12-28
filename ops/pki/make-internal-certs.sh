#!/bin/sh
# Private certificate authority for the links inside the stack, and the services' signing keys (API, quant engine, worker, Postgres,
# Redis). Every certificate is ML-DSA-65, so these links are post-quantum end to end: ML-DSA proves
# who is on the other side and ML-KEM (X25519MLKEM768) agrees the key.
#
# Runs once as the `pki` service and writes to the `pki` volume. Re-running keeps the authority and
# only renews certificates that are missing or expire within 30 days. Each service mounts only its
# own folder (tls.crt, tls.key, ca.crt); the authority's private key never leaves /pki/ca.
#
# Needs OpenSSL 3.5 or later (ML-DSA). The quant image has it.
set -eu

OUT=${PKI_DIR:-/pki}
DAYS_CA=3650
DAYS=365
ALG=${PKI_ALGORITHM:-ML-DSA-65}

openssl version | grep -Eq 'OpenSSL 3\.([5-9]|[1-9][0-9])' || { echo "OpenSSL 3.5 or later needed for $ALG" >&2; exit 1; }

umask 077
mkdir -p "$OUT/ca"
if [ ! -s "$OUT/ca/ca.key" ]; then
  openssl genpkey -algorithm "$ALG" -out "$OUT/ca/ca.key"
  openssl req -x509 -new -key "$OUT/ca/ca.key" -days "$DAYS_CA" -subj "/CN=rebalancer internal CA" \
    -addext "basicConstraints=critical,CA:TRUE,pathlen:0" -addext "keyUsage=critical,keyCertSign,cRLSign" \
    -out "$OUT/ca/ca.crt"
  echo "pki: new internal CA ($ALG)"
fi

# issue NAME OWNER(uid:gid) DNS-NAMES...
issue() {
  name=$1; owner=$2; shift 2
  dir="$OUT/$name"
  mkdir -p "$dir"
  if [ -s "$dir/tls.crt" ] && openssl x509 -in "$dir/tls.crt" -noout -checkend $((30 * 86400)) >/dev/null \
     && openssl verify -CAfile "$OUT/ca/ca.crt" "$dir/tls.crt" >/dev/null 2>&1; then
    return 0
  fi
  san=""
  for d in "$@"; do san="${san:+$san,}DNS:$d"; done
  openssl genpkey -algorithm "$ALG" -out "$dir/tls.key"
  openssl req -new -key "$dir/tls.key" -subj "/CN=$name" -out "$dir/tls.csr"
  printf 'subjectAltName=%s\nbasicConstraints=critical,CA:FALSE\nkeyUsage=critical,digitalSignature\nextendedKeyUsage=serverAuth,clientAuth\n' \
    "$san" > "$dir/ext.cnf"
  openssl x509 -req -in "$dir/tls.csr" -CA "$OUT/ca/ca.crt" -CAkey "$OUT/ca/ca.key" -CAcreateserial \
    -days "$DAYS" -extfile "$dir/ext.cnf" -out "$dir/tls.crt" 2>/dev/null
  rm -f "$dir/tls.csr" "$dir/ext.cnf"
  cp "$OUT/ca/ca.crt" "$dir/ca.crt"
  chown "$owner" "$dir" "$dir/tls.key" "$dir/tls.crt" "$dir/ca.crt"
  chmod 0700 "$dir"; chmod 0600 "$dir/tls.key"; chmod 0644 "$dir/tls.crt" "$dir/ca.crt"
  echo "pki: issued $name ($*)"
}

# signing_key ID: an ML-DSA-65 key for signing results and queue messages (seed-only PKCS#8, the
# form both Bouncy Castle and Python's cryptography read), kept once in /pki/keys.
signing_key() {
  mkdir -p "$OUT/keys"
  if [ ! -s "$OUT/keys/$1.key" ]; then
    openssl genpkey -provparam ml-dsa.output_formats=seed-only -algorithm ML-DSA-65 -out "$OUT/keys/$1.key"
    openssl pkey -in "$OUT/keys/$1.key" -pubout -out "$OUT/keys/$1.pub"
    echo "pki: new signing key $1 (ML-DSA-65)"
  fi
}

# give_key FOLDER ID: the folder's service signs as ID and trusts every public key.
give_key() {
  dir="$OUT/$1"
  cp "$OUT/keys/$2.key" "$dir/sign.key"
  chmod 0600 "$dir/sign.key"
  mkdir -p "$dir/trusted"
  cp "$OUT"/keys/*.pub "$dir/trusted/"
  chmod 0755 "$dir/trusted"; chmod 0644 "$dir"/trusted/*.pub
}

issue postgres 70:70   postgres localhost    # uid 70 = postgres in the Alpine image
issue redis    999:1000 redis localhost      # uid 999 = redis
issue quant    0:0     quant localhost
issue worker   0:0     quant-worker seed
issue api      0:0     api

signing_key api
signing_key quant
give_key api    api
give_key quant  quant     # the quant engine and its worker sign as one service
give_key worker quant
echo "pki: ready in $OUT"
