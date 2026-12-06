#!/bin/sh
# Turns on off-site backups to Cloudflare R2: asks for the R2 account ID and the bucket token's access keys, saves them
# in the server's .env (a copy of the old .env is kept), restarts the backup service and runs a test backup that is
# uploaded to R2.
#   infra/server/set-r2-keys.sh ubuntu@<server-ip>
# The keys are typed here (the secret is hidden) and sent over SSH on stdin, so they never appear in a command line,
# shell history or Git.
set -eu
TARGET="${1:?ssh target, e.g. ubuntu@3.15.132.79}"
KEY="${SSH_KEY:-$HOME/.ssh/id_ed25519}"

printf 'Cloudflare account ID (32 letters/digits, shown on the R2 overview page): '
read -r ACCOUNT_ID
printf 'R2 Access Key ID: '
read -r KEY_ID
printf 'R2 Secret Access Key (hidden): '
stty -echo 2>/dev/null || true
read -r SECRET
stty echo 2>/dev/null || true
echo

hex() { printf '%s' "$1" | grep -Eq "^[0-9a-f]{$2}$"; }
hex "$ACCOUNT_ID" 32 || { echo "That account ID doesn't look right (expected 32 characters 0-9 and a-f)."; exit 1; }
hex "$KEY_ID" 32 || { echo "That Access Key ID doesn't look right (expected 32 characters 0-9 and a-f)."; exit 1; }
hex "$SECRET" 64 || { echo "That Secret Access Key doesn't look right (expected 64 characters 0-9 and a-f)."; exit 1; }

printf '%s\n%s\n%s\n' "$ACCOUNT_ID" "$KEY_ID" "$SECRET" | ssh -i "$KEY" "$TARGET" '
set -eu
read -r ACCOUNT_ID; read -r KEY_ID; read -r SECRET
cd /opt/sevadesk
cp -p .env ".env.bak-before-r2-$(date +%Y%m%d%H%M%S)"
set_var() {   # replace the line, or add it if missing (values are hex, so they are safe in sed)
  if grep -q "^$1=" .env; then sed -i "s|^$1=.*|$1=$2|" .env; else printf "%s=%s\n" "$1" "$2" >> .env; fi
}
set_var RCLONE_CONFIG_R2_TYPE s3
set_var RCLONE_CONFIG_R2_PROVIDER Cloudflare
set_var RCLONE_CONFIG_R2_ENDPOINT "https://${ACCOUNT_ID}.r2.cloudflarestorage.com"
set_var RCLONE_CONFIG_R2_ACCESS_KEY_ID "$KEY_ID"
set_var RCLONE_CONFIG_R2_SECRET_ACCESS_KEY "$SECRET"
echo "Saved the R2 keys in the server settings."
C="docker compose -f docker-compose.prod.yml --env-file .env"
$C up -d --force-recreate backup >/dev/null 2>&1   # the backup service reads .env when it starts
echo "Running a test backup..."
$C exec -T backup /usr/local/bin/backup.sh manual
echo "Backups now in R2 (manual/):"
$C exec -T backup sh -c "rclone lsf r2:\${BACKUP_BUCKET}/manual/ --s3-no-check-bucket"
'
