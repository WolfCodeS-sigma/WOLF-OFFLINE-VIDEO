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

# 40 minutes was not enough: run 52528188368's assembly was killed at 2400 s with 1719 of
# 2160 frames written (AssertionError: expected 2160 but was 1719), so the join of a 90-second
# film - 2160 frames through MediaMuxer on the emulator - needs about 50 minutes and gets 90.
# One method, not the class. Running the class also ran `theAppRunPathProducesTheFilm`, which
# takes the whole app path: it synthesised a 246,850 ms narration and re-timed the film from 24
# to 5,938 frames, then rendered every one of them on the emulator. Run 52631109133 was killed
# at 9,000 s with the join long finished and that test still rendering; run 52593547568 lost the
# same way. The join is what this job is for.
# R-10.10 rides in the same invocation. It used to be a second gradle call, and that call never
# found its inputs: `connectedDebugAndroidTest` reinstalls the app, and reinstalling wipes the
# external files directory the script had just pushed the segments and the plan into, so run
# 52665578091's TTS pass died with "الخطة plan.json مش في الأصول ولا في مجلد التطبيق" after the
# main film had already been written. Two methods in one run means one install and one push.
# The app-path smoke test stays out: it is the whole engine, not the join.
ASSEMBLY_METHODS="com.wolfcodes.offline.WolfStoryAssemblyTest#assembleTheFilmOnTheDevice"
if [ "${WANTS_NARRATION}" = "yes" ]; then
  ASSEMBLY_METHODS="${ASSEMBLY_METHODS},com.wolfcodes.offline.WolfStoryAssemblyTest#theSameFilmIsSpokenByTheDevice"
fi
timeout --signal=KILL 9000 gradle --no-daemon :app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class="${ASSEMBLY_METHODS}" \
  -Pandroid.testInstrumentationRunnerArguments.plan=plan.json \
  -Pandroid.testInstrumentationRunnerArguments.tts="${WANTS_NARRATION}" || STATUS=$?
echo "assembly test exit status: ${STATUS}"
# What the assembler itself said, straight into the job log. The numbers that decide whether a
# join is short are in the app's own log, and until now they only existed inside the device's
# logcat, which never reached the job when the assembly failed (runs 52528188368 and 52593547568).
echo "--- assembler log ---"
grep -a -E "R-1.3|WolfStoryFilmAssembler|assembled|MediaMuxer|frames" "${EVIDENCE}/logcat-assembly.txt" 2>/dev/null | tail -25 || true
echo "--- the film as the app wrote it ---"
timeout 60 adb shell ls -la "${EXT}" 2>/dev/null | grep -E "mp4|report|txt" || true
timeout 300 adb pull "${EXT}/${OUTPUT_NAME}" "${EVIDENCE}/${OUTPUT_NAME}" || true
timeout 120 adb pull "${EXT}/assembly-report.txt" "${EVIDENCE}/assembly-report.txt" || true
if [ -f "${EVIDENCE}/assembly-report.txt" ]; then
  echo "--- assembly report ---"
  cat "${EVIDENCE}/assembly-report.txt"
fi

# R-10.10: the second version of the same film - spoken by the device instead of the recording,
# with the same script and the same dictionary - so the owner compares the voice and nothing else.
if [ "${WANTS_NARRATION}" = "yes" ]; then
  # The join above already produced this one, in the same install (see the note there).
  TTS_NAME=$(python3 -c "import json;n=json.load(open('${PLAN_FILE}')).get('outputName','WOLF-story-16x9.mp4');print(n.replace('.mp4','-tts.mp4'))")
  # Downloads, not the app's external files directory: the test runner uninstalls the package
  # when the instrumentation run ends, and the uninstall takes that directory with it. Run
  # 52681130341 assembled the TTS film and then found nothing to pull, which read like the pass
  # had produced no film at all.
  # A plan that is already voiced by the device has no second voice to compare, so the
  # comparison pass is skipped on purpose (the test says so with an assumption) and there is no
  # file to collect. Run 52719727560 joined the whole film, published it, and was still reported
  # as a failed job because this pull missed a file that was never supposed to exist.
  PLAN_VOICE=$(python3 -c "import json;print(json.load(open('${PLAN_FILE}')).get('narrationSource','recording'))")
  if [ "${PLAN_VOICE}" = "tts" ]; then
    echo "the plan's own voice is the device; no separate comparison pass"
  else
    timeout 300 adb pull "${PUBLIC}/${TTS_NAME}" "${EVIDENCE}/${TTS_NAME}" || STATUS=1
    timeout 120 adb pull "${PUBLIC}/narration-tts.wav" "${EVIDENCE}/narration-tts.wav" || true
  fi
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
