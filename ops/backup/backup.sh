#!/bin/sh
# One encrypted backup of the database: pg_dump (custom format) piped straight into age, so the
# plain dump never touches the disk. Only post-quantum recipients (age1pq1..., hybrid ML-KEM-768 +
# X25519, made with `age-keygen -pq`) are accepted: a backup kept for years must not be readable by
# a quantum computer later. The matching private key stays offline; this job never sees it.
#
# Recipients: BACKUP_RECIPIENTS (space separated) or /etc/backup/recipients.txt (one per line).
# Output: $BACKUP_DIR/rebalancer-<UTC time>.dump.age and a .sha256 next to it; keeps the newest
# $BACKUP_KEEP (default 14). Connection: the usual PG* variables, over the stack's TLS.
set -eu
set -o pipefail

OUT=${BACKUP_DIR:-/backups}
KEEP=${BACKUP_KEEP:-14}
RECIPIENTS=$(mktemp)
trap 'rm -f "$RECIPIENTS"' EXIT

if [ -n "${BACKUP_RECIPIENTS:-}" ]; then
  for r in $BACKUP_RECIPIENTS; do echo "$r"; done > "$RECIPIENTS"
elif [ -f /etc/backup/recipients.txt ]; then
  grep -v '^[[:space:]]*\(#\|$\)' /etc/backup/recipients.txt > "$RECIPIENTS" || true
fi
if [ ! -s "$RECIPIENTS" ]; then
  echo "backup: no recipient. Make a key with ops/backup/make-backup-key.sh and set BACKUP_RECIPIENTS." >&2
  exit 2
fi
while read -r r; do
  case "$r" in
    age1pq1*) ;;
    *) echo "backup: refusing recipient $(echo "$r" | cut -c1-12)...: not post-quantum (needs age1pq1, from age-keygen -pq)" >&2; exit 2 ;;
  esac
done < "$RECIPIENTS"

mkdir -p "$OUT"
name="rebalancer-$(date -u +%Y%m%dT%H%M%SZ).dump.age"
pg_dump --format=custom --no-owner --no-privileges | age --encrypt -R "$RECIPIENTS" -o "$OUT/$name.partial"
mv "$OUT/$name.partial" "$OUT/$name"
(cd "$OUT" && sha256sum "$name" > "$name.sha256")
echo "backup: wrote $OUT/$name ($(wc -c < "$OUT/$name") bytes) for $(wc -l < "$RECIPIENTS") recipient(s)"

# Retention: newest $KEEP backups stay.
ls -1t "$OUT"/rebalancer-*.dump.age 2>/dev/null | tail -n +"$((KEEP + 1))" | while read -r old; do
  rm -f "$old" "$old.sha256"
  echo "backup: removed old $(basename "$old")"
done
