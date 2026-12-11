#!/usr/bin/env bash
# Exercise a running VCRX server the way the TV app does: check it is ready (every
# library root and the database ok), sign in, browse, start playback of a movie,
# read the stream with Range requests, report progress and stop, then confirm the
# next session resumes from the saved position. Then a TV episode, a music track
# and an audiobook read, IPTV lists channels and DLNA runs where they are on, and
# the browser side: the web app and its host check, a sidecar subtitle as WebVTT,
# a converted stream for a file whose audio a browser cannot decode, collections,
# filters and (as an admin on the LAN) Activity.
#
#   VCRX_URL=http://192.168.1.20:3750 VCRX_USER=pete VCRX_PASSWORD=... scripts/smoke-api.sh
#
# Needs curl and jq. Leaves one finished playback session in the activity log and
# a resume point on the movie it picked; pass VCRX_KEEP_POSITION=0 to clear it.
# VCRX_REQUIRE_ADMIN=1 fails the run when the admin steps cannot run (the user is
# not an admin, or the server does not see this client as on the LAN) instead of
# skipping them; deploy.sh sets it, since it signs in as its admin from the host.
set -euo pipefail

url="${VCRX_URL:?set VCRX_URL, e.g. http://192.168.1.20:3750}"
user="${VCRX_USER:?set VCRX_USER}"
pass="${VCRX_PASSWORD:?set VCRX_PASSWORD}"
keep="${VCRX_KEEP_POSITION:-1}"

fail() { echo "FAIL: $*" >&2; exit 1; }
admin_skipped() {
  [ "${VCRX_REQUIRE_ADMIN:-0}" = 1 ] && fail "admin steps refused: not an admin, or the server does not see this client as on the LAN (a trusted_proxies entry covering this address?)"
  echo "skipped (not an admin, or not on the LAN)"
}
tmp_headers=$(mktemp)
trap 'rm -f "$tmp_headers"' EXIT
step() { printf '%-34s' "$1"; }

step "server identity"
product=$(curl -fsS "$url/api/v1/server" | jq -r .product)
[ "$product" = "vcrx-media-server" ] || fail "not a VCRX server: $product"
echo "ok"

step "readiness"
# /readyz is 503 when a library root or the database is not ok; a deploy
# that serves while a library is unreachable has not passed.
# Asked 15 times, 2 s apart (about a minute with the server's own 3 s limit):
# right after a restart a slow share can time a check out.
for _ in $(seq 1 15); do
  ready=$(curl -sS -w '\n%{http_code}' "$url/readyz") || ready=$'{}\n000'
  ready_code=${ready##*$'\n'}
  ready_body=${ready%$'\n'*}
  [ "$ready_code" = 200 ] && break
  sleep 2
done
echo "$ready_body" | jq -c . 2> /dev/null || echo "$ready_body"
[ "$ready_code" = 200 ] && [ "$(echo "$ready_body" | jq -r .status)" = ok ] ||
  fail "readiness answered $ready_code for about a minute: a library root or the database is not ok"

step "login"
token=$(jq -n --arg u "$user" --arg p "$pass" \
  '{username:$u, password:$p, device:{id:"smoke-test", name:"smoke-api.sh", platform:"script", client:"smoke", client_version:"1"}}' |
  curl -fsS -H 'Content-Type: application/json' -d @- "$url/api/v1/auth/login" | jq -r .token)
[ -n "$token" ] && [ "$token" != "null" ] || fail "no token"
echo "ok"
auth=(-H "Authorization: Bearer $token")
api() { curl -fsS "${auth[@]}" "$@"; }
# read_start PATH: the first 64 KiB of a stream (or all of a smaller file)
# must come back as a 206 with bytes in it.
read_start() {
  local got
  got=$(curl -sS -o /dev/null -w '%{http_code} %{size_download}' "${auth[@]}" -r 0-65535 "$url$1")
  [ "${got% *}" = 206 ] && [ "${got#* }" -gt 0 ] || fail "range read of $1 answered $got"
}
# listen KIND ID: opens a listen to a track or an audiobook file, reads the
# start of the file when the server hands over the file itself, and stops the
# listen, as an app does, so nothing is left counting as playing. A file these
# capabilities do not cover gets a converted stream, which has no ranges and
# runs ffmpeg; that one is opened and stopped, not read. Sets listened to
# "read" or "opened".
audio_caps='{"containers":["flac","mp3","m4a","mp4","m4b","ogg","oga","opus","wav","aiff","webm"],
  "audio_codecs":[{"codec":"flac"},{"codec":"mp3"},{"codec":"aac"},{"codec":"alac"},{"codec":"opus"},{"codec":"vorbis"}]}'
listen() {
  local out
  out=$(api -H 'Content-Type: application/json' -d "{\"capabilities\":$audio_caps}" "$url/api/v1/$1/$2/sessions") ||
    fail "could not open a listen to $1 $2"
  listened="opened"
  if [ "$(echo "$out" | jq -r .stream.protocol)" = progressive ]; then
    read_start "$(echo "$out" | jq -r .stream.url)"
    listened="read"
  fi
  api -H 'Content-Type: application/json' -d '{"type":"stop","position_ms":0}' \
    "$url/api/v1/playback/sessions/$(echo "$out" | jq -r .session_id)/events" > /dev/null
}

step "libraries"
libs=$(api "$url/api/v1/libraries")
echo "$libs" | jq -c '[.libraries[] | {name, kind, item_count}]'
movie_lib=$(echo "$libs" | jq -r '[.libraries[] | select(.kind == "movie")][0].id // empty')
[ -n "$movie_lib" ] || fail "no movie library"

step "home rows"
api "$url/api/v1/home" | jq -c '[.rows[] | {id, n: (.items | length)}]'

step "pick a direct-play movie"
caps='{"containers":["mkv","mp4","webm","ts"],
  "video_codecs":[{"codec":"h264","profiles":["baseline","main","high","constrained baseline"],"max_bit_depth":8,"max_width":3840,"max_height":2160},
                  {"codec":"hevc","profiles":["main","main 10"],"max_bit_depth":10,"max_width":3840,"max_height":2160}],
  "audio_codecs":[{"codec":"aac"},{"codec":"ac3"},{"codec":"eac3"},{"codec":"dts"},{"codec":"truehd"},{"codec":"mp3"},{"codec":"flac"},{"codec":"opus"}],
  "hdr_types":["hdr10","hlg"]}'
session=""
for id in $(api "$url/api/v1/libraries/$movie_lib/items?sort=added&limit=40" | jq -r '.items[].id'); do
  body=$(jq -n --argjson id "$id" --argjson caps "$caps" '{item_id:$id, start_position_ms:0, capabilities:$caps}')
  if resp=$(api -H 'Content-Type: application/json' -d "$body" "$url/api/v1/playback/sessions" 2>/dev/null); then
    session="$resp"
    break
  fi
done
[ -n "$session" ] || fail "none of the 40 newest movies direct plays with these capabilities"
item=$(echo "$session" | jq -r .item_id)
sid=$(echo "$session" | jq -r .session_id)
stream=$(echo "$session" | jq -r .stream.url)
size=$(echo "$session" | jq -r .version.size)
echo "item $item: $(echo "$session" | jq -r '.version.file_name')"
echo "  decision: $(echo "$session" | jq -r '.decision + ": " + .reason')"

step "stream HEAD"
len=$(curl -fsSI "${auth[@]}" "$url$stream" | tr -d '\r' | awk -F': ' 'tolower($1)=="content-length"{print $2}')
[ "$len" = "$size" ] || fail "Content-Length $len, version size $size"
echo "ok ($len bytes)"

step "range: first MiB"
want=$((size < 1048576 ? size : 1048576))
got=$(api -r "0-$((want - 1))" "$url$stream" | wc -c | tr -d ' ')
[ "$got" = "$want" ] || fail "got $got bytes, want $want"
echo "ok"

step "range: seek to the middle"
mid=$((size / 2))
code=$(curl -sS -o /dev/null -w '%{http_code} %{size_download}' "${auth[@]}" -r "$mid-$((mid + 65535))" "$url$stream")
[ "$code" = "206 65536" ] || fail "got $code"
echo "ok ($code)"

ev() {
  local body
  body=$(jq -n --arg t "$1" --argjson p "$2" '{type:$t, position_ms:$p}')
  api -H 'Content-Type: application/json' -d "$body" "$url/api/v1/playback/sessions/$sid/events" >/dev/null
}
# Positions are fractions of the file's length, so a short file is not
# "finished" (past 90%) by a seek meant for a feature film.
dur=$(echo "$session" | jq -r '.version.duration_ms // 6000000')
early=$((dur / 50)) seek_to=$((dur * 2 / 5)) stop_at=$((dur * 21 / 50))
step "events: start, progress, seek, stop"
ev start 0
ev progress "$early"
body=$(jq -n --argjson p "$seek_to" --argjson f "$early" '{type:"seek", position_ms:$p, from_position_ms:$f}')
api -H 'Content-Type: application/json' -d "$body" "$url/api/v1/playback/sessions/$sid/events" >/dev/null
ev progress "$seek_to"
ev stop "$stop_at"
echo "ok"

# A resume point needs 10 s played (playback.MinResumeMs); a clip shorter than
# 30 s (the dev server's samples) cannot show one, so those two steps say so.
if [ "$stop_at" -lt 10000 ]; then
  step "resume position"
  echo "skipped (the movie is too short to resume: $dur ms)"
  step "continue watching"
  echo "skipped (as above)"
else
  step "resume position"
  body=$(jq -n --argjson id "$item" --argjson caps "$caps" '{item_id:$id, capabilities:$caps}')
  second=$(api -H 'Content-Type: application/json' -d "$body" "$url/api/v1/playback/sessions")
  resume=$(echo "$second" | jq -r .resume_position_ms)
  [ "$resume" = "$stop_at" ] || fail "resume_position_ms $resume, want $stop_at"
  sid=$(echo "$second" | jq -r .session_id)
  ev stop "$resume"
  echo "ok ($stop_at ms)"

  step "continue watching"
  api "$url/api/v1/home" | jq -e --argjson id "$item" '.rows[] | select(.id == "continue_watching") | .items[] | select(.id == $id)' >/dev/null ||
    fail "item $item not in Continue Watching"
  echo "ok"
fi

if [ "$keep" = "0" ]; then
  api -X PUT -H 'Content-Type: application/json' -d '{"played":false}' "$url/api/v1/items/$item/watched"
fi

step "activity log"
if hist=$(api "$url/api/v1/admin/activity/sessions?limit=2" 2>/dev/null); then
  echo "$hist" | jq -c '[.sessions[] | {decision, state, device_name, last_position_ms}]'
else
  admin_skipped
fi

# The other kinds of media, read-only. Each is skipped where the server has
# none; podcasts and the Live Music Archive are not checked, since that would
# make a deploy call Apple and archive.org.
step "a TV episode streams"
show_lib=$(echo "$libs" | jq -r '[.libraries[] | select(.kind == "show")][0].id // empty')
if [ -z "$show_lib" ]; then
  echo "skipped (no TV library)"
else
  ep_session=""
  for show in $(api "$url/api/v1/libraries/$show_lib/items?sort=added&limit=10" | jq -r '.items[].id'); do
    season=$(api "$url/api/v1/items/$show/children" | jq -r '.items[0].id // empty')
    [ -n "$season" ] || continue
    episode=$(api "$url/api/v1/items/$season/children" | jq -r '.items[0].id // empty')
    [ -n "$episode" ] || continue
    body=$(jq -n --argjson id "$episode" --argjson caps "$caps" '{item_id:$id, start_position_ms:0, capabilities:$caps}')
    if ep_session=$(api -H 'Content-Type: application/json' -d "$body" "$url/api/v1/playback/sessions" 2>/dev/null); then
      break
    fi
    ep_session=""
  done
  [ -n "$ep_session" ] || fail "no episode of the 10 newest shows direct plays with these capabilities"
  read_start "$(echo "$ep_session" | jq -r .stream.url)"
  api -H 'Content-Type: application/json' -d '{"type":"stop","position_ms":0}' \
    "$url/api/v1/playback/sessions/$(echo "$ep_session" | jq -r .session_id)/events" > /dev/null
  echo "ok (item $(echo "$ep_session" | jq -r .item_id))"
fi

step "a music track reads"
music_lib=$(echo "$libs" | jq -r '[.libraries[] | select(.kind == "music")][0].id // empty')
album=""
[ -z "$music_lib" ] || album=$(api "$url/api/v1/music/libraries/$music_lib/albums?limit=1" | jq -r '.albums[0].id // empty')
if [ -z "$album" ]; then
  echo "skipped (no music)"
else
  track=$(api "$url/api/v1/music/albums/$album" | jq -r '.tracks[0].id // empty')
  [ -n "$track" ] || fail "album $album lists no track"
  listen music/tracks "$track"
  echo "ok (track $track, $listened)"
fi

step "an audiobook reads"
book_lib=$(echo "$libs" | jq -r '[.libraries[] | select(.kind == "audiobook")][0].id // empty')
book=""
[ -z "$book_lib" ] || book=$(api "$url/api/v1/audiobooks/libraries/$book_lib/books?limit=1" | jq -r '.books[0].id // empty')
if [ -z "$book" ]; then
  echo "skipped (no audiobooks)"
else
  part=$(api "$url/api/v1/audiobooks/books/$book" | jq -r '.files[0].id // empty')
  [ -n "$part" ] || fail "book $book lists no file"
  listen audiobooks/files "$part"
  echo "ok (book $book, $listened)"
fi

step "IPTV channels"
# Sources come from the admin list: /me says IPTV is on only when channels
# are listed, so it cannot tell "no IPTV" from "every channel gone".
if sources=$(api "$url/api/v1/admin/live/sources" 2> /dev/null); then
  ns=$(echo "$sources" | jq '[.sources[] | select(.retired | not)] | length')
  if [ "$ns" = 0 ]; then
    echo "skipped (no IPTV source)"
  else
    n=$(api "$url/api/v1/live/channels" | jq '.channels | length')
    [ "$n" -gt 0 ] || fail "$ns IPTV source(s) but no channel listed: $(echo "$sources" | jq -c '[.sources[] | {name, last_error}]')"
    echo "ok ($n channels from $ns sources)"
  fi
else
  admin_skipped
fi

step "DLNA"
dlna_code=$(curl -sS -o /dev/null -w '%{http_code}' "${auth[@]}" "$url/api/v1/admin/dlna")
if [ "$dlna_code" = 404 ]; then
  echo "skipped (not in this version)"
elif dlna=$(api "$url/api/v1/admin/dlna" 2>/dev/null); then
  if [ "$(echo "$dlna" | jq -r .enabled)" = true ]; then
    [ "$(echo "$dlna" | jq -r .running)" = true ] || fail "DLNA is on in Settings but not running: $(echo "$dlna" | jq -c .)"
    echo "ok (running on port $(echo "$dlna" | jq -r .port))"
  else
    echo "off"
  fi
else
  admin_skipped
fi

step "web app"
page=$(curl -fsS -D "$tmp_headers" "$url/")
grep -q 'js/app.js' <<< "$page" || fail "/ is not the web app"
grep -qi '^content-security-policy:' "$tmp_headers" || fail "no Content-Security-Policy on /"
echo "ok"

step "host check (DNS rebinding)"
code=$(curl -s -o /dev/null -w '%{http_code}' -H 'Host: rebind.example' "$url/api/v1/server")
[ "$code" = "421" ] || fail "a foreign Host got $code, want 421"
echo "ok (421)"

step "sidecar subtitle as WebVTT"
vtt_url=$(echo "$session" | jq -r '[.webvtt_subtitles[]? | select(.embedded | not)][0].url // empty')
if [ -n "$vtt_url" ]; then
  head=$(api "$url$vtt_url" | head -c 6)
  [ "$head" = "WEBVTT" ] || fail "subtitle did not convert: $head"
  echo "ok"
else
  # Embedded tracks are skipped on purpose: reading one out of a large file is a full pass over the NAS.
  echo "skipped (this movie has no sidecar subtitle)"
fi

step "converted stream for a browser"
browser='{"containers":["mp4","webm"],"video_codecs":[{"codec":"h264"},{"codec":"hevc","max_bit_depth":10}],
  "audio_codecs":[{"codec":"aac","max_channels":8},{"codec":"opus"}],"fmp4_stream":true,"default_audio_only":true}'
conv=""
for id in $(api "$url/api/v1/libraries/$movie_lib/items?sort=added&limit=40" | jq -r '.items[].id'); do
  body=$(jq -n --argjson id "$id" --argjson caps "$browser" '{item_id:$id, start_position_ms:0, capabilities:$caps}')
  if resp=$(api -H 'Content-Type: application/json' -d "$body" "$url/api/v1/playback/sessions" 2>/dev/null) &&
    [ "$(echo "$resp" | jq -r .stream.protocol)" = "fmp4" ]; then
    conv="$resp"
    break
  fi
  # A direct-play session that is not used still needs closing.
  if [ -n "${resp:-}" ]; then
    csid=$(echo "$resp" | jq -r '.session_id // empty')
    [ -z "$csid" ] || api -H 'Content-Type: application/json' -d '{"type":"stop","position_ms":0}' "$url/api/v1/playback/sessions/$csid/events" >/dev/null || true
  fi
done
if [ -n "$conv" ]; then
  csid=$(echo "$conv" | jq -r .session_id)
  seek=$(api "$url$(echo "$conv" | jq -r .stream.seek_url)?position_ms=60000")
  start=$(echo "$seek" | jq -r .start_ms)
  [ "$start" -le 60000 ] && [ "$start" -gt 0 ] || fail "keyframe for 60 s at $start ms"
  # The stream is fragmented MP4: the first box is ftyp. Reading a little and
  # hanging up also proves the server stops ffmpeg when the client leaves.
  box=$(api "$url$(echo "$seek" | jq -r .url)" 2> /dev/null | head -c 8 | tail -c 4 || true)
  [ "$box" = "ftyp" ] || fail "converted stream does not start with an MP4 ftyp box ($box)"
  api -H 'Content-Type: application/json' -d '{"type":"stop","position_ms":0}' "$url/api/v1/playback/sessions/$csid/events" >/dev/null
  echo "ok ($(echo "$conv" | jq -r .decision), starts at ${start} ms)"
else
  echo "skipped (every one of the 40 newest movies plays directly in a browser)"
fi

step "collections and filters"
cols=$(api "$url/api/v1/libraries/$movie_lib/collections" | jq '.collections | length')
genres=$(api "$url/api/v1/libraries/$movie_lib/filters" | jq '.genres | length')
echo "ok ($cols collections, $genres genres)"

step "activity: now, stats, users"
if now=$(api "$url/api/v1/admin/activity/now" 2>/dev/null); then
  plays=$(api "$url/api/v1/admin/activity/stats?days=7" | jq .plays)
  users=$(api "$url/api/v1/admin/activity/users" | jq '.users | length')
  echo "ok ($(echo "$now" | jq .stream_count) playing, $plays plays this week, $users users)"
else
  admin_skipped
fi

api -X POST "$url/api/v1/auth/logout" >/dev/null
echo "PASS"
