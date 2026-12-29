#!/bin/sh
# Off-site copy of archived years' donations, run by crond (see crontab: every 15 minutes).
# SevaDesk saves each archived year as a CSV in /backups/donation-archives (the host's
# /opt/sevadesk-backups/donation-archives). Each new file is encrypted with age, with the same key as the database
# backups (BACKUP_AGE_PUBLIC_KEY), and uploaded to r2:$BACKUP_BUCKET/donation-archives/ as <name>.csv.age.
# Files already uploaded are listed in /backups/donation-archives.uploaded, so each is sent once.
#   Decrypt a copy: age --decrypt -i backup.agekey file.csv.age > file.csv
set -eu

SRC="/backups/donation-archives"
DONE="/backups/donation-archives.uploaded"
[ -d "$SRC" ] || exit 0
if [ -z "${RCLONE_CONFIG_R2_ACCESS_KEY_ID:-}" ] || [ -z "${RCLONE_CONFIG_R2_SECRET_ACCESS_KEY:-}" ] \
   || printf '%s' "${RCLONE_CONFIG_R2_ENDPOINT:-}" | grep -q '<account-id>'; then
  exit 0                                   # R2 not configured: the files stay on the server only
fi
touch "$DONE"

for f in "$SRC"/*.csv; do
  [ -f "$f" ] || continue
  name="$(basename "$f")"
  grep -qxF "$name" "$DONE" && continue
  tmp="/tmp/${name}.age"
  age --recipient "$BACKUP_AGE_PUBLIC_KEY" -o "$tmp" "$f"
  if rclone copyto "$tmp" "r2:${BACKUP_BUCKET}/donation-archives/${name}.age" --s3-no-check-bucket; then
    echo "$name" >> "$DONE"
    echo "[$(date)] uploaded donation archive $name to r2:${BACKUP_BUCKET}/donation-archives/"
  else
    echo "[$(date)] could not upload donation archive $name; will try again"
  fi
  rm -f -- "$tmp"
done
