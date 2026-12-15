#!/bin/bash
# Keep the last seven completed database backups.
# Env: DB_USER, DB_PASS, DB_HOST, DB_PORT, DB_NAME, BACKUP_DIR.
set -euo pipefail
export LC_ALL=C
cd "$(dirname "$0")"
dir="${BACKUP_DIR:-backup}"
mkdir -p -- "$dir"
umask 077

# Leave the lock file in place, so every invocation locks the same inode.
exec 9>"$dir/.backup.lock"
if ! flock -n 9; then
    echo 'Backup FAILED: another backup is running (or the lock is unavailable).' >&2
    exit 1
fi

if ! dump=$(command -v mariadb-dump || command -v mysqldump); then
    echo 'Backup FAILED: no MariaDB/MySQL dump client found.' >&2
    exit 1
fi

partial=$(mktemp -- "$dir/.l2backup.XXXXXXXX")
trap 'rm -f -- "$partial"' EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
out="$dir/l2jmobiusinterlude_$(date +%Y%m%d_%H%M%S_%N)_${partial##*.}.sql.gz"
args=(--protocol=tcp "-h${DB_HOST:-127.0.0.1}" "-P${DB_PORT:-3306}" "-u${DB_USER:-root}")
[[ -z "${DB_PASS:-}" ]] || args+=("-p$DB_PASS")

if ! "$dump" "${args[@]}" --single-transaction --default-character-set=utf8mb4 \
        "${DB_NAME:-l2jmobiusinterlude}" | gzip > "$partial"; then
    echo 'Backup FAILED: dump or compression did not complete.' >&2
    exit 1
fi
if ! gzip -t -- "$partial"; then
    echo 'Backup FAILED: compressed dump is incomplete.' >&2
    exit 1
fi
mv -- "$partial" "$out"
echo "Backup saved to $out"

# Globs are sorted by name in C locale. Old completed names remain eligible.
completed=()
for file in "$dir"/l2jmobiusinterlude_*.sql.gz; do
    if [[ -f "$file" && ! -L "$file" && "${file##*/}" =~ ^l2jmobiusinterlude_[0-9]{8}_[0-9]{6}(_[0-9]{9}_[[:alnum:]]{8})?\.sql\.gz$ ]]; then
        completed+=("$file")
    fi
done
for ((i = 0; i < ${#completed[@]} - 7; i++)); do
    rm -f -- "${completed[i]}" || echo "Backup saved; could not rotate ${completed[i]}" >&2
done
