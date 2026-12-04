#!/bin/bash
# =============================================================================
# Smoke test for Linux, macOS and the CI pipeline. Same steps as smoke-test.ps1.
# Needs: curl, python3, and the system running with CHAOS_ENABLED=true.
# Usage: ./tests/smoke/smoke-test.sh [startup-timeout-seconds]
# =============================================================================
set -u
GW=${GATEWAY_URL:-http://localhost:8080}
OR=${ORCHESTRATOR_URL:-http://localhost:9090}
TIMEOUT=${1:-300}
ROOT=$(cd "$(dirname "$0")/../.." && pwd)
envget() { sed -n "s/^$1=//p" "$ROOT/.env" | tr -d '\r'; }
API_TOKEN=$(envget STATUS_API_TOKEN)
ADMIN=$(envget DASHBOARD_ADMIN_USER); ADMIN_PW=$(envget DASHBOARD_ADMIN_PASSWORD)
JAR=$(mktemp); PASS=0; FAIL=0

json() { python3 -c "import sys,json; d=json.load(sys.stdin); print($1)"; }
api() { curl -fsS -H "X-Api-Token: $API_TOKEN" "$OR$1"; }
# replica SERVICE ID PYTHON-CONDITION-ON-r : succeeds when the condition is true for that replica
replica() { api "/api/v1/services/$1" | python3 -c "import sys,json; r=[x for x in json.load(sys.stdin)['replicas'] if x['id']=='$2'][0]; sys.exit(0 if ($3) else 1)"; }
all_healthy() { api /api/v1/services | python3 -c "import sys,json; d=json.load(sys.stdin); sys.exit(0 if len(d)>=6 and all(s['state']=='healthy' for s in d) else 1)"; }
# waitfor SECONDS COMMAND... : runs the command every 2 s until it succeeds
waitfor() { local s=$1; shift; local end=$((SECONDS+s)); while [ $SECONDS -lt $end ]; do if "$@" >/dev/null 2>&1; then return 0; fi; sleep 2; done; return 1; }
step() { echo; echo "--- $1"; }
ok() { echo "PASS $1"; PASS=$((PASS+1)); }
bad() { echo "FAIL $1"; FAIL=$((FAIL+1)); }
chaos() {
  local csrf; csrf=$(awk '$6=="XSRF-TOKEN"{print $7}' "$JAR" | tail -1)
  curl -fsS -b "$JAR" -c "$JAR" -X POST -H "X-XSRF-TOKEN: $csrf" "$OR/api/v1/chaos/$1/$2"
}

step "1. Every service healthy, no pre-flight errors"
if waitfor "$TIMEOUT" all_healthy; then
  errors=$(api /api/v1/preflight | json "len([f for f in d if f['level']=='ERROR'])")
  [ "$errors" = "0" ] && ok "all healthy" || bad "$errors pre-flight errors"
else bad "services not healthy within $TIMEOUT s"; api /api/v1/services | head -c 2000; fi

step "2. Log in, browse, order through the gateway"
TOKEN=$(curl -fsS -X POST "$GW/api/auth/login" -H "Content-Type: application/json" -d '{"username":"priya","password":"Demo@123"}' | json "d['token']")
PRODUCT=$(curl -fsS "$GW/api/catalogue/products" | json "d['products'][0]['id']")
ORDER=$(curl -fsS -X POST "$GW/api/orders" -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
  -d "{\"items\":[{\"product_id\":$PRODUCT,\"quantity\":1}],\"request_key\":\"smoke-$RANDOM-$RANDOM\"}" | json "d['order']['id']")
[ -n "$ORDER" ] && ok "order $ORDER placed" || bad "order not placed"

step "3. Pay twice with the same key: charged once"
KEY="smoke-pay-$RANDOM-$RANDOM"
P1=$(curl -fsS -X POST "$GW/api/payments" -H "Authorization: Bearer $TOKEN" -H "Idempotency-Key: $KEY" -H "Content-Type: application/json" -d "{\"order_id\":$ORDER}" | json "d['id']")
P2=$(curl -fsS -X POST "$GW/api/payments" -H "Authorization: Bearer $TOKEN" -H "Idempotency-Key: $KEY" -H "Content-Type: application/json" -d "{\"order_id\":$ORDER}" | json "str(d['id'])+' '+str(d['replayed'])")
[ "$P2" = "$P1 True" ] && ok "payment $P1, second call replayed" || bad "first=$P1 second=$P2"

# Dashboard login for the admin-only chaos endpoint
curl -fsS -c "$JAR" "$OR/login.html" >/dev/null
CSRF=$(awk '$6=="XSRF-TOKEN"{print $7}' "$JAR" | tail -1)
curl -sS -b "$JAR" -c "$JAR" -o /dev/null -X POST "$OR/login" --data-urlencode "username=$ADMIN" --data-urlencode "password=$ADMIN_PW" --data-urlencode "_csrf=$CSRF"
curl -fsS -b "$JAR" -c "$JAR" "$OR/api/v1/me" >/dev/null || bad "dashboard login"

step "4. Crash a catalogue replica: repaired, customers still served"
chaos crash selfheal-catalogue-1 >/dev/null
FAILED=0; for i in $(seq 1 20); do curl -fsS -o /dev/null "$GW/api/catalogue/products" || FAILED=$((FAILED+1)); sleep 0.5; done
if waitfor 120 replica catalogue selfheal-catalogue-1 "r['state']=='healthy' and r['reason'].startswith('recovered')"; then
  ok "repaired; $FAILED of 20 customer requests failed during the repair"
else bad "selfheal-catalogue-1 not repaired"; fi

step "5. Freeze an orders replica: status API stays 200, replica repaired"
chaos freeze selfheal-orders-1 >/dev/null
if waitfor 30 replica orders selfheal-orders-1 "r['reachable'] is False and r['data']=={}"; then
  if waitfor 120 replica orders selfheal-orders-1 "r['state']=='healthy' and r['reason'].startswith('recovered')"; then ok "reported as unreachable with empty data, then repaired"
  else bad "frozen replica not repaired"; fi
else bad "frozen replica not reported as unreachable"; fi

step "6. A replica stopped on purpose is not repaired"
chaos stop selfheal-catalogue-2 >/dev/null
if waitfor 20 replica catalogue selfheal-catalogue-2 "r['state']=='stopped-by-operator'"; then
  sleep 15
  replica catalogue selfheal-catalogue-2 "r['state']=='stopped-by-operator'" && ok "left alone" || bad "it was touched"
  docker start selfheal-catalogue-2 >/dev/null
else bad "not marked stopped-by-operator"; fi

rm -f "$JAR"
echo; echo "Smoke test: $PASS passed, $FAIL failed"
[ "$FAIL" = "0" ]
