#!/usr/bin/env bash
# Nightly Postgres backup. Run from cron on the VM:
#   15 2 * * * /home/<you>/app/deploy/backup.sh >> /home/<you>/app/backups/backup.log 2>&1
#
# Keeps the last 7 dumps on the VM. If BACKUP_BUCKET (gs://...) is set in ~/app/.env,
# also copies each dump to Cloud Storage, so a dead VM doesn't take the backups with it.
#
# Restore (into an empty database):
#   gunzip -c backups/urlshortener-<stamp>.sql.gz | \
#     docker compose -f docker-compose.prod.yml exec -T postgres psql -U app -d urlshortener
set -euo pipefail

APP_DIR="$(cd "$(dirname "$0")/.." && pwd)"
BACKUP_DIR="$APP_DIR/backups"
KEEP_DAYS=7
STAMP="$(date -u +%Y%m%dT%H%M%SZ)"
FILE="$BACKUP_DIR/urlshortener-$STAMP.sql.gz"

mkdir -p "$BACKUP_DIR"
cd "$APP_DIR"

BACKUP_BUCKET="$(grep -E '^BACKUP_BUCKET=' .env | cut -d= -f2- || true)"

# Write to a temp file first so a failed dump never looks like a good backup.
docker compose -f docker-compose.prod.yml exec -T postgres \
  pg_dump -U app -d urlshortener --no-owner | gzip > "$FILE.tmp"
mv "$FILE.tmp" "$FILE"
echo "$(date -u +%FT%TZ) wrote $FILE ($(du -h "$FILE" | cut -f1))"

find "$BACKUP_DIR" -name 'urlshortener-*.sql.gz' -mtime +"$KEEP_DAYS" -delete

if [[ -n "$BACKUP_BUCKET" ]]; then
  gcloud storage cp "$FILE" "$BACKUP_BUCKET/"
  echo "$(date -u +%FT%TZ) uploaded to $BACKUP_BUCKET"
fi
