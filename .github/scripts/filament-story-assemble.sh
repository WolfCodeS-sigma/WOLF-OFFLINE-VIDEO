#!/usr/bin/env bash
# Joins the rendered segments and the narration into the film, on the device.
#
# The join is a container job, so it runs through MediaMuxer inside the app, not through an
# outside media tool: no ffmpeg, no ffprobe, not even a stream copy. This script only moves
# files onto the emulator and pulls the result back.
set -uo pipefail

: "${GITHUB_WORKSPACE:?GITHUB_WORKSPACE is not set}"
PKG="com.wolfcodes.offline"
EXT="/sdcard/Android/data/${PKG}/files"
PUBLIC="/sdcard/Download/WolfStory"
EVIDENCE="${GITHUB_WORKSPACE}/evidence/story"
STATUS=0

mkdir -p "$EVIDENCE"
echo "--- segments to assemble ---"
ls -la "$EVIDENCE" || true

# The app has to be installed before its external files directory exists.
adb install -r "$GITHUB_WORKSPACE/app/build/outputs/apk/debug/app-debug.apk" || true
adb shell mkdir -p "$EXT" || true

for file in "$EVIDENCE"/segment-*.mp4; do
  [ -e "$file" ] || continue
  adb push "$file" "${EXT}/$(basename "$file")" || STATUS=1
done
adb push "$GITHUB_WORKSPACE/app/src/main/assets/story/scene-plan.json" "${EXT}/scene-plan.json" || STATUS=1
adb push "$GITHUB_WORKSPACE/media/narration-shakir.mp3" "${EXT}/narration-shakir.mp3" || STATUS=1

adb logcat -c || true
adb logcat -v threadtime > "${EVIDENCE}/logcat-assembly.txt" 2>/dev/null &
LOGCAT_PID=$!

timeout --signal=KILL 2400 gradle --no-daemon :app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.wolfcodes.offline.WolfStoryAssemblyTest || STATUS=$?
echo "assembly test exit status: ${STATUS}"

kill "$LOGCAT_PID" 2>/dev/null || true
sleep 1
timeout 60 adb logcat -d -v threadtime > "${EVIDENCE}/logcat-assembly-tail.txt" 2>/dev/null || true

echo "--- published film ---"
timeout 60 adb shell ls -la "$PUBLIC" || true
for name in WOLF-story-16x9.mp4 assembly-report.txt; do
  timeout 300 adb pull "${PUBLIC}/${name}" "${EVIDENCE}/${name}" || true
done
echo "--- collected ---"
ls -la "$EVIDENCE" || true
exit "$STATUS"
