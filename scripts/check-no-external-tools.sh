#!/usr/bin/env bash
# Fails if anything in the delivery path reaches for an outside media tool.
#
# The project's fourth constraint: the film is produced by our own code - Filament for the
# frames, MediaCodec for the encoding, MediaMuxer for the container, MediaExtractor and
# MediaCodec for the audio. No FFmpeg, no ffprobe, no external encoder, not even a
# stream copy, because an outside tool touching the delivered file is a violation whether
# or not it re-encodes.
set -uo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
STATUS=0

echo "checking the workflows and the scripts for outside media tools"
while IFS= read -r hit; do
  echo "  forbidden tool: $hit" >&2
  STATUS=1
# A comment that names the forbidden tool is documentation, not a call, so comment lines
# are skipped: only code that could actually run matters.
done < <(grep -rInE '\b(ffmpeg|ffprobe|avconv|gst-launch|handbrake|libav)\b' \
  "$ROOT/.github" "$ROOT/scripts" 2>/dev/null \
  | grep -v 'check-no-external-tools.sh' \
  | grep -vE ':[0-9]+:[[:space:]]*#' || true)

echo "checking the app sources for outside media tools"
while IFS= read -r hit; do
  echo "  forbidden tool: $hit" >&2
  STATUS=1
done < <(grep -rInE '\b(ffmpeg|ffprobe|avconv|libavcodec)\b' \
  "$ROOT/app/src/main" "$ROOT/app/src/test" 2>/dev/null | grep -vE 'FFmpeg and no external encoder|no FFmpeg' || true)

if [ "$STATUS" -ne 0 ]; then
  echo "the delivery path must use only Android's own media APIs" >&2
  exit 1
fi
echo "no outside media tool is referenced"
