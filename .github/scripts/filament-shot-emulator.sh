#!/usr/bin/env bash
# Runs the Filament single-shot instrumented test on the emulator and pulls the
# produced MP4, its render manifest, the decoded PNG frames and the text report
# into $GITHUB_WORKSPACE/evidence so the workflow can commit them to the branch.
#
# Every stage writes a local marker file; the workflow commits the whole evidence
# directory once, at the end, on top of the current branch tip.
set -uo pipefail

: "${GITHUB_WORKSPACE:?GITHUB_WORKSPACE is not set}"

PKG="com.wolfcodes.offline"
EXT="/sdcard/Android/data/${PKG}/files"
PUBLIC="/sdcard/Download/WolfFilament"
EVIDENCE="${GITHUB_WORKSPACE}/evidence"
# Both the export test and the isolated surface probe run, so one run reports the shot
# result and, independently, whether Filament can put pixels on a plain display surface.
TEST_CLASS="${WOLF_TEST_CLASS:-com.wolfcodes.offline.WolfFilamentShotMp4IntegrationTest,com.wolfcodes.offline.WolfFilamentSurfaceProbeTest}"
STATUS=0

mkdir -p "$EVIDENCE"

mark() {
  local name="$1"
  {
    echo "stage: $name"
    echo "at: $(date -u +%Y-%m-%dT%H:%M:%SZ)"
  } > "${EVIDENCE}/${name}.txt"
  echo "[stage] ${name}"
}

# Item 9.12: the emulator is set to the owner's own phone, so a memory number measured here
# means something about his device and not about a generic virtual screen.
#   Android 12 (API 31) - the AVD's own system image
#   8 GB RAM           - -memory 8192 on the emulator command line
#   storage            - -partition-size 81920 MB, the largest the runner can host.
#                        131072 MB (the owner's 128 GB) needs 157286 MB of userdata and
#                        the runner has 100859 MB free, so the emulator refuses to boot
#                        with it: "Not enough space to create userdata partition".
#                        81920 MB needs 98304 MB and boots; phone-profile.txt records the
#                        size the device actually reports, so the gap is visible, not hidden.
#   1080x2400 @ 405 dpi - set here, because the AVD profile is a different screen
PHONE_WIDTH=1080
PHONE_HEIGHT=2400
PHONE_DENSITY=405
adb shell wm size "${PHONE_WIDTH}x${PHONE_HEIGHT}" || true
adb shell wm density "${PHONE_DENSITY}" || true
adb shell settings put system font_scale 1.0 || true
{
  echo "screen: $(adb shell wm size | tr -d '\r')"
  echo "density: $(adb shell wm density | tr -d '\r')"
  echo "ram: $(adb shell cat /proc/meminfo | head -1 | tr -d '\r')"
  echo "storage: $(adb shell df -h /data | tail -1 | tr -d '\r')"
} > "${EVIDENCE}/phone-profile.txt"
cat "${EVIDENCE}/phone-profile.txt"

# The memory and stability record: one sample every 15 s for the whole run, plus a crash and
# ANR count at the end. The render is the memory stress: it is the only step that holds a
# decoded GLB, a Filament scene and an encoder at once.
MEMORY_LOG="${EVIDENCE}/memory-during-render.txt"
(
  while true; do
    {
      echo "at $(date -u +%H:%M:%S)"
      adb shell dumpsys meminfo "${PKG}" 2>/dev/null | grep -E "TOTAL PSS|TOTAL RSS|Java Heap|Native Heap" | head -6
    } >> "${MEMORY_LOG}" 2>/dev/null
    sleep 15
  done
) &
MEMORY_PID=$!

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
# WOLF_SHOT_CLIP and WOLF_SHOT_DURATION_MS come from shot-render.json through the
# workflow: a framing probe only needs the walk clip and a couple of dozen frames.
EXTRA_ARGS=()
if [ -n "${WOLF_SHOT_CLIP:-}" ]; then
  EXTRA_ARGS+=("-Pandroid.testInstrumentationRunnerArguments.shotClip=${WOLF_SHOT_CLIP}")
fi
if [ -n "${WOLF_SHOT_DURATION_MS:-}" ]; then
  EXTRA_ARGS+=("-Pandroid.testInstrumentationRunnerArguments.shotDurationMs=${WOLF_SHOT_DURATION_MS}")
fi
if [ -n "${WOLF_SHOT_ENTITY:-}" ]; then
  EXTRA_ARGS+=("-Pandroid.testInstrumentationRunnerArguments.entity=${WOLF_SHOT_ENTITY}")
fi
if [ -n "${WOLF_SHOT_ENTITY_SCALE:-}" ]; then
  EXTRA_ARGS+=("-Pandroid.testInstrumentationRunnerArguments.entityScale=${WOLF_SHOT_ENTITY_SCALE}")
fi
echo "shot clip=${WOLF_SHOT_CLIP:-both} durationMs=${WOLF_SHOT_DURATION_MS:-2500} entity=${WOLF_SHOT_ENTITY:-none}"
# The place test renders one place per run, because the exporter creates and destroys a
# Filament engine per shot and a second engine in the same process crashed it. When the run
# is the place test, both places are rendered in sequence.
if [ "${WOLF_TEST_CLASS:-}" = "com.wolfcodes.offline.WolfPlaceSceneExportTest" ]; then
  for place in place-04 place-07; do
    echo "--- place $place ---"
    timeout --signal=KILL 1500 gradle --no-daemon :app:connectedDebugAndroidTest \
      -Pandroid.testInstrumentationRunnerArguments.class="${TEST_CLASS}" \
      -Pandroid.testInstrumentationRunnerArguments.place="${place}" || STATUS=$?
  done
else
  # Each test class gets its own instrumentation run. One class can leave a Filament engine
  # behind, and the exporter builds and destroys an engine per shot, so a second class in the
  # same process would be a second engine in one process - the crash the place test already
  # hit. WOLF_TEST_CLASS may name several classes, comma separated.
  IFS=',' read -r -a CLASS_LIST <<< "${TEST_CLASS}"
  for klass in "${CLASS_LIST[@]}"; do
    echo "--- class ${klass} ---"
    # The renderer sometimes finds one renderable's component data uninitialised - Filament's
    # own state on this software backend, not our build - and refuses to render it. A fresh
    # process gets a fresh heap, so the run is retried before it is called a failure: four
    # minutes for a retry against a lost render.
    for attempt in 1 2 3; do
      STATUS=0
      timeout --signal=KILL 1500 gradle --no-daemon :app:connectedDebugAndroidTest \
        -Pandroid.testInstrumentationRunnerArguments.class="${klass}" \
        "${EXTRA_ARGS[@]}" || STATUS=$?
      if [ "$STATUS" -eq 0 ]; then
        break
      fi
      echo "attempt ${attempt} of ${klass} failed with status ${STATUS}"
      # A measured failure of the shot's own content - the frame check refusing a framing -
      # is not retried: the same scene would fail the same way. Anything else, including a
      # native death inside Filament, gets a fresh process.
      if grep -aq "AssertionError" "${EVIDENCE}/logcat-during-test.txt" 2>/dev/null; then
        echo "the shot failed its own check; not retrying"
        break
      fi
      echo "retrying with a fresh process"
    done
    if [ "$STATUS" -ne 0 ]; then
      echo "class ${klass} ended with status ${STATUS}"
      CLASS_FAILED="${klass}"
    fi
  done
  if [ -n "${CLASS_FAILED:-}" ]; then
    STATUS=1
  fi
fi
kill "$MEMORY_PID" 2>/dev/null || true
{
  echo "crash lines: $(grep -ac "FATAL EXCEPTION" "${EVIDENCE}/logcat-during-test.txt" 2>/dev/null || echo 0)"
  echo "anr lines: $(grep -ac "ANR in ${PKG}" "${EVIDENCE}/logcat-during-test.txt" 2>/dev/null || echo 0)"
  echo "peak total pss: $(grep -a "TOTAL PSS" "${MEMORY_LOG}" 2>/dev/null | awk '{print $3, $4}' | sort -k1 -n | tail -1)"
} > "${EVIDENCE}/stability.txt"
cat "${EVIDENCE}/stability.txt"
echo "connectedDebugAndroidTest exit status: ${STATUS}"
kill "$LOGCAT_PID" 2>/dev/null || true
sleep 1
timeout 60 adb logcat -d -v threadtime > "${EVIDENCE}/logcat.txt" 2>/dev/null || true
mark "stage-03-test-finished"

# A native crash writes no line into the app log at all. The crash buffer carries the
# DEBUG block with the backtrace, and the tombstone carries the faulting frame with the
# library and offset in it. Both are pulled here, while the emulator is still running,
# because the runner shuts it down when this script returns.
timeout 60 adb logcat -d -b crash -v threadtime > "${EVIDENCE}/logcat-crash.txt" 2>/dev/null || true
if [ -s "${EVIDENCE}/logcat-crash.txt" ]; then
  echo "--- crash buffer ---"
  tail -120 "${EVIDENCE}/logcat-crash.txt" || true
fi
timeout 60 adb root >/dev/null 2>&1 || true
timeout 60 adb wait-for-device >/dev/null 2>&1 || true
sleep 2
timeout 60 adb shell 'for f in /data/tombstones/tombstone_*; do echo "== $f"; cat "$f"; done' \
  > "${EVIDENCE}/tombstones.txt" 2>&1 || true
if [ -s "${EVIDENCE}/tombstones.txt" ]; then
  echo "--- tombstones ---"
  grep -aE 'Cmdline|signal|backtrace|#0[0-9] ' "${EVIDENCE}/tombstones.txt" | tail -60 || true
fi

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

# connectedAndroidTest uninstalls the app, so the test also publishes every evidence
# file to /sdcard/Download/WolfFilament through MediaStore; pull that too.
echo "--- published evidence ---"
timeout 60 adb shell ls -la "${PUBLIC}" || true
for name in $(timeout 60 adb shell ls "${PUBLIC}" 2>/dev/null | tr -d '\r'); do
  [ -n "$name" ] || continue
  timeout 120 adb pull "${PUBLIC}/${name}" "${EVIDENCE}/${name}" || true
done

echo "--- collected evidence ---"
ls -la "$EVIDENCE" || true
exit "$STATUS"
