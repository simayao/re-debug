#!/usr/bin/env bash
set -euo pipefail

APP_DIR="$(cd "$(dirname "$0")" && pwd)"
if [[ "$(uname -s)" != Linux || "$(uname -m)" != x86_64 ]]; then
  echo "需要 Linux x86_64。" >&2; exit 1
fi
if [[ ! -x "$APP_DIR/electron" || ! -x "$APP_DIR/resources/redebug-runtime/bin/java" || ! -f "$APP_DIR/resources/redebug-agent.jar" || ! -x "$APP_DIR/resources/redebug-mcp" ]]; then
  echo "应用包不完整。" >&2; exit 1
fi
if ! command -v ldd >/dev/null; then echo "需要 ldd 检查系统依赖。" >&2; exit 1; fi
DEPENDENCIES="$(ldd "$APP_DIR/electron")"
if [[ "$DEPENDENCIES" == *"not found"* ]]; then
  printf '%s\n' "$DEPENDENCIES" >&2
  echo "Electron 缺少系统动态库。" >&2; exit 1
fi
export JAVA_HOME="$APP_DIR/resources/redebug-runtime"
"$JAVA_HOME/bin/java" -version
RESPONSE="$(printf '%s\n' '{"id":1,"action":"discover","params":{"directory":"/tmp"}}' | "$APP_DIR/resources/redebug-backend/bin/redebug-bridge")"
if ! printf '%s' "$RESPONSE" | grep -q '"targets"'; then
  printf '后端请求失败：%s\n' "$RESPONSE" >&2; exit 1
fi
MCP_RESPONSE="$(printf '%s\n' '{"jsonrpc":"2.0","method":"notifications/initialized"}' '{"jsonrpc":"2.0","id":1,"method":"tools/list"}' | REDEBUG_RECORDINGS=/tmp "$APP_DIR/resources/redebug-mcp")"
if ! printf '%s' "$MCP_RESPONSE" | grep -q '"list_targets"'; then
  printf 'MCP 请求失败：%s\n' "$MCP_RESPONSE" >&2; exit 1
fi
printf '%s\n' '平台、动态库、内置 Java、后端和 MCP 检查通过。请在桌面环境运行 ./redebug 验证图形界面。'
