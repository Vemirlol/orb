#!/usr/bin/env bash
set -euo pipefail

ROOT="src/main/resources/assets/orbital_events/sounds/crystalbloom"
TMP="build/crystal-audio"
GENERATED="build/generated/crystalBloomResources/assets/orbital_events/sounds/crystalbloom"
mkdir -p "$TMP" "$GENERATED"

command -v ffmpeg >/dev/null 2>&1 || {
  echo "ffmpeg is required to generate Crystal Bloom audio" >&2
  exit 1
}

# Opening: preserve the original wake texture, tighten its pacing to the 0..7.3s
# visual opening, add a restrained low resonance and finish before the bloom cue.
ffmpeg -hide_banner -loglevel error -y -i "$ROOT/wake.ogg" \
  -af "atempo=1.36986,highpass=f=38,lowpass=f=9800,aecho=0.82:0.72:58|116:0.15|0.07,afade=t=out:st=6.35:d=0.9" \
  -t 7.3 -c:a libvorbis -q:a 5 "$TMP/wake.ogg"

# Bloom: a denser, faster rising version designed to occupy only the 7.3..14s slot.
ffmpeg -hide_banner -loglevel error -y -i "$ROOT/bloom.ogg" \
  -af "atempo=1.64179,highpass=f=55,lowpass=f=10500,aecho=0.78:0.68:72|144:0.18|0.08,afade=t=out:st=5.75:d=0.9" \
  -t 6.7 -c:a libvorbis -q:a 5 "$TMP/bloom.ogg"

# Short per-crystal impacts. Each has a different spectral focus so the first
# six spires do not sound like the same sample repeated.
ffmpeg -hide_banner -loglevel error -y -i "$ROOT/wake.ogg" \
  -af "atrim=start=0.45:duration=2.75,asetpts=PTS-STARTPTS,highpass=f=105,lowpass=f=7800,aecho=0.75:0.62:42|84:0.16|0.07,volume=8.0,afade=t=out:st=1.95:d=0.8" \
  -t 2.75 -c:a libvorbis -q:a 5 "$TMP/punch1.ogg"
ffmpeg -hide_banner -loglevel error -y -i "$ROOT/bloom.ogg" \
  -af "atrim=start=1.1:duration=2.75,asetpts=PTS-STARTPTS,highpass=f=75,lowpass=f=9200,aecho=0.8:0.7:65|130:0.2|0.08,afade=t=out:st=1.95:d=0.8" \
  -t 2.75 -c:a libvorbis -q:a 5 "$TMP/punch2.ogg"
ffmpeg -hide_banner -loglevel error -y -i "$ROOT/resonance.ogg" \
  -af "atrim=start=0.2:duration=2.75,asetpts=PTS-STARTPTS,asetrate=44100*1.055,aresample=44100,atempo=0.94787,highpass=f=90,lowpass=f=8500,aecho=0.78:0.7:50|100:0.18|0.08,volume=3.0,afade=t=out:st=1.95:d=0.8" \
  -t 2.75 -c:a libvorbis -q:a 5 "$TMP/punch3.ogg"

ffmpeg -hide_banner -loglevel error -y \
  -i "$ROOT/resonance.ogg" -i "$ROOT/resonance.ogg" \
  -i "$ROOT/resonance.ogg" -i "$ROOT/resonance.ogg" \
  -i "$ROOT/resonance.ogg" -i "$ROOT/resonance.ogg" \
  -i "$ROOT/resonance.ogg" -i "$ROOT/resonance.ogg" \
  -filter_complex "[0:a][1:a]acrossfade=d=1.1:c1=tri:c2=tri[x1];[x1][2:a]acrossfade=d=1.1:c1=tri:c2=tri[x2];[x2][3:a]acrossfade=d=1.1:c1=tri:c2=tri[x3];[x3][4:a]acrossfade=d=1.1:c1=tri:c2=tri[x4];[x4][5:a]acrossfade=d=1.1:c1=tri:c2=tri[x5];[x5][6:a]acrossfade=d=1.1:c1=tri:c2=tri[x6];[x6][7:a]acrossfade=d=1.1:c1=tri:c2=tri[x7];[x7]highpass=f=32,lowpass=f=7600,aecho=0.82:0.72:125|250:0.16|0.08,afade=t=out:st=51:d=4[bed]" \
  -map "[bed]" -t 55 -c:a libvorbis -q:a 5 "$TMP/resonance.ogg"

# One final, weightier shatter. No additional tinkle/after cues follow it.
ffmpeg -hide_banner -loglevel error -y -i "$ROOT/shatter.ogg" \
  -af "asetrate=44100*0.94,aresample=44100,atempo=1.06383,highpass=f=28,lowpass=f=9800,aecho=0.84:0.72:88|176|320:0.22|0.12|0.06,afade=t=out:st=15.45:d=1.5" \
  -t 16.95 -c:a libvorbis -q:a 5 "$TMP/shatter.ogg"

# Generated variants live under distinct event filenames so the original
# source recordings remain untouched and Gradle never sees duplicate resources.
for name in wake bloom resonance shatter; do
  install -m 0644 "$TMP/$name.ogg" "$GENERATED/${name}_event.ogg"
done
for name in punch1 punch2 punch3; do
  install -m 0644 "$TMP/$name.ogg" "$GENERATED/$name.ogg"
done

echo "Generated Crystal Bloom audio:"
for name in wake bloom resonance shatter; do
  ffprobe -v error -show_entries format=duration -of csv=p=0 "$GENERATED/${name}_event.ogg" | awk -v n="$name" '{print n ": " $1 " s"}'
done
for name in punch1 punch2 punch3; do
  ffprobe -v error -show_entries format=duration -of csv=p=0 "$GENERATED/$name.ogg" | awk -v n="$name" '{print n ": " $1 " s"}'
done
