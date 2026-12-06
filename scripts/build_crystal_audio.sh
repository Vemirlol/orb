#!/usr/bin/env bash
set -euo pipefail

TMP="build/crystal-audio"
GENERATED="build/generated/crystalBloomResources/assets/orbital_events/sounds/crystalbloom"
mkdir -p "$TMP" "$GENERATED"

command -v ffmpeg >/dev/null 2>&1 || {
  echo "ffmpeg is required to encode generated Crystal Bloom audio" >&2
  exit 1
}
command -v python3 >/dev/null 2>&1 || {
  echo "python3 is required to synthesize Crystal Bloom audio" >&2
  exit 1
}

# Compose seven distinct, non-looping sound assets from oscillators, filtered
# noise, evolving harmonics and irregular impacts. No source whistle is looped.
python3 scripts/generate_crystal_audio.py "$TMP"

for name in wake bloom resonance shatter punch1 punch2 punch3; do
  ffmpeg -hide_banner -loglevel error -y -i "$TMP/$name.wav" \
    -c:a libvorbis -q:a 5 "$GENERATED/${name}_event.ogg"
done

echo "Generated procedural Crystal Bloom audio:"
for name in wake bloom resonance shatter punch1 punch2 punch3; do
  ffprobe -v error -show_entries format=duration -of csv=p=0 \
    "$GENERATED/${name}_event.ogg" | awk -v n="$name" '{print n ": " $1 " s"}'
done
