#!/bin/sh
# Runs every unit test of every module inside Docker containers (only Docker is needed).
# Usage: ./scripts/test-all.sh
ROOT=$(cd "$(dirname "$0")/.." && pwd)
FAILED=""
run() {
    echo ""; echo "=== $1 ==="
    docker run --rm -v "$ROOT:/src" -v selfheal-test-cache:/cache -w "/src/$3" "$2" sh -c "$4" || FAILED="$FAILED $1"
}
MAVEN="mvn -B -q -Dmaven.repo.local=/cache/m2 verify"
run gateway           maven:3.9-eclipse-temurin-17 gateway                    "$MAVEN"
run orchestrator      maven:3.9-eclipse-temurin-17 orchestrator               "$MAVEN"
run auth-java         maven:3.9-eclipse-temurin-17 services/auth-java         "$MAVEN"
run payment-java      maven:3.9-eclipse-temurin-17 services/payment-java      "$MAVEN"
run catalogue-python  python:3.12-slim             services/catalogue-python  "pip install -q --cache-dir /cache/pip -r requirements-dev.txt && python -m pytest -q -p no:cacheprovider"
run order-php         php:8.3-cli                  services/order-php         'for f in src/*.php public/*.php; do php -l $f >/dev/null || exit 1; done && php tests/run_tests.php'
run notification-node node:22-alpine               services/notification-node "npm ci --cache /cache/npm --no-audit --no-fund >/dev/null && npm test"
echo ""
if [ -n "$FAILED" ]; then echo "FAILED:$FAILED"; exit 1; fi
echo "All modules passed."
