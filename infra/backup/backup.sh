#!/bin/sh
# Encrypted PostgreSQL backup, run by crond (see crontab: every Monday and Saturday at 12:00 AM).
#   backup.sh [kind]   kind names the folder, e.g. scheduled (default) or manual
# Each backup is encrypted with age (BACKUP_AGE_PUBLIC_KEY; the private key is kept off the server) and
#   - kept on the server in /backups/<kind>/ (the host's /opt/sevadesk-backups), newest BACKUP_KEEP_LOCAL kept (8);
#   - also uploaded to Cloudflare R2 (r2:$BACKUP_BUCKET/<kind>/) once the R2 keys are set in .env. Retention there is
#     set with an R2 lifecycle rule. rclone reads its remote from RCLONE_CONFIG_R2_* variables (see .env.example).
set -eu

KIND="${1:-scheduled}"
TS="$(date +%Y-%m-%d_%H%M)"
DIR="/backups/${KIND}"
FILE="${DIR}/sevadesk_${KIND}_${TS}.dump.age"
KEEP="${BACKUP_KEEP_LOCAL:-8}"

export PGHOST="${PGHOST:-db}" PGUSER="$POSTGRES_USER" PGPASSWORD="$POSTGRES_PASSWORD"

echo "[$(date)] starting $KIND backup"
mkdir -p "$DIR"
# write to a temporary name first, so a failed dump never looks like a good backup
pg_dump --format=custom --no-owner "$POSTGRES_DB" | age --recipient "$BACKUP_AGE_PUBLIC_KEY" > "$FILE.partial"
mv "$FILE.partial" "$FILE"
SIZE="$(du -h "$FILE" | cut -f1)"
echo "[$(date)] saved $FILE ($SIZE)"

# keep only the newest $KEEP backups of this kind on the server
ls -1t "$DIR"/sevadesk_*.dump.age 2>/dev/null | tail -n +"$((KEEP + 1))" | while IFS= read -r old; do
  rm -f -- "$old" && echo "[$(date)] removed old backup $(basename "$old")"
done

# off-site copy, once R2 is configured
if [ -n "${RCLONE_CONFIG_R2_ACCESS_KEY_ID:-}" ] && [ -n "${RCLONE_CONFIG_R2_SECRET_ACCESS_KEY:-}" ] \
   && ! printf '%s' "${RCLONE_CONFIG_R2_ENDPOINT:-}" | grep -q '<account-id>'; then
  rclone copy "$FILE" "r2:${BACKUP_BUCKET}/${KIND}/" --s3-no-check-bucket
  echo "[$(date)] uploaded to r2:${BACKUP_BUCKET}/${KIND}/"
else
  echo "[$(date)] R2 is not configured yet: kept on the server only"
fi

# Dead-man's switch: alerts you if this ping stops arriving (healthchecks.io, Better Stack, ...)
if [ -n "${BACKUP_HEALTHCHECK_URL:-}" ]; then
  curl -fsS -m 10 "${BACKUP_HEALTHCHECK_URL}/${KIND}" > /dev/null || true
fi
