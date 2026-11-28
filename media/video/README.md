# Project video — production pipeline

A short narrated video (≈ 90–105 s, 1920×1080, 30 fps, H.264, no music) presenting the engine, made with
the same approach and voice as the author's EventConductor and Mateu videos (this pipeline is adapted
from theirs). One command renders one master: `./render.sh en` or `./render.sh es`. Nothing rendered is
committed (`build/` is git-ignored) and **nothing is uploaded anywhere**.

## Rules

- **Nothing drawn by hand for product screens.** The demo site is the real public site
  (https://zcbe-demo.netlify.app), driven and filmed with Playwright: real clicks, real searches, real
  answers. The Raspberry Pi is the author's own photos. The thesis, the chart and the architecture are
  HTML scenes (diagrams) whose numbers come from `docs/results/JOURNAL.md` — see `FACTS.md`.
- **Deterministic rendering.** HTML scenes draw any instant with `render(t)`; the compositor renders the
  master frame by frame (one screenshot per frame) and pipes it to ffmpeg.
- **Narration first.** Each scene lasts as long as its own narration in that language (+ padding), so
  the EN and ES masters have their own timelines. Subtitles come from the same TTS sentences.
- **Voice.** Kokoro-82M (`hexgrad/Kokoro-82M`, pinned revision), local and offline: EN `af_heart`,
  ES `ef_dora` — the voices of the other videos.
- **Two languages.** Two masters, each with `.srt` subtitles in EN and ES (not burned in).
- **Honest demo.** The demo is a fictional hotel brand on synthetic data; the narration says so, a label
  stays on screen, and every booking is a TEST booking.

## Live footage: how it is filmed

`scripts/record-live.mjs` takes one 1440×810 screenshot (device scale 2) per video frame and keys a
camera that the compositor applies. A shot uses one of two clocks:

- **real** (search, WebAssembly): the page keeps its own clock while frames are taken one by one. These
  pages *measure time* (the search page's "µs of compute" and "round trip"; the WebAssembly benchmark),
  and a faked clock would make those figures fake. So these scenes are a **recording of the real
  interaction**, paced frame by frame, not a paused-clock rendering: network replies and measurements are
  real, only the wall-clock pacing between frames is not exactly 1/30 s (≈ 60 ms per frame on the author's
  laptop, so the page lives ~2× slower than the video shows; nothing on these pages animates with time).
- **paused** (the hold page of the booking scene): `page.clock` installed at the real current time and
  paused, advanced exactly 1/30 s per frame, so the hold's countdown ticks at video speed.

The figures the site answered while filmed are kept in `build/<lang>/live/<scene>/index.json`
(`result`, `recordedAt`).

### Booking scene (`live-booking.mjs`) — scripted, not in the current masters

Search → "Book (test)" → hold with countdown → confirm (fictional name "Jane Test") → `TEST-` reference →
the same search again, where the offer is gone. It films a hotel whose offer is a *last unit*, found by
`scripts/find-last-unit.mjs` with searches only (in the results for 1 room, absent for 2 rooms). It is
filmed in three parts (real clock / paused clock / real clock); where a click leads to a page filmed in the
next part, the click is real, its navigation is cancelled, and the next part opens the URL it led to, so
every request is made once.

**Status (2026-11-28):** the public write side answers, but rejects every browser request with
`403 Invalid CORS request`: `BookingController` allows only `localhost` origins
(`@CrossOrigin(originPatterns = {"http://localhost:[*]", "http://127.0.0.1:[*]"})`) and the Netlify proxy
forwards the browser's `Origin: https://zcbe-demo.netlify.app`. Until that is fixed and redeployed, the
masters are rendered with `SKIP_SCENES=booking`. Once it is fixed: `./render.sh en && ./render.sh es`
(the timeline then includes the scene; each master makes one real TEST booking, wiped by the nightly reset).

## Layout

| Path | What |
|---|---|
| `render.sh` | the one command: tts → timeline → record → render → mix + srt → assemble → thumbnail + descriptions |
| `script.json` | scenes: id, view (+ spec), EN/ES narration (`{"text","say"}` when the ear needs another spelling than the subtitle), `gap`/`extra` per scene, YouTube chapter marks, links |
| `strings.{en,es}.json` | on-screen text of the HTML scenes |
| `FACTS.md` | each claim → the journal line, README passage or filmed answer it rests on |
| `live.mjs`, `live-booking.mjs` | what is clicked and filmed on the public site, keyed to the narration (`s.untilCue(i)`) |
| `scenes/player.html`, `series.js`, `series.css` | the compositor (window chrome, the live view, scene fades), Mateu reel visual language |
| `scenes/scenes.js` | this video's HTML scenes: `photo` (the Pi), `thesis`, `chart`, `arch`, `closing`, `thumb` |
| `scripts/tts.py` | narration → one WAV per sentence + `timing.json` (cached per sentence) |
| `scripts/timeline.mjs` | scene lengths and sentence cues of one master (`SKIP_SCENES` leaves scenes out) |
| `scripts/record-live.mjs` | the live recorder (two clocks, per-frame screenshots, cursor overlay, camera keys) |
| `scripts/render-video.mjs` | frames → silent master; `--stills 3,12.5` for single frames; `--thumb` |
| `scripts/mix.py`, `scripts/srt.mjs`, `scripts/assemble.sh` | narration track; `.srt` in EN and ES timed to the master; final encode |
| `scripts/youtube.mjs` | `zcbe-descriptions.md`: titles, EN/ES YouTube descriptions with chapters, LinkedIn posts — a draft for review |
| `scripts/find-last-unit.mjs` | read-only probe for the booking scene |
| `scripts/check-asr.py` | optional self-check: Whisper transcribes every sentence back and flags garbled lines |

## Use

Needs Node 20+, ffmpeg (libx264), Python 3.12 with the Kokoro stack, and network access to the demo.
The TTS stack is not installed here: point `TOOLS` at an existing one (a `venv/` with `kokoro` and
`soundfile`, and `hf/` with the Kokoro weights), e.g. the EventConductor video pipeline's `build/tools`.

```bash
cd media/video
npm ci                                                   # Playwright + fonts (Chromium from the Playwright cache)
export TOOLS=~/IdeaProjects/ec-video-pipeline/media/video-series/build/tools
SKIP_SCENES=booking ./render.sh en                        # → build/out/zcbe-en.mp4, .srt, .es.srt, thumbnail, descriptions
$TOOLS/asr/bin/python -I scripts/check-asr.py build/en/audio en   # optional ASR self-check (faster-whisper)
```

Current scope: **the English master only**. It ships with English and Spanish subtitles (the Spanish
track is the Spanish narration of `script.json`, synthesised only to time the cues; no Spanish master is
rendered) and an English description draft. A Spanish master is still one command away
(`./render.sh es`, then `LANGS=en,es node scripts/youtube.mjs build/out`).

The recorded frames and the intermediate video are deleted after assembling (`KEEP_FRAMES=1` keeps them;
`SKIP_RECORD=1` reuses them). `node scripts/render-video.mjs en --stills 12,40.5` renders single frames.
