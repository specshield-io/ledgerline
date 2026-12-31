#!/usr/bin/env bash
# HOST-T01..T03: the production image and docker-compose.prod.yml, as deployed (prod profile, read-only root
# filesystem, no capabilities), minus Caddy, which needs a public domain for its certificate.
#
#   scripts/container-check.sh            # builds the image with the prod compose file, then checks it
#   SKIP_BUILD=1 scripts/container-check.sh
#
# HOST-T01  the app is healthy (GET /actuator/health UP) within HEALTH_BUDGET_SECONDS (default 60) of starting
# HOST-T02  the container runs as UID 10001, not root, and cannot write to its root filesystem
# HOST-T03  the compressed image (what a registry stores and a host pulls) is smaller than MAX_IMAGE_MB (default 300)
# Also: the ADMIN BCrypt hash from the env file works (an admin endpoint answers 200), the daily backup wrote a dump,
# the Caddyfile is valid, and the happy-path scenario ends PAID under the prod,demo profiles. Every secret is generated for this run and thrown away. Needs docker (with compose),
# openssl and python3.
set -euo pipefail

budget=${HEALTH_BUDGET_SECONDS:-60}
max_mb=${MAX_IMAGE_MB:-300}
image=${LEDGERLINE_IMAGE:-ledgerline-api:local}
export LEDGERLINE_IMAGE=$image
export COMPOSE_PROJECT_NAME=${COMPOSE_PROJECT_NAME:-ledgerline-container-check}

cd "$(dirname "$0")/.."
caddy_image=$(sed -n 's/^ *image: \(caddy:[^ ]*\)$/\1/p' docker-compose.prod.yml)

work=$(mktemp -d)
env_file="$work/prod.env"
export LEDGERLINE_ENV_FILE=$env_file
compose=(docker compose --env-file "$env_file" -f docker-compose.prod.yml)

teardown() {
  status=$?
  if [ "$status" -ne 0 ]; then
    echo "--- app logs (last 100 lines) ---"
    "${compose[@]}" logs app --tail 100 || true
  fi
  "${compose[@]}" down -v --remove-orphans >/dev/null 2>&1 || true
  rm -rf "$work"
  exit "$status"
}
trap teardown EXIT

fail() { echo "::error::$1"; exit 1; }

# Throwaway configuration for this run only.
admin_password=$(openssl rand -hex 16)
admin_hash=$(docker run --rm "$caddy_image" caddy hash-password --plaintext "$admin_password")
checker_hash=$(docker run --rm "$caddy_image" caddy hash-password --plaintext "$(openssl rand -hex 16)")
cat >"$env_file" <<EOF
LEDGERLINE_DOMAIN=ledgerline.container-check.invalid
LEDGERLINE_DB_USER=ledgerline
LEDGERLINE_DB_PASSWORD=$(openssl rand -hex 24)
LEDGERLINE_MOCKPAY_WEBHOOK_SECRETS=$(openssl rand -hex 32)
LEDGERLINE_MERCHANT_URL=http://localhost:8080/demo/merchant-sink
LEDGERLINE_MERCHANT_SIGNING_SECRETS=$(openssl rand -hex 32)
LEDGERLINE_ADMIN_USERNAME=check-admin
LEDGERLINE_ADMIN_PASSWORD_HASH='$admin_hash'
LEDGERLINE_CHECKER_USERNAME=check-checker
LEDGERLINE_CHECKER_PASSWORD_HASH='$checker_hash'
EOF

echo "Caddyfile: validate"
docker run --rm -e LEDGERLINE_DOMAIN=ledgerline.container-check.invalid \
  -v "$PWD/deploy/caddy/Caddyfile:/etc/caddy/Caddyfile:ro" "$caddy_image" \
  caddy validate --config /etc/caddy/Caddyfile --adapter caddyfile >/dev/null 2>&1 \
  || fail "deploy/caddy/Caddyfile is not valid"

if [ -z "${SKIP_BUILD:-}" ]; then
  echo "Building $image"
  GIT_SHA=${GIT_SHA:-$(git rev-parse --short HEAD 2>/dev/null || echo unknown)} "${compose[@]}" build app
fi

# HOST-T03
# Measured as gzip of `docker save`, the same everywhere: `docker image inspect .Size` reports the uncompressed size
# with the classic image store and the compressed size with the containerd store.
size_mb=$(($(docker save "$image" | gzip -1 | wc -c) / 1000000))
echo "HOST-T03 image size: ${size_mb} MB compressed (limit ${max_mb} MB)"
[ "$size_mb" -lt "$max_mb" ] || fail "HOST-T03 FAILED: image is ${size_mb} MB compressed, limit ${max_mb} MB"

# HOST-T01
echo "Starting postgres, backup and app (prod profile, read-only root filesystem)"
"${compose[@]}" up -d --no-build postgres backup
start=$(date +%s)
"${compose[@]}" up -d --no-build app
app=$("${compose[@]}" ps -q app)
until [ "$(docker inspect "$app" --format '{{.State.Health.Status}}')" = "healthy" ]; do
  [ "$(docker inspect "$app" --format '{{.State.Running}}')" = "true" ] || fail "HOST-T01 FAILED: the app container stopped"
  [ $(($(date +%s) - start)) -lt "$budget" ] || fail "HOST-T01 FAILED: not healthy within ${budget} s"
  sleep 1
done
healthy=$(($(date +%s) - start))
echo "HOST-T01 healthy after ${healthy} s (budget ${budget} s)"
"${compose[@]}" logs app 2>/dev/null | grep -o 'Started [A-Za-z]* in [0-9.]* seconds[^"]*' | head -1 || true

# Requests from inside the container (the prod stack publishes no port but Caddy's); bash has /dev/tcp, curl is absent.
http_get() { # path [basic-auth] -> status line and body
  local auth=""
  [ -n "${2:-}" ] && auth="Authorization: Basic $(printf '%s' "$2" | base64 | tr -d '\n')\\r\\n"
  docker exec "$app" bash -c "exec 3<>/dev/tcp/127.0.0.1/8080 && printf 'GET $1 HTTP/1.0\\r\\nHost: localhost\\r\\n${auth}\\r\\n' >&3 && cat <&3"
}
http_get /actuator/health | grep -q '"status":"UP"' || fail "HOST-T01 FAILED: /actuator/health is not UP"

# HOST-T02
config_user=$(docker image inspect "$image" --format '{{.Config.User}}')
uid=$(docker exec "$app" id -u)
echo "HOST-T02 image user ${config_user}, process uid ${uid}"
[ "$uid" = "10001" ] && [ "${config_user%%:*}" = "10001" ] || fail "HOST-T02 FAILED: expected UID 10001, got image user '${config_user}', uid ${uid}"
if docker exec "$app" bash -c 'echo x > /app/probe' 2>/dev/null; then fail "HOST-T02 FAILED: the root filesystem is writable"; fi
echo "HOST-T02 root filesystem is read-only"

# The prod configuration took effect: the generated BCrypt hash authenticates the ADMIN account.
status=$(http_get /api/v1/admin/outbox "check-admin:${admin_password}" | head -1)
echo "admin endpoint: ${status}"
echo "$status" | grep -q ' 200' || fail "the ADMIN account from the env file does not authenticate"

# The demo profile (prod,demo): the payment simulator signs with the configured secrets and the order ends PAID.
http_post() { # path idempotency-key -> status line and body
  docker exec "$app" bash -c "exec 3<>/dev/tcp/127.0.0.1/8080 && printf 'POST $1 HTTP/1.0\\r\\nHost: localhost\\r\\nIdempotency-Key: $2\\r\\nContent-Length: 0\\r\\n\\r\\n' >&3 && cat <&3"
}
body() { python3 -c 'import sys; print(sys.stdin.read().split("\r\n\r\n", 1)[1])'; }
run=$(http_post /api/v1/chaos/scenarios/happy-path "container-check-$(date +%s)" | body)
run_id=$(python3 -c 'import json,sys; print(json.load(sys.stdin)["scenarioRunId"])' <<<"$run")
order_id=$(python3 -c 'import json,sys; print(json.load(sys.stdin)["orderId"])' <<<"$run")
order_status=""
for _ in $(seq 1 20); do
  order_status=$(http_get "/api/v1/orders/${order_id}" | body | python3 -c 'import json,sys; print(json.load(sys.stdin)["status"])')
  [ "$order_status" = "PAID" ] && break
  sleep 1
done
echo "demo profile: happy-path run ${run_id}, order ${order_id} ${order_status}"
[ "$order_status" = "PAID" ] || fail "the happy-path scenario did not end PAID under prod,demo (got ${order_status})"

backup=$("${compose[@]}" exec -T backup sh -c 'ls /backups/*.dump 2>/dev/null | head -1' || true)
[ -n "$backup" ] || fail "the backup service wrote no dump"
echo "backup written: ${backup}"

echo "HOST-T01..T03 passed: healthy in ${healthy} s, uid ${uid}, read-only root, image ${size_mb} MB"
