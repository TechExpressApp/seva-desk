#!/bin/sh
# Copies the committed code to the server and (re)builds and starts the stack there.
#   infra/server/deploy.sh ubuntu@<server-ip> [path/to/.env.production]
# Only files committed to Git are sent (git archive), so local secrets never leave this machine.
# The .env file is uploaded only when given, and only if the server doesn't already have one.
set -eu
TARGET="${1:?ssh target, e.g. ubuntu@3.145.10.20}"
ENV_FILE="${2:-}"
KEY="${SSH_KEY:-$HOME/.ssh/id_ed25519}"
SSH="ssh -i $KEY -o StrictHostKeyChecking=accept-new"
cd "$(dirname "$0")/../.."

echo "Sending $(git rev-parse --short HEAD) to $TARGET ..."
git archive --format=tar HEAD | $SSH "$TARGET" 'cd /opt/sevadesk && tar -xf -'

# Unpacking doesn't remove files that were deleted from Git, and the server would keep building them in.
# The server keeps the list of files sent last time (.deployed-files); any of those no longer sent are removed.
# Only files this script sent are ever removed, so .env, its backups and other server-only files are safe.
git ls-tree -r --name-only HEAD | $SSH "$TARGET" 'cd /opt/sevadesk && cat > .deployed-files.new \
  && if [ -f .deployed-files ]; then
       sort -u .deployed-files > .deployed-files.old && sort -u .deployed-files.new > .deployed-files.sorted \
       && comm -23 .deployed-files.old .deployed-files.sorted | while IFS= read -r f; do
            case "$f" in ""|/*|*..*|.env|.env.*) continue ;; esac     # never outside the folder, never settings
            if [ -f "$f" ]; then rm -f -- "$f" && echo "Removed $f (deleted from Git)"; fi
          done
       rm -f .deployed-files.old .deployed-files.sorted
     else
       echo "First run with file tracking: nothing removed this time."
     fi \
  && mv .deployed-files.new .deployed-files'

if [ -n "$ENV_FILE" ]; then
  $SSH "$TARGET" 'test -e /opt/sevadesk/.env' \
    && echo ".env already on the server; not replaced." \
    || { $SSH "$TARGET" 'umask 077 && cat > /opt/sevadesk/.env' < "$ENV_FILE"; echo "Uploaded .env"; }
fi

# Archived years' donations are saved here by the API (user 1001 in its container) as CSV; the backup job copies
# each new one, encrypted, to R2 (infra/backup/archives.sh).
# The backup folder itself stays as it is (root only); the container reaches the subfolder through its mount.
$SSH "$TARGET" 'sudo install -d -o 1001 -g 1001 -m 700 /opt/sevadesk-backups/donation-archives'

$SSH "$TARGET" 'cd /opt/sevadesk \
  && docker compose -f docker-compose.prod.yml --env-file .env up -d --build \
  && docker image prune -f >/dev/null \
  && docker compose -f docker-compose.prod.yml ps'
