#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
HTTP_PORT="${REDEBUG_SAMPLE_HTTP_PORT:-18082}"
CONTROL_PORT="${REDEBUG_SAMPLE_CONTROL_PORT:-63343}"
TOKEN="redebug-integration-test"
OUTPUT_DIR="$(mktemp -d "${TMPDIR:-/tmp}/redebug-recordings.XXXXXX")"
LOG_FILE="$OUTPUT_DIR/sample-app.log"
PID=""

cleanup() {
  if [[ -n "$PID" ]] && kill -0 "$PID" 2>/dev/null; then
    kill "$PID" 2>/dev/null || true
    wait "$PID" 2>/dev/null || true
  fi
}
trap cleanup EXIT

encode() {
  printf '%s' "$1" | base64 | tr -d '\n' | tr '+/' '-_' | tr -d '='
}

wait_for_url() {
  local url="$1"
  local header="${2:-}"
  local attempts=60
  while (( attempts > 0 )); do
    if [[ -n "$header" ]]; then
      if curl --noproxy '*' -fsS --max-time 1 -H "$header" "$url" >/dev/null 2>&1; then
        return 0
      fi
    elif curl --noproxy '*' -fsS --max-time 1 "$url" >/dev/null 2>&1; then
      return 0
    fi
    attempts=$((attempts - 1))
    sleep 0.25
  done
  return 1
}

cd "$ROOT"

./gradlew :agent:fatAgentJar >/dev/null
mvn -q -f sample-app/pom.xml -DskipTests package

PLUGIN_VERSION="$(sed -n 's/^pluginVersion=//p' "$ROOT/gradle.properties" | tr -d '\r')"
AGENT="$ROOT/agent/build/libs/redebug-agent-$PLUGIN_VERSION-all.jar"
APP="$ROOT/sample-app/target/redebug-sample-app-0.2.0-SNAPSHOT.jar"
OPTIONS="output64=$(encode "$OUTPUT_DIR");include64=$(encode "com.github.redebug.sample");port=$CONTROL_PORT;token=$TOKEN;stackMode=trace;maxBodyBytes=1048576;maxEvents=200000"

if [[ "${REDEBUG_DISABLE_AGENT:-0}" == "1" ]]; then
  java -jar "$APP" --server.port="$HTTP_PORT" >"$LOG_FILE" 2>&1 &
else
  java "-javaagent:$AGENT=$OPTIONS" -jar "$APP" --server.port="$HTTP_PORT" >"$LOG_FILE" 2>&1 &
fi
PID=$!

if ! wait_for_url "http://127.0.0.1:$HTTP_PORT/ping"; then
  echo "FAIL: Spring Boot did not start."
  cat "$LOG_FILE"
  exit 1
fi

DIAGNOSTICS="$(curl --noproxy '*' -fsS "http://127.0.0.1:$HTTP_PORT/diagnostics")"
if [[ "${REDEBUG_DISABLE_AGENT:-0}" != "1" ]] && [[ "$DIAGNOSTICS" != *'"redebugAgentInjected":true'* ]]; then
  echo "FAIL: The JVM input arguments do not contain redebug-agent."
  echo "Diagnostics: $DIAGNOSTICS"
  exit 1
fi

if ! wait_for_url "http://127.0.0.1:$CONTROL_PORT/status" "X-ReDebug-Token: $TOKEN"; then
  echo "FAIL: ReDebug Agent is not listening on 127.0.0.1:$CONTROL_PORT."
  echo "Spring Boot log: $LOG_FILE"
  cat "$LOG_FILE"
  exit 1
fi

curl --noproxy '*' -fsS -X POST \
  -H "X-ReDebug-Token: $TOKEN" \
  "http://127.0.0.1:$CONTROL_PORT/arm" >/dev/null

RESPONSE="$(curl --noproxy '*' -fsS -X POST \
  -H 'Content-Type: application/json' \
  --data '{"path":"/tmp/demo"}' \
  "http://127.0.0.1:$HTTP_PORT/filelist")"

if [[ "$RESPONSE" != *"/tmp/demo/alpha.txt"* ]]; then
  echo "FAIL: Unexpected application response: $RESPONSE"
  exit 1
fi

RECORDING=""
for _ in $(seq 1 40); do
  RECORDING="$(find "$OUTPUT_DIR" -mindepth 1 -maxdepth 1 -type d ! -name '.*' | head -1)"
  [[ -n "$RECORDING" ]] && break
  sleep 0.25
done

if [[ -z "$RECORDING" ]]; then
  echo "FAIL: No recording directory was created."
  echo -n "Agent status after request: "
  curl --noproxy '*' -fsS \
    -H "X-ReDebug-Token: $TOKEN" \
    "http://127.0.0.1:$CONTROL_PORT/status" || true
  echo
  cat "$LOG_FILE"
  exit 1
fi

if ! rg -q '"className":"com.github.redebug.sample.service.FileListService"' "$RECORDING/calls.jsonl"; then
  echo "FAIL: FileListService was not found in the trace."
  cat "$RECORDING/calls.jsonl"
  exit 1
fi

if ! rg -q '"line":1[0-9].*"name":"normalized"' "$RECORDING/snapshots.jsonl"; then
  echo "FAIL: FileListService local variables were not captured."
  cat "$RECORDING/snapshots.jsonl"
  exit 1
fi

echo "PASS: Spring Boot request was recorded successfully."
echo "Diagnostics: $DIAGNOSTICS"
echo "HTTP response: $RESPONSE"
echo "Recording: $RECORDING"
echo "Application log: $LOG_FILE"
