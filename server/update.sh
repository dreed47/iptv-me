#!/bin/sh
# Gets the newest IPTV Me server and restarts it. Your settings in data/ and .env stay.
# Usage: ./update.sh
#        ./update.sh --beta   also gets a version that isn't official yet, when there is one
set -e
cd "$(dirname "$0")"

echo "Getting the newest version..."
git pull --ff-only
[ "${1:-}" != --beta ] || git pull --ff-only origin beta

# If the build fails, the running copy stays up.
echo "Building and restarting..."
docker compose build
docker compose up -d

echo "Done. This is version $(cat VERSION)."
