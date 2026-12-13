#!/usr/bin/env bash
# Runs the Filament single-shot instrumented test on the emulator and pulls the
# produced MP4, its render manifest, the decoded PNG frames and the text report
# into $GITHUB_WORKSPACE/evidence so the workflow can commit them to the branch.
#
# Every stage writes a marker to the branch, so a run that dies silently can still
# be diagnosed from the branch history alone.
set -uo pipefail

: "${GITHUB_WORKSPACE:?GITHUB_WORKSPACE is not set}"

PKG="com.wolfcodes.offline"
EXT="/sdcard/Android/data/${PKG}/files"
EVIDENCE="${GITHUB_WORKSPACE}/evidence"
TEST_CLASS="com.wolfcodes.offline.WolfFilamentShotMp4IntegrationTest"
STATUS=0

mkdir -p "$EVIDENCE"

mark() {
  local name="$1"
  {
    echo "stage: $name"
    echo "at: $(date -u +%Y-%m-%dT%H:%M:%SZ)"
  } > "${EVIDENCE}/${name}.txt"
  (
    cd "$GITHUB_WORKSPACE" || exit 0
    git config user.name "wolf-ci"
    git config user.email "ci@wolfcodes.local"
    git add -f "${EVIDENCE}/${name}.txt" || exit 0
    git commit -q -m "ci: stage ${name} [skip ci]" || exit 0
    for attempt in 1 2 3; do
      git pull --rebase --quiet origin HEAD:refs/heads/tmp-sync 2>/dev/null || true
      git push --quiet origin HEAD:"${GITHUB_REF_NAME}" && return 0
      sleep 3
    done
  ) || true
}

mark "stage-01-emulator-ready"
echo "Android API: $(adb shell getprop ro.build.version.sdk | tr -d '\r')"
adb shell wm size || true

# Capture logcat continuously from before the test starts, so a stall still leaves a
# trace in the evidence directory.
adb logcat -c || true
adb logcat -v threadtime > "${EVIDENCE}/logcat-during-test.txt" 2>/dev/null &
LOGCAT_PID=$!

mark "stage-02-test-start"
# Hard ceiling: a hung GPU driver must not eat the whole job again.
timeout --signal=KILL 1500 gradle --no-daemon :app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class="${TEST_CLASS}" || STATUS=$?
echo "connectedDebugAndroidTest exit status: ${STATUS}"
kill "$LOGCAT_PID" 2>/dev/null || true
sleep 1
timeout 60 adb logcat -d -v threadtime > "${EVIDENCE}/logcat.txt" 2>/dev/null || true
mark "stage-03-test-finished"

echo "--- device evidence directory ---"
timeout 60 adb shell ls -la "$EXT" || true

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

for name in $(timeout 60 adb shell ls "${EXT}" 2>/dev/null | tr -d '\r'); do
  [ -n "$name" ] || continue
  pull_evidence "$name" || true
done

echo "--- collected evidence ---"
ls -la "$EVIDENCE" || true
exit "$STATUS"
