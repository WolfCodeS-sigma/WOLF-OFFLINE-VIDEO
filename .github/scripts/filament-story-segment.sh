#!/usr/bin/env bash
# Renders one story segment on the emulator and pulls its MP4, report and logcat into
# $GITHUB_WORKSPACE/evidence/story so the workflow can commit them to the branch.
#
# The segment index arrives as $1. The emulator-runner action executes its `script`
# one line at a time, so the gradle call cannot use backslash continuations - it has to
# live in a file like this one. A continuation line was passed to gradle as a literal
# backslash and the run died with "Task '\' not found" before the test ever started.
set -uo pipefail

: "${GITHUB_WORKSPACE:?GITHUB_WORKSPACE is not set}"
SEGMENT="${1:?segment index is required}"
# Which plan the run renders. The film reads story/scene-plan.json; a test sequence pushes
# its own plan name through WOLF_STORY_PLAN, and the same test renders both.
PLAN="${WOLF_STORY_PLAN:-story/scene-plan.json}"

PKG="com.wolfcodes.offline"
EXT="/sdcard/Android/data/${PKG}/files"
PUBLIC="/sdcard/Download/WolfStory"
EVIDENCE="${GITHUB_WORKSPACE}/evidence/story"
TEST_CLASS="com.wolfcodes.offline.WolfStorySceneExportTest"
STATUS=0

mkdir -p "$EVIDENCE"

echo "[segment] ${SEGMENT} of ${PLAN}"
echo "Android API: $(adb shell getprop ro.build.version.sdk | tr -d '\r')"

adb logcat -c || true
adb logcat -v threadtime > "${EVIDENCE}/logcat-during-segment-${SEGMENT}.txt" 2>/dev/null &
LOGCAT_PID=$!

# 11.2 s/frame at 1920x1080 with shadows; the longest segment is 299 frames, so 1500 s
# is not enough - give the whole job's ceiling to the test itself.
#
# The renderer sometimes finds one renderable's component data uninitialised on this software
# backend and the process dies on a later frame with SIGSEGV - the segment-4 cellar died on
# frame 1 after frame 0 had already rendered and read back. It is the failure the roadmap
# records as RM-6, and its mitigation is a fresh process, so a run that did not fail its own
# content check is retried. A failed check (AssertionError) is never retried: the same scene
# would fail the same way.
for attempt in 1 2 3; do
  STATUS=0
  timeout --signal=KILL 6600 gradle --no-daemon :app:connectedDebugAndroidTest \
    -Pandroid.testInstrumentationRunnerArguments.class="${TEST_CLASS}" \
    -Pandroid.testInstrumentationRunnerArguments.scene="${SEGMENT}" \
    -Pandroid.testInstrumentationRunnerArguments.plan="${PLAN}" || STATUS=$?
  if [ "$STATUS" -eq 0 ]; then
    break
  fi
  echo "attempt ${attempt} of segment ${SEGMENT} failed with status ${STATUS}"
  if grep -aq "AssertionError" "${EVIDENCE}/logcat-during-segment-${SEGMENT}.txt" 2>/dev/null; then
    echo "the segment failed its own check; not retrying"
    break
  fi
  echo "retrying with a fresh process"
done
echo "connectedDebugAndroidTest exit status: ${STATUS}"

kill "$LOGCAT_PID" 2>/dev/null || true
sleep 1
timeout 60 adb logcat -d -v threadtime > "${EVIDENCE}/logcat-segment-${SEGMENT}.txt" 2>/dev/null || true

echo "--- device evidence directory ---"
timeout 60 adb shell ls -la "$EXT" || true

pull_one() {
  local name="$1"
  if adb pull "${EXT}/${name}" "${EVIDENCE}/${name}" >/dev/null 2>&1 && [ -s "${EVIDENCE}/${name}" ]; then
    echo "pulled ${name} with adb pull"
    return 0
  fi
  if adb exec-out run-as "${PKG}" cat "${EXT}/${name}" > "${EVIDENCE}/${name}" 2>/dev/null && [ -s "${EVIDENCE}/${name}" ]; then
    echo "pulled ${name} with run-as cat"
    return 0
  fi
  echo "could not pull ${name}" >&2
  return 1
}

for name in $(timeout 60 adb shell ls "${EXT}" 2>/dev/null | tr -d '\r'); do
  [ -n "$name" ] || continue
  pull_one "$name" || true
done

# connectedAndroidTest uninstalls the app, so the test also publishes to MediaStore.
echo "--- published evidence ---"
timeout 60 adb shell ls -la "${PUBLIC}" || true
for name in $(timeout 60 adb shell ls "${PUBLIC}" 2>/dev/null | tr -d '\r'); do
  [ -n "$name" ] || continue
  if [ -s "${EVIDENCE}/${name}" ]; then
    continue
  fi
  timeout 300 adb pull "${PUBLIC}/${name}" "${EVIDENCE}/${name}" || true
done

# The collector step cannot reach the device once this script returns, so copy the
# androidTest results and the merged logcat here too.
RESULTS="${GITHUB_WORKSPACE}/app/build/outputs/androidTest-results/connected/debug"
if [ -d "$RESULTS" ]; then
  cp -r "$RESULTS" "${EVIDENCE}/androidtest-results-${SEGMENT}" || true
fi

echo "--- collected evidence ---"
ls -la "$EVIDENCE" || true
exit "$STATUS"
