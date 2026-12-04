#!/usr/bin/env bash
set -euo pipefail

if [[ "$(uname -s)" != Linux || "$(uname -m)" != x86_64 ]]; then
  echo "请在 Linux x86_64 环境运行此脚本；建议使用 Ubuntu 20.04 构建。" >&2
  exit 1
fi
DESKTOP_DIR="$(cd "$(dirname "$0")" && pwd)"
ROOT_DIR="$(cd "$DESKTOP_DIR/../.." && pwd)"
JDK_DIR="${REDEBUG_PACKAGE_JDK:-${JAVA_HOME:-}}"
if [[ -z "$JDK_DIR" ]]; then
  JAVA_BIN="$(readlink -f "$(command -v java || true)")"
  JDK_DIR="$(dirname "$(dirname "$JAVA_BIN")")"
fi
ELECTRON_DIR="$DESKTOP_DIR/node_modules/electron/dist"
if [[ ! -x "$JDK_DIR/bin/jlink" || ! -x "$ELECTRON_DIR/electron" ]]; then
  echo "需要 Linux x86_64 JDK 17（含 jlink）及在 Linux 安装的 Electron（npm ci）。" >&2
  exit 1
fi
if ! "$JDK_DIR/bin/java" -version 2>&1 | head -1 | grep -Eq 'version "17[.+"]'; then
  echo "打包需要 JDK 17；可用 REDEBUG_PACKAGE_JDK 指定。" >&2
  exit 1
fi
export JAVA_HOME="$JDK_DIR"
"$ROOT_DIR/gradlew" -p "$ROOT_DIR" :agent:fatAgentJar :standalone:installDist
npm --prefix "$DESKTOP_DIR" run build
OUTPUT_ROOT="$ROOT_DIR/standalone/build/distributions"
mkdir -p "$OUTPUT_ROOT"
PACKAGE_DIR="$(mktemp -d "${TMPDIR:-/tmp}/redebug-package-XXXXXXXX")"
trap 'rm -rf "$PACKAGE_DIR"' EXIT
APP_DIR="$PACKAGE_DIR/ReDebug"
mkdir -p "$APP_DIR"
cp -a "$ELECTRON_DIR/." "$APP_DIR/"
RESOURCES="$APP_DIR/resources"
mkdir -p "$RESOURCES/app" "$RESOURCES/redebug-backend"
cp "$DESKTOP_DIR/electron.cjs" "$DESKTOP_DIR/preload.cjs" "$RESOURCES/app/"
cp -R "$DESKTOP_DIR/dist" "$RESOURCES/app/dist"
cat > "$RESOURCES/app/package.json" <<'JSON'
{"name":"redebug-desktop","version":"0.1.0","main":"electron.cjs","private":true}
JSON
cp -R "$ROOT_DIR/standalone/build/install/standalone/." "$RESOURCES/redebug-backend/"
VERSION="$(sed -n 's/^pluginVersion=//p' "$ROOT_DIR/gradle.properties" | tr -d '\r')"
AGENT_JAR="$ROOT_DIR/agent/build/libs/redebug-agent-$VERSION-all.jar"
if [[ ! -f "$AGENT_JAR" ]]; then echo "Agent 构建产物不存在。" >&2; exit 1; fi
cp "$AGENT_JAR" "$RESOURCES/redebug-agent.jar"
cp "$DESKTOP_DIR/bundled-mcp.sh" "$RESOURCES/redebug-mcp"
chmod +x "$RESOURCES/redebug-mcp"
"$JDK_DIR/bin/jlink" --add-modules java.base,java.desktop,java.instrument,java.management,java.naming,java.net.http,java.sql,jdk.httpserver,jdk.management,jdk.crypto.ec,jdk.unsupported,jdk.jdi --strip-debug --no-header-files --no-man-pages --compress=2 --output "$RESOURCES/redebug-runtime"
cat > "$APP_DIR/redebug" <<'LAUNCHER'
#!/usr/bin/env bash
set -euo pipefail
APP_DIR="$(cd "$(dirname "$0")" && pwd)"
exec "$APP_DIR/electron" "$@"
LAUNCHER
chmod +x "$APP_DIR/redebug"
cp "$DESKTOP_DIR/verify-linux.sh" "$APP_DIR/verify-linux"
chmod +x "$APP_DIR/verify-linux"
DESTINATION="$OUTPUT_ROOT/ReDebug-linux-x86_64-$(date +%Y%m%d-%H%M%S)-$$.tar.gz"
tar -C "$PACKAGE_DIR" -czf "$DESTINATION" ReDebug
printf 'Archive: %s\n' "$DESTINATION"
