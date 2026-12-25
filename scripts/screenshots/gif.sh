#!/usr/bin/env bash
# Makes docs/screenshots/demo.gif, the README's demo, in one command:
#
#   scripts/screenshots/gif.sh
#
# Builds the server from this tree and runs it on 127.0.0.1:$VCRX_GIF_PORT
# (3791) with a throwaway library, drives it in headless Chrome
# (capture.mjs --tour) and turns the frames into a GIF. No TMDb key and no
# Docker: posters are public-domain or CC BY files from Wikimedia Commons, and
# Sintel plays nine seconds of its own trailer (Blender Foundation, CC BY), on
# a loop. The other films are black video of the right length. Downloads are kept
# in $VCRX_GIF_CACHE for the next run; everything else is removed at the end.
# Needs Go, ffmpeg, curl, python3, Node 20 and Chrome.
set -euo pipefail

repo="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
port="${VCRX_GIF_PORT:-3791}"
got="${VCRX_GIF_CACHE:-${TMPDIR:-/tmp}/vcrx-gif-downloads}"
out="$repo/docs/screenshots/demo.gif"
dir="$(mktemp -d "${TMPDIR:-/tmp}/vcrx-gif-XXXXXX")"
pid=""
# shellcheck disable=SC2329 # invoked by the EXIT trap
cleanup() {
  if [ -n "$pid" ]; then
    kill "$pid" 2> /dev/null || true
    wait "$pid" 2> /dev/null || true
  fi
  rm -rf "$dir"
}
trap cleanup EXIT
mkdir -p "$got" "$dir/config" "$dir/cache" "$dir/frames" "$dir/media/Movies"

fetch() { # url file
  [ -s "$got/$2" ] && return
  curl -fsSL --retry 5 --retry-delay 3 -A "vcrx-demo-gif/1.0" -o "$got/$2.part" "$1"
  mv "$got/$2.part" "$got/$2"
}

# title|year|minutes|genre|poster on Wikimedia Commons
films=(
  "Sintel|2010|15|Fantasy|Sintel_poster.jpg"
  "Big Buck Bunny|2008|10|Animation|Big_buck_bunny_poster_big.jpg"
  "Tears of Steel|2012|12|Science Fiction|Tos-poster.png"
  "Elephants Dream|2006|11|Animation|ElephantsDreamPoster.jpg"
  "Cosmos Laundromat|2015|12|Animation|CosmosLaundromatPoster.jpg"
  "Spring|2019|8|Fantasy|Spring2019PillarPosterBlender.jpg"
  "Charade|1963|113|Mystery|Charade_(1963_poster).jpg"
  "Detour|1945|67|Crime|Detour_(poster).jpg"
  "His Girl Friday|1940|92|Comedy|His_Girl_Friday_(1940_poster)_crop.jpg"
  "Plan 9 from Outer Space|1957|79|Science Fiction|Plan_9_Alternative_poster.jpg"
  "Sherlock Jr.|1924|45|Comedy|Sherlock_jr_poster.jpg"
  "The General|1926|78|Comedy|The_General_(1926)_-_Movie_Poster_2.png"
  "The Phantom of the Opera|1925|93|Horror|Phantom_of_the_opera_1925_poster.jpg"
  "D.O.A.|1949|83|Crime|D.O.A._(1950_poster).jpg"
  "Carnival of Souls|1962|78|Horror|Carnival_of_Souls_(1962_pressbook_cover).jpg"
  "House on Haunted Hill|1959|75|Horror|House_on_Haunted_Hill.jpg"
  "My Man Godfrey|1936|94|Comedy|My_Man_Godfrey_(1936_poster_-_Style_C).jpg"
  "The Cabinet of Dr. Caligari|1920|77|Horror|Das_Cabinet_des_Dr._Caligari.JPG"
  "The Gold Rush|1925|95|Comedy|Gold_rush_poster.jpg"
  "The Hitch-Hiker|1953|71|Crime|The_Hitch-Hiker_(1953_poster).jpeg"
  "The Kid|1921|68|Comedy|The_Kid_(1921)_poster.jpg"
)
echo "gif: downloading posters and the trailer into $got"
fetch https://download.blender.org/durian/trailer/sintel_trailer-1080p.mp4 sintel.mp4
for f in "${films[@]}"; do
  IFS='|' read -r _ _ _ _ poster <<< "$f"
  fetch "https://commons.wikimedia.org/wiki/Special:FilePath/$poster?width=500" "$poster"
done

echo "gif: building the library"
ff() { ffmpeg -nostdin -loglevel error -y "$@"; }
film() { # one line of films
  local title year mins genre poster name at extra size
  IFS='|' read -r title year mins genre poster <<< "$1"
  name="$title ($year)"
  at="$dir/media/Movies/$name"
  mkdir -p "$at"
  ff -i "$got/$poster" -frames:v 1 -q:v 3 "$at/poster.jpg"
  extra=""
  if [ "$title" = Sintel ]; then
    extra="<plot>A girl named Sintel searches the world for Scales, the baby dragon she nursed back to health and lost.</plot>
  <director>Colin Levy</director><studio>Blender Foundation</studio>
  <actor><name>Halina Reijn</name><role>Sintel</role></actor><actor><name>Thom Hoffman</name><role>Shaman</role></actor>"
    ff -ss 27.7 -i "$got/sintel.mp4" -frames:v 1 -vf "crop=iw:ih*0.75" -q:v 2 "$at/fanart.jpg"
    for size in 1080 2160; do
      ff -ss 25 -t 9 -i "$got/sintel.mp4" -vf "scale=-2:$size" -c:v libx264 -preset veryfast -crf 26 -pix_fmt yuv420p -c:a aac "$dir/loop.mp4"
      ff -stream_loop -1 -i "$dir/loop.mp4" -t $((mins * 60)) -c copy -movflags +faststart "$at/$name - ${size}p.mp4"
    done
  else
    ff -f lavfi -i "color=c=black:s=1920x1080:r=1/10:d=$((mins * 60))" -f lavfi -i "anullsrc=r=48000:cl=stereo" -t $((mins * 60)) \
      -c:v libx264 -preset ultrafast -tune stillimage -pix_fmt yuv420p -c:a aac -b:a 16k "$at/$name.mp4"
  fi
  printf '<movie><title>%s</title><year>%s</year><genre>%s</genre>%s</movie>\n' "$title" "$year" "$genre" "$extra" > "$at/movie.nfo"
}
# The server build and the films do not depend on each other; four at a time.
(cd "$repo/server" && go build -o "$dir/vcrx" ./cmd/vcrx) &
jobs=("$!")
for f in "${films[@]}"; do
  film "$f" &
  jobs+=("$!")
  if [ "${#jobs[@]}" -ge 4 ]; then
    wait "${jobs[0]}"
    jobs=("${jobs[@]:1}")
  fi
done
for j in "${jobs[@]}"; do wait "$j"; done

cat > "$dir/config/vcrx.yaml" << 'YAML'
server_name: VCRX
allowed_hosts: [vcrx.example.com]
libraries:
  - name: Movies
    kind: movie
    path: Movies
    overlays:
      - { type: resolution, position: bottom_right }
YAML
sed -i.bak "s|path: Movies|path: $dir/media/Movies|" "$dir/config/vcrx.yaml"
export VCRX_CONFIG_DIR="$dir/config" VCRX_CACHE_DIR="$dir/cache" VCRX_MEDIA_ROOTS="$dir/media" VCRX_MDNS=false \
  VCRX_BIND=127.0.0.1 VCRX_PORT="$port" VCRX_WEB_DIR="$repo/server/web/static"
VCRX_DEMO_PASSWORD="$(python3 -c 'import secrets; print(secrets.token_urlsafe(18))')"
export VCRX_DEMO_PASSWORD
"$dir/vcrx" > "$dir/server.log" 2>&1 &
pid=$!
for _ in $(seq 1 100); do curl -fsS "http://127.0.0.1:$port/healthz" > /dev/null 2>&1 && break; sleep 0.2; done
"$dir/vcrx" user add -username admin -admin <<< "$VCRX_DEMO_PASSWORD" || { tail -n 30 "$dir/server.log" >&2; exit 1; }
"$dir/vcrx" library scan -name Movies

echo "gif: recording"
node "$repo/scripts/screenshots/capture.mjs" "http://127.0.0.1:$port" --tour "$dir/frames"
# One palette per GIF, and only the part of each frame that changed.
ff -f concat -safe 0 -i "$dir/frames/frames.txt" -filter_complex \
  "fps=10,scale=800:-1:flags=lanczos,split[a][b];[a]palettegen=max_colors=128:stats_mode=full[p];[b][p]paletteuse=dither=bayer:bayer_scale=5:diff_mode=rectangle" \
  -map_metadata -1 "$out"
if [ -n "${VCRX_GIF_KEEP:-}" ]; then cp -R "$dir/frames" "$VCRX_GIF_KEEP"; fi
echo "gif: $out ($(($(wc -c < "$out") / 1024)) KB)"
