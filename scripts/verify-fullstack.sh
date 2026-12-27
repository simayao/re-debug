#!/usr/bin/env bash
# Offline subset for environments where even a loopback bind is unavailable.
set -euo pipefail
cd "$(dirname "$0")/.."
for file in chrome-extension/*.js; do node --check "$file"; done
node --test scripts/tests/*.test.cjs
python3 -B -m unittest scripts.tests.test_fullstack_session
if [[ ${1:-} != --offline-sdk ]]; then
  exec ./gradlew :idea-plugin:test :webstorm-plugin:test :idea-plugin:buildPlugin :webstorm-plugin:buildPlugin
fi

: "${JAVA_HOME:?Set JAVA_HOME to JDK 17}"
cache="${GRADLE_USER_HOME:-$HOME/.gradle}/caches/modules-2/files-2.1"
sdk=( "$cache"/com.jetbrains.intellij.idea/ideaIC/2023.1.5/*/ideaIC-2023.1.5 )
sdk="${IDEA_HOME:-${sdk[0]}}"
[[ -d "$sdk/lib" ]] || { echo "Set IDEA_HOME to the extracted IC 2023.1.5 SDK" >&2; exit 1; }
out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT
deps=$(find "$cache" \( -name junit-4.13.2.jar -o -name hamcrest-core-1.3.jar -o -name gson-2.11.0.jar \) | paste -sd : -)
cp="$out:idea-plugin/src/main/resources:webstorm-plugin/src/main/resources:$deps:$sdk/lib/*:$sdk/plugins/java/lib/*"
tests=(com.github.redebug.plugin.{ChainViewerTest,RecordingManifestIndexTest,ScenarioLinkTest,ScenarioSessionTest,ScenarioDeltaTest,ScenarioIndexTest,ScenarioAnalysisTest,ScenarioQueriesTest,RecordingOptimizationTest,BrowserScenarioStackTest,RecordingLibraryPanelTest,BrowserSourceMapTest,WebStormSourceTest}
       com.github.redebug.webstorm.{ScenarioToolWindowPanelTest,ScenarioSourceTest})
find shared/src/main/java standalone/core/src/main/java idea-plugin/src/main/java webstorm-plugin/src/main/java -name '*.java' > "$out/sources"
for test in "${tests[@]}"; do
  module=idea-plugin
  if [[ $test == com.github.redebug.webstorm.* ]]; then module=webstorm-plugin; fi
  echo "$module/src/test/java/${test//.//}.java" >> "$out/sources"
done
"$JAVA_HOME/bin/javac" -proc:none -encoding UTF-8 -cp "$cp" -d "$out" "@$out/sources"
"$JAVA_HOME/bin/java" -Djava.awt.headless=true --add-opens=java.desktop/javax.swing=ALL-UNNAMED \
  -cp "$cp" org.junit.runner.JUnitCore "${tests[@]}"
