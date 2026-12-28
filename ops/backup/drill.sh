#!/bin/sh
# Restore drill, run in CI after the end-to-end tests: make a throwaway post-quantum key, back the
# database up with it, check the file is age-encrypted to an ML-KEM recipient and unreadable
# without the key, restore it into a scratch database and compare every table's row count.
set -eu
set -o pipefail

work=$(mktemp -d)
trap 'rm -rf "$work"; dropdb --if-exists rebalancer_restore_drill >/dev/null 2>&1 || true' EXIT

age-keygen -pq -o "$work/identity" 2>/dev/null
BACKUP_RECIPIENTS=$(age-keygen -y "$work/identity") BACKUP_DIR="$work/out" backup.sh
file=$(ls "$work"/out/rebalancer-*.dump.age)

head -c 200 "$file" | grep -q "^-> mlkem768x25519 " \
  || { echo "drill: backup is not encrypted to an ML-KEM recipient" >&2; exit 1; }
if age-keygen -pq -o "$work/other" 2>/dev/null && age --decrypt -i "$work/other" "$file" >/dev/null 2>&1; then
  echo "drill: another key could decrypt the backup" >&2; exit 1
fi
printf 'x' | dd of="$file" bs=1 seek=400 count=1 conv=notrunc 2>/dev/null
if restore.sh "$file" "$work/identity" rebalancer_restore_drill >/dev/null 2>&1; then
  echo "drill: a changed backup was restored" >&2; exit 1
fi
rm -rf "$work/out"
BACKUP_RECIPIENTS=$(age-keygen -y "$work/identity") BACKUP_DIR="$work/out" backup.sh >/dev/null
file=$(ls "$work"/out/rebalancer-*.dump.age)
dropdb --if-exists rebalancer_restore_drill
restore.sh "$file" "$work/identity" rebalancer_restore_drill

counts() {
  psql -d "$1" -tA -F' ' -c "SELECT format('%s.%s', schemaname, relname) FROM pg_stat_user_tables ORDER BY 1" |
    while read -r t; do echo "$t $(psql -d "$1" -tAc "SELECT count(*) FROM $t")"; done
}
counts "$PGDATABASE" > "$work/source"
counts rebalancer_restore_drill > "$work/restored"
if ! diff -u "$work/source" "$work/restored"; then
  echo "drill: restored row counts differ" >&2; exit 1
fi
echo "drill: PASS ($(wc -l < "$work/source") tables, $(awk '{s+=$2} END {print s}' "$work/source") rows match)"
