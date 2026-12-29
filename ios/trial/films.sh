#!/usr/bin/env bash
# films.sh MEDIA_DIR: adds the playback trial's own films to a dev server's
# media (scripts/dev-server.sh). All are invented: test patterns and tones.
# A film that exists already is left alone.
set -euo pipefail
movies="$1/Movies"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

ff() { ffmpeg -nostdin -loglevel error -y "$@"; }

film() { # "Title (Year)" ext, then ffmpeg arguments
  local out="$movies/$1/$1.$2"
  shift 2
  [ -f "$out" ] && return
  mkdir -p "$(dirname "$out")"
  ff "$@" "$work/out.${out##*.}"
  mv "$work/out.${out##*.}" "$out"
}

# One line for each two seconds, naming the second it starts at, so a test can
# tell from the line on the screen where in the film it belongs.
numbered() { # out seconds
  awk -v end="$2" 'function t(s) { return sprintf("%02d:%02d:%02d,000", s / 3600, (s % 3600) / 60, s % 60) }
    BEGIN { for (s = 0; s < end; s += 2) printf "%d\n%s --> %s\nSecond %d\n\n", ++n, t(s), t(s + 2), s }' > "$1"
}

# Ten minutes at about 6 Mbit/s, so that no player holds the whole film: thirty
# seconds of picture, repeated without encoding it again.
long="$movies/Long Causeway (2004)/Long Causeway (2004)"
ferry="$movies/Salt Marsh Ferry (2006)/Salt Marsh Ferry (2006)"
if [ ! -f "$long.mp4" ] || [ ! -f "$ferry.mkv" ]; then
  ff -f lavfi -i "testsrc2=size=1280x720:rate=24:duration=30,noise=alls=12:allf=t" -c:v libx264 -preset veryfast \
    -b:v 6M -maxrate 7M -bufsize 7M -g 48 -sc_threshold 0 -pix_fmt yuv420p "$work/part.mp4"
  film "Long Causeway (2004)" mp4 -stream_loop 19 -i "$work/part.mp4" -f lavfi -i "sine=frequency=440:duration=600" \
    -map 0:v -map 1:a -c:v copy -c:a aac -ac 2 -t 600 -movflags +faststart
  film "Salt Marsh Ferry (2006)" mkv -stream_loop 19 -i "$work/part.mp4" -f lavfi -i "sine=frequency=330:duration=600" \
    -map 0:v -map 1:a -c:v copy -c:a ac3 -ac 6 -t 600
fi
numbered "$long.en.srt" 600
numbered "$ferry.en.srt" 600

# HEVC as ffmpeg marks it in MP4 unless told otherwise (hev1, not hvc1).
hevc=(-f lavfi -i "testsrc2=size=1280x720:rate=24:duration=60" -f lavfi -i "sine=frequency=550:duration=60" -c:a aac -ac 2
  -c:v libx265 -preset ultrafast -x265-params "log-level=error:keyint=48")
film "Blue Cinder (2021)" mp4 "${hevc[@]}" -pix_fmt yuv420p -tag:v hev1
# 10-bit HEVC in Matroska: the picture is copied into HLS.
film "Ten Stars (2022)" mkv "${hevc[@]}" -pix_fmt yuv420p10le

# A styled subtitle: italics, a colour and a place at the top.
cat > "$movies/Blue Cinder (2021)/Blue Cinder (2021).en.ass" << 'ASS'
[Script Info]
ScriptType: v4.00+
PlayResX: 1280
PlayResY: 720

[V4+ Styles]
Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding
Style: Default,Arial,48,&H0000FFFF,&H000000FF,&H00000000,&H00000000,0,0,0,0,100,100,0,0,1,2,0,2,10,10,20,1

[Events]
Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
Dialogue: 0,0:00:00.00,0:00:59.00,Default,,0,0,0,,{\an8\i1}Styled line{\i0} at the top
ASS
