#!/usr/bin/env bash
# Smoke test of three-way reconciliation against a running Ledgerline (prod,demo or local profile):
#
#   scripts/recon-smoke.sh https://ledgerline.labs.specshieldlab.com
#   scripts/recon-smoke.sh http://localhost:8080
#
# 1. GET /actuator/health is UP.
# 2. GET /api/v1/recon/scenarios lists 13 scenarios.
# 3. POST /api/v1/recon/scenarios/clean-day answers 202 with a Location (the only POST: the scenario plan allows
#    10 per minute per client).
# 4. The run at that Location is COMPLETED within 60 s (polled every 2 s).
# 5. Its stats have no open breaks and no unexplained cash difference.
# 6. GET /api/v1/ledger/invariants for its account has no FAIL.
# 7. The Markdown report says "Synthetic demo data".
#
# Exits non-zero with a message naming the failed check. Needs bash, curl and jq. Synthetic data only.
set -euo pipefail

if [[ $# -ne 1 ]]; then
  echo "usage: $0 <base-url>" >&2
  exit 2
fi
BASE="${1%/}"
POLL_SECONDS=2
POLL_BUDGET_SECONDS=60

for tool in curl jq; do
  command -v "$tool" >/dev/null || { echo "FAIL: $tool is required" >&2; exit 2; }
done

fail() {
  echo "FAIL: $*" >&2
  exit 1
}
ok() {
  echo "ok   $*"
}

WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

# GET a URL into $WORK/body; prints the HTTP status. Extra arguments go to curl (headers).
get() {
  local url="$1"
  shift
  curl -sS --max-time 20 -o "$WORK/body" -w '%{http_code}' "$@" "$url" || true
}

# 1. Health
status="$(get "$BASE/actuator/health")"
[[ "$status" == "200" ]] || fail "GET /actuator/health answered $status"
[[ "$(jq -r '.status' "$WORK/body")" == "UP" ]] || fail "health is $(jq -c . "$WORK/body")"
ok "health UP"

# 2. Scenarios
status="$(get "$BASE/api/v1/recon/scenarios")"
[[ "$status" == "200" ]] || fail "GET /api/v1/recon/scenarios answered $status (is ledgerline.recon.enabled true? $(head -c 300 "$WORK/body"))"
count="$(jq 'length' "$WORK/body")"
[[ "$count" == "13" ]] || fail "expected 13 reconciliation scenarios, got $count"
ok "13 scenarios"

# 3. Start clean-day (the only POST)
key="smoke-$(date +%s)-$RANDOM"
status="$(curl -sS --max-time 20 -o "$WORK/body" -D "$WORK/headers" -w '%{http_code}' -X POST \
  -H "Idempotency-Key: $key" "$BASE/api/v1/recon/scenarios/clean-day" || true)"
[[ "$status" == "202" ]] || fail "POST /api/v1/recon/scenarios/clean-day answered $status: $(head -c 300 "$WORK/body")"
location="$(grep -i '^location:' "$WORK/headers" | head -1 | cut -d' ' -f2- | tr -d '\r\n')"
[[ -n "$location" ]] || fail "the 202 has no Location header"
[[ "$location" == http* ]] || location="$BASE$location"
ok "clean-day started: $location"

# 4. Poll until COMPLETED
deadline=$((SECONDS + POLL_BUDGET_SECONDS))
while :; do
  status="$(get "$location")"
  [[ "$status" == "200" ]] || fail "GET $location answered $status"
  run_status="$(jq -r '.status' "$WORK/body")"
  case "$run_status" in
    COMPLETED) break ;;
    FAILED) fail "the run FAILED: $(jq -r '.failureDetail // "no detail"' "$WORK/body")" ;;
  esac
  ((SECONDS < deadline)) || fail "the run is still $run_status after ${POLL_BUDGET_SECONDS} s"
  sleep "$POLL_SECONDS"
done
cp "$WORK/body" "$WORK/run.json"
run_id="$(jq -r '.id' "$WORK/run.json")"
account="$(jq -r '.processorAccountId' "$WORK/run.json")"
ok "run $run_id COMPLETED for $account"

# 5. Stats
open_breaks="$(jq -r '.stats.openBreaks' "$WORK/run.json")"
unexplained_cash="$(jq -r '.stats.unexplainedCashMinor' "$WORK/run.json")"
[[ "$open_breaks" == "0" ]] || fail "stats.openBreaks is $open_breaks, expected 0"
[[ "$unexplained_cash" == "0" ]] || fail "stats.unexplainedCashMinor is $unexplained_cash, expected 0"
ok "no open breaks, unexplained cash 0"

# 6. Invariants
status="$(get "$BASE/api/v1/ledger/invariants?processorAccountId=$account")"
[[ "$status" == "200" ]] || fail "GET /api/v1/ledger/invariants answered $status"
failed="$(jq -r '[.results[] | select(.status == "FAIL") | .code] | join(",")' "$WORK/body")"
[[ -z "$failed" ]] || fail "invariants failing: $failed"
ok "invariants: $(jq -r '[.results[] | select(.status == "PASS")] | length' "$WORK/body") pass, none fail"

# 7. Markdown report
status="$(get "$BASE/api/v1/recon/runs/$run_id/report" -H 'Accept: text/markdown')"
[[ "$status" == "200" ]] || fail "GET the Markdown report answered $status"
grep -q "Synthetic demo data" "$WORK/body" || fail "the Markdown report does not say \"Synthetic demo data\""
ok "report is Markdown and says \"Synthetic demo data\""

echo "PASS: reconciliation smoke test against $BASE"
