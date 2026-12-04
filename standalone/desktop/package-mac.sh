#!/usr/bin/env bash
set -euo pipefail

if [[ "$(uname -s)" != Darwin ]]; then
  echo "此脚本需要在目标 macOS 架构上运行。" >&2
  exit 1
fi
DESKTOP_DIR="$(cd "$(dirname "$0")" && pwd)"
ROOT_DIR="$(cd "$DESKTOP_DIR/../.." && pwd)"
JDK_DIR="${REDEBUG_PACKAGE_JDK:-$(/usr/libexec/java_home -v 17)}"
ELECTRON_APP="$DESKTOP_DIR/node_modules/electron/dist/Electron.app"
if [[ ! -x "$JDK_DIR/bin/jlink" || ! -d "$ELECTRON_APP" ]]; then
  echo "需要 JDK 17 的 jlink 和已安装的 Electron。" >&2
  exit 1
fi
"$ROOT_DIR/gradlew" -p "$ROOT_DIR" :agent:fatAgentJar :standalone:installDist
npm --prefix "$DESKTOP_DIR" run build
OUTPUT_ROOT="$ROOT_DIR/standalone/build/distributions"
mkdir -p "$OUTPUT_ROOT"
PACKAGE_DIR="$(mktemp -d "${TMPDIR:-/tmp}/redebug-package-XXXXXXXX")"
trap 'rm -rf "$PACKAGE_DIR"' EXIT
APP_DIR="$PACKAGE_DIR/ReDebug.app"
ditto "$ELECTRON_APP" "$APP_DIR"
RESOURCES="$APP_DIR/Contents/Resources"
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
/usr/libexec/PlistBuddy -c 'Set :CFBundleName ReDebug' "$APP_DIR/Contents/Info.plist"
/usr/libexec/PlistBuddy -c 'Set :CFBundleDisplayName ReDebug' "$APP_DIR/Contents/Info.plist"
/usr/libexec/PlistBuddy -c 'Set :CFBundleIdentifier com.github.redebug.desktop' "$APP_DIR/Contents/Info.plist"
xattr -cr "$APP_DIR"
codesign --force --deep --sign - "$APP_DIR" >/dev/null
ARCH="$(uname -m)"
ditto -c -k --sequesterRsrc --keepParent "$APP_DIR" "$PACKAGE_DIR/ReDebug-macos-$ARCH.zip"
DESTINATION="$OUTPUT_ROOT/ReDebug-macos-$ARCH-$(date +%Y%m%d-%H%M%S)-$$.zip"
cp "$PACKAGE_DIR/ReDebug-macos-$ARCH.zip" "$DESTINATION"
printf 'Archive: %s\n' "$DESTINATION"
