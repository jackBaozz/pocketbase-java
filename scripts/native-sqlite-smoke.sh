#!/usr/bin/env bash

set -euo pipefail

binary="${1:-./target/pocketbase-java}"
port="${PB_NATIVE_SMOKE_PORT:-8091}"
base_url="http://127.0.0.1:${port}"
work_dir="$(mktemp -d "${TMPDIR:-/tmp}/pocketbase-native-smoke.XXXXXX")"
data_dir="${work_dir}/data"
log_file="${work_dir}/server.log"
server_pid=""

cleanup() {
  if [[ -n "${server_pid}" ]] && kill -0 "${server_pid}" 2>/dev/null; then
    kill "${server_pid}" || true
    wait "${server_pid}" || true
  fi
  rm -rf "${work_dir}"
}
trap cleanup EXIT INT TERM

if [[ ! -x "${binary}" ]]; then
  echo "Native executable is missing or not executable: ${binary}" >&2
  exit 1
fi

start_server() {
  PB_STORAGE=sqlite "${binary}" --dir="${data_dir}" --port="${port}" \
    --origins='https://trusted.*.example.com' >"${log_file}" 2>&1 &
  server_pid=$!
}

stop_server() {
  if [[ -n "${server_pid}" ]] && kill -0 "${server_pid}" 2>/dev/null; then
    kill "${server_pid}"
    wait "${server_pid}" || true
  fi
  server_pid=""
}

wait_for_health() {
  for _ in $(seq 1 30); do
    if curl --fail --silent --show-error "${base_url}/api/health" >/dev/null 2>&1; then
      return 0
    fi
    sleep 1
  done
  cat "${log_file}" >&2
  return 1
}

login() {
  local response
  response="$(curl --fail-with-body --silent --show-error \
    --header 'Content-Type: application/json' \
    --data '{"identity":"root@example.com","password":"secret123"}' \
    "${base_url}/api/collections/_superusers/auth-with-password")"
  printf '%s' "${response}" | python3 -c 'import json, sys; print(json.load(sys.stdin)["token"])'
}

assert_cors_policy() {
  local allowed_headers denied_headers
  allowed_headers="$(curl --fail --silent --show-error --dump-header - --output /dev/null \
    --header 'Origin: https://trusted.a.example.com' "${base_url}/api/health")"
  printf '%s' "${allowed_headers}" | python3 -c '
import sys
headers = dict(line.split(":", 1) for line in sys.stdin.read().lower().splitlines() if ":" in line)
if headers.get("access-control-allow-origin", "").strip() != "https://trusted.a.example.com":
    raise SystemExit("Native CORS did not permit the configured origin")
'
  denied_headers="$(curl --fail --silent --show-error --dump-header - --output /dev/null \
    --header 'Origin: https://evil.a.example.com' "${base_url}/api/health")"
  printf '%s' "${denied_headers}" | python3 -c '
import sys
if any(line.lower().startswith("access-control-allow-origin:") for line in sys.stdin.read().splitlines()):
    raise SystemExit("Native CORS incorrectly permitted a mismatching wildcard prefix")
'
}

assert_persisted_record() {
  local response
  response="$(curl --fail-with-body --silent --show-error \
    --header "Authorization: ${token}" \
    "${base_url}/api/collections/native_smoke_posts/records?filter=title%20%3D%20%27native%20sqlite%27")"
  printf '%s' "${response}" | python3 -c '
import json
import sys

payload = json.load(sys.stdin)
items = payload.get("items", [])
if len(items) != 1 or items[0].get("title") != "native sqlite":
    raise SystemExit("SQLite record did not persist across native restart")
'
}

assert_oauth2_and_admin_routes() {
  local oauth_status
  oauth_status="$(curl --silent --show-error --output "${work_dir}/oauth2.html" --write-out '%{http_code}' \
    --header 'Content-Type: application/xml' --data '<Confirm><State>missing-client</State></Confirm>' \
    "${base_url}/api/oauth2-redirect/confirm")"
  if [[ "${oauth_status}" != 400 ]] || ! grep -Fq '<title>Authentication failed</title>' "${work_dir}/oauth2.html"; then
    echo 'Native OAuth2 confirmation did not return the expected HTML failure page' >&2
    return 1
  fi
  curl --fail --silent --show-error --output "${work_dir}/admin.html" "${base_url}/_/"
  grep -Fq '<noscript>PocketBase UI requires JavaScript to work.</noscript>' "${work_dir}/admin.html"
}

start_server
wait_for_health
assert_cors_policy
assert_oauth2_and_admin_routes

curl --fail-with-body --silent --show-error \
  --header 'Content-Type: application/json' \
  --data '{"email":"root@example.com","password":"secret123"}' \
  "${base_url}/api/bootstrap/superuser" >/dev/null

token="$(login)"

curl --fail-with-body --silent --show-error \
  --header 'Content-Type: application/json' \
  --header "Authorization: ${token}" \
  --data '{"name":"native_smoke_posts","type":"base","listRule":"","viewRule":"","createRule":"","updateRule":"","deleteRule":"","fields":[{"name":"title","type":"text","required":true}]}' \
  "${base_url}/api/collections" >/dev/null

curl --fail-with-body --silent --show-error \
  --header 'Content-Type: application/json' \
  --header "Authorization: ${token}" \
  --data '{"title":"native sqlite"}' \
  "${base_url}/api/collections/native_smoke_posts/records" >/dev/null

stop_server
start_server
wait_for_health
assert_cors_policy

token="$(login)"
assert_persisted_record

echo "Native SQLite persistence, CORS, OAuth2 and Admin UI smoke passed."
