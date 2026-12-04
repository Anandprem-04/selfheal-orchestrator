#!/bin/sh
# Creates .env from .env.example with a fresh random value for every secret.
# Usage: ./scripts/setup.sh [--force]
set -e
ROOT=$(cd "$(dirname "$0")/.." && pwd)
ENV_FILE="$ROOT/.env"
if [ -f "$ENV_FILE" ] && [ "$1" != "--force" ]; then
    echo ".env already exists. Nothing changed. Use --force to make a new one."
    exit 0
fi
secret() { head -c 48 /dev/urandom | base64 | tr -dc 'A-Za-z0-9' | head -c "${1:-32}"; }
: > "$ENV_FILE"
while IFS= read -r line || [ -n "$line" ]; do
    case "$line" in
        AUTH_TOKEN_SECRET=CHANGE_ME) echo "AUTH_TOKEN_SECRET=$(secret 48)" >> "$ENV_FILE" ;;
        *=CHANGE_ME) echo "${line%%=*}=$(secret 32)" >> "$ENV_FILE" ;;
        *) echo "$line" >> "$ENV_FILE" ;;
    esac
done < "$ROOT/.env.example"
chmod 600 "$ENV_FILE"
echo "Created .env with new random secrets."
echo "Dashboard login: admin / $(sed -n 's/^DASHBOARD_ADMIN_PASSWORD=//p' "$ENV_FILE")"
echo "Next: docker compose up -d --build"
