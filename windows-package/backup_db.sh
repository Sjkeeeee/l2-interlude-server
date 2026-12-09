#!/bin/bash
# Linux twin of backup_db.bat: dump to backup/l2jmobiusinterlude_YYYYmmdd_HHMMSS.sql.gz, keep the last 7.
# Env: DB_USER (root), DB_PASS (empty), DB_HOST (127.0.0.1), DB_PORT (3306), DB_NAME (l2jmobiusinterlude), BACKUP_DIR.
cd "$(dirname "$0")" || exit 1
DIR="${BACKUP_DIR:-backup}"
mkdir -p "$DIR"
OUT="$DIR/l2jmobiusinterlude_$(date +%Y%m%d_%H%M%S).sql.gz"
DUMP=$(command -v mariadb-dump || command -v mysqldump)
if ! "$DUMP" --protocol=tcp -h"${DB_HOST:-127.0.0.1}" -P"${DB_PORT:-3306}" -u"${DB_USER:-root}" ${DB_PASS:+-p"$DB_PASS"} --single-transaction --default-character-set=utf8mb4 "${DB_NAME:-l2jmobiusinterlude}" | gzip > "$OUT" || [ "${PIPESTATUS[0]}" -ne 0 ]; then
  echo "Backup FAILED"; rm -f "$OUT"; exit 1
fi
echo "Backup saved to $OUT"
ls -1t "$DIR"/l2jmobiusinterlude_*.sql.gz | tail -n +8 | xargs -r rm -f
