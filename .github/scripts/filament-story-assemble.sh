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
PLAN_ASSET="${WOLF_STORY_PLAN:-story/scene-plan.json}"
PLAN_FILE="$GITHUB_WORKSPACE/app/src/main/assets/${PLAN_ASSET}"
OUTPUT_NAME=$(python3 -c "import json;print(json.load(open('${PLAN_FILE}')).get('outputName','WOLF-story-16x9.mp4'))")
echo "plan: ${PLAN_ASSET} -> ${OUTPUT_NAME}"
adb push "$PLAN_FILE" "${EXT}/plan.json" || STATUS=1
# The narration is optional, and the plan decides: the film has a voice, the test sequence
# declares `narration: false` and gets the app's silent AAC track instead. The file exists in
# the repository either way, so its presence on disk is not the signal.
WANTS_NARRATION=$(python3 -c "import json;print('yes' if json.load(open('${PLAN_FILE}')).get('narration',True) else 'no')")
echo "narration: ${WANTS_NARRATION}"
if [ "${WANTS_NARRATION}" = "yes" ] && [ -f "$GITHUB_WORKSPACE/media/narration-shakir.mp3" ]; then
  adb push "$GITHUB_WORKSPACE/media/narration-shakir.mp3" "${EXT}/narration-shakir.mp3" || STATUS=1
fi

adb logcat -c || true
adb logcat -v threadtime > "${EVIDENCE}/logcat-assembly.txt" 2>/dev/null &
LOGCAT_PID=$!

# Both versions are assembled inside one instrumentation run. Gradle uninstalls the app when a run
# ends, and that takes the pushed segments and plan with it: a second run found an empty app
# directory, and its TTS test failed on a missing plan.json (run 52004917573). One run, both tests,
# one install.
ASSEMBLY_CLASSES="com.wolfcodes.offline.WolfStoryAssemblyTest"
TTS_ARGS=""
if [ "${WANTS_NARRATION}" = "yes" ]; then
  TTS_ARGS="-Pandroid.testInstrumentationRunnerArguments.tts=yes"
fi
timeout --signal=KILL 2400 gradle --no-daemon :app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class="${ASSEMBLY_CLASSES}" \
  -Pandroid.testInstrumentationRunnerArguments.plan=plan.json \
  ${TTS_ARGS} || STATUS=$?
echo "assembly test exit status: ${STATUS}"

# R-10.10: the second version of the same film - spoken by the device instead of the recording,
# with the same script and the same dictionary - so the owner compares the voice and nothing else.
if [ "${WANTS_NARRATION}" = "yes" ]; then
  TTS_NAME=$(python3 -c "import json;n=json.load(open('${PLAN_FILE}')).get('outputName','WOLF-story-16x9.mp4');print(n.replace('.mp4','-tts.mp4'))")
  # From the public folder, not the app's own: the app is uninstalled when the run ends.
  timeout 300 adb pull "${PUBLIC}/${TTS_NAME}" "${EVIDENCE}/${TTS_NAME}" || STATUS=1
  timeout 120 adb pull "${PUBLIC}/narration-tts.wav" "${EVIDENCE}/narration-tts.wav" || true
fi

kill "$LOGCAT_PID" 2>/dev/null || true
sleep 1
timeout 60 adb logcat -d -v threadtime > "${EVIDENCE}/logcat-assembly-tail.txt" 2>/dev/null || true

echo "--- published film ---"
timeout 60 adb shell ls -la "$PUBLIC" || true
for name in "$OUTPUT_NAME" assembly-report.txt sequence-assembly-report.txt \
    cover_landscape.png cover_vertical.png teaser_15s.mp4 publish_pack.txt; do
  timeout 300 adb pull "${PUBLIC}/${name}" "${EVIDENCE}/${name}" || true
done
echo "--- collected ---"
ls -la "$EVIDENCE" || true
exit "$STATUS"
