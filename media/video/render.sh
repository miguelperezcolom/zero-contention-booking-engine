#!/usr/bin/env bash
# Renders one master:  ./render.sh <en|es>
#   1 tts        narration of both languages → build/<lang>/audio (cached per sentence)
#   2 timeline   this master's scene lengths = its own narration (+ padding)
#   3 record     the real public site filmed frame by frame (record-live.mjs + live.mjs)
#   4 render     HTML scenes + recorded frames → silent video
#   5 audio/srt  narration mix; .srt in EN and ES timed to this master
#   6 assemble   → $OUT/zcbe-<lang>.mp4, zcbe-<lang>.srt, zcbe-<lang>.<other>.srt, thumbnails, descriptions draft
# Env: TOOLS (a dir with venv/ = Kokoro stack and hf/ = its weights), OUT (default build/out),
#      SKIP_RECORD=1 (reuse frames), ONLY=scene,… (record some scenes), SKIP_SCENES=booking (leave scenes out),
#      SITE (default https://zcbe-demo.netlify.app), KEEP_FRAMES=1 (keep the recorded frames; default: deleted
#      after assembling, the disk is small).
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"; cd "$here"
lang="${1:?en or es}"
TOOLS="${TOOLS:-$here/build/tools}"; OUT="${OUT:-$here/build/out}"
PYV="$TOOLS/venv/bin/python"; export HF_HOME="${HF_HOME:-$TOOLS/hf}" HF_HUB_OFFLINE="${HF_HUB_OFFLINE:-1}"
[ -x "$PYV" ] || { echo "no Kokoro venv at $TOOLS/venv (set TOOLS)"; exit 1; }
[ -d node_modules/playwright ] || npm ci
b="build/$lang"; mkdir -p "$b" "$OUT"

echo "== 1 tts"
for l in en es; do "$PYV" -I scripts/tts.py script.json "$l" "build/$l/audio" 2>&1 | grep -vE 'Warning|warn|^\s*$|WeightNorm|dropout' || true; done
echo "== 2 timeline"
for l in en es; do node scripts/timeline.mjs script.json "build/$l/audio/timing.json" "build/$l/timeline.json"; done
echo "== 3 record"
[ -z "${SKIP_RECORD:-}" ] && node scripts/record-live.mjs "$lang"
echo "== 4 render"
node scripts/render-video.mjs "$lang"
echo "== 5 audio + subtitles"
"$PYV" -I scripts/mix.py "$b/timeline.json" "$b/audio" "$b/narration.wav"
node scripts/srt.mjs "$lang"
echo "== 6 assemble"
scripts/assemble.sh "$lang" "$OUT"
node scripts/render-video.mjs "$lang" --thumb >/dev/null
ffmpeg -y -loglevel error -i "build/thumb-$lang.png" -vf scale=1280:720 "$OUT/zcbe-thumb-$lang.png"
node scripts/youtube.mjs "$OUT"
if [ -z "${KEEP_FRAMES:-}" ]; then rm -rf "$b/live"/*/*.jpg "$b/video.mp4" "$b/stills"; fi
echo "done: $OUT/zcbe-$lang.mp4"
