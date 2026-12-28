#!/bin/sh
# Restore an encrypted backup: restore.sh BACKUP.dump.age IDENTITY_FILE [DATABASE]
# Checks the .sha256 if there is one, decrypts with the offline age identity and pipes the dump
# into pg_restore. DATABASE defaults to $PGDATABASE; it is created if missing. Existing objects in
# it are dropped and recreated (--clean).
set -eu
set -o pipefail

file=${1:?usage: restore.sh BACKUP.dump.age IDENTITY_FILE [DATABASE]}
identity=${2:?usage: restore.sh BACKUP.dump.age IDENTITY_FILE [DATABASE]}
db=${3:-${PGDATABASE:?}}

if [ -f "$file.sha256" ]; then
  (cd "$(dirname "$file")" && sha256sum -c "$(basename "$file").sha256" >/dev/null) \
    || { echo "restore: $file does not match its checksum" >&2; exit 3; }
fi
if ! psql -d postgres -tAc "SELECT 1 FROM pg_database WHERE datname = '$db'" | grep -q 1; then
  createdb "$db"
fi
age --decrypt -i "$identity" "$file" | pg_restore --clean --if-exists --no-owner --no-privileges -d "$db"
echo "restore: $file restored into $db"
