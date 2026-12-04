#!/usr/bin/env bash
set -euo pipefail

RESOURCES="$(cd "$(dirname "$0")" && pwd)"
export JAVA_HOME="$RESOURCES/redebug-runtime"
if [[ ! -x "$JAVA_HOME/bin/java" ]]; then
  echo "ReDebug 内置 Java 运行时不可用。" >&2
  exit 1
fi
exec "$RESOURCES/redebug-backend/bin/redebug-mcp" "$@"
