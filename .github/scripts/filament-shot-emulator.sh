#!/usr/bin/env bash
# Runs the Filament single-shot instrumented test on the emulator and pulls the
# produced MP4, its render manifest, the decoded PNG frames and the text report
# into $GITHUB_WORKSPACE/evidence so the workflow can commit them to the branch.
set -uo pipefail

: "${GITHUB_WORKSPACE:?GITHUB_WORKSPACE is not set}"

PKG="com.wolfcodes.offline"
EXT="/sdcard/Android/data/${PKG}/files"
EVIDENCE="${GITHUB_WORKSPACE}/evidence"
TEST_CLASS="com.wolfcodes.offline.WolfFilamentShotMp4IntegrationTest"
STATUS=0

mkdir -p "$EVIDENCE"

echo "Android API: $(adb shell getprop ro.build.version.sdk | tr -d '\r')"
adb shell wm size

gradle --no-daemon :app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class="${TEST_CLASS}" || STATUS=$?
echo "connectedDebugAndroidTest exit status: ${STATUS}"

echo "--- device evidence directory ---"
adb shell ls -la "$EXT" || true

pull_evidence() {
  local name="$1"
  if adb pull "${EXT}/${name}" "${EVIDENCE}/${name}" >/dev/null 2>&1; then
    echo "pulled ${name} with adb pull"
    return 0
  fi
  if adb exec-out run-as "${PKG}" cat "${EXT}/${name}" > "${EVIDENCE}/${name}" 2>/dev/null; then
    if [ -s "${EVIDENCE}/${name}" ]; then
      echo "pulled ${name} with run-as cat"
      return 0
    fi
  fi
  echo "could not pull ${name}" >&2
  return 1
}

for name in $(adb shell ls "${EXT}" 2>/dev/null | tr -d '\r'); do
  [ -n "$name" ] || continue
  pull_evidence "$name" || true
done

echo "--- collected evidence ---"
ls -la "$EVIDENCE" || true
exit "$STATUS"
