#!/usr/bin/env bash
# Runs Shiori's emulator smoke test (app/src/androidTest/.../shiori/) on the connected device.
#
#   tools/shiori-smoke-run.sh             # debug build
#   tools/shiori-smoke-run.sh shioriMinified   # R8-minified release build, debug-signed
#
# Used by .github/workflows/shiori-smoke.yml inside the emulator; works the same locally.
# On failure it saves the test's screenshot and logcat to app/build/shiori-smoke/.
set -euo pipefail

build_type="${1:-debug}"
case "$build_type" in
  debug | shioriMinified) ;;
  *) echo "Usage: $0 [debug|shioriMinified]" >&2; exit 2 ;;
esac

adb wait-for-device
adb shell rm -f /data/local/tmp/shiori-smoke-failure.png
adb logcat -c || true

status=0
./gradlew --no-daemon --stacktrace \
  "-Dorg.gradle.jvmargs=-Xmx6g -XX:MaxMetaspaceSize=1536m -Dfile.encoding=UTF-8" \
  "-Pkotlin.daemon.jvmargs=-Xmx3g" \
  "-PshioriTestBuildType=${build_type}" -PreleaseAbi=x86_64 \
  "-Pandroid.testInstrumentationRunnerArguments.package=moe.antimony.hoshi.shiori" \
  "connected${build_type^}AndroidTest" || status=$?

if (( status != 0 )); then
  mkdir -p app/build/shiori-smoke
  adb pull /data/local/tmp/shiori-smoke-failure.png app/build/shiori-smoke/ || true
  adb logcat -d > app/build/shiori-smoke/logcat.txt || true
fi
exit "$status"
