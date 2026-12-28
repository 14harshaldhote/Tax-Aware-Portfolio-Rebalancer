#!/bin/sh
# Make the backup key pair: run once, on a machine you trust, not on the server.
#   docker compose --profile backup run --rm --entrypoint make-backup-key.sh backup > backup-identity.txt
# Prints the private identity on stdout (store it offline: a password manager, a safe, two copies)
# and the public recipient on stderr (put it in BACKUP_RECIPIENTS or backup-keys/recipients.txt).
set -eu
tmp=$(mktemp)
trap 'rm -f "$tmp"' EXIT
age-keygen -pq -o "$tmp" 2>/dev/null
cat "$tmp"
echo "Recipient (public, safe to share): $(age-keygen -y "$tmp")" >&2
