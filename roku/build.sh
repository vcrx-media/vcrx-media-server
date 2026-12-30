#!/usr/bin/env bash
# Packs the Roku app: roku/build/vcrx-roku.zip, the file a Roku in developer mode takes.
# Needs only bash, python3 and git. The fonts are the TV app's own files, so there is one copy.
#
#   ./roku/build.sh            version from app/manifest
#   ./roku/build.sh 0.5.2 510  that version, and that build number
set -euo pipefail
here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
fonts="$here/../tv/app/src/main/res/font"
app="$here/build/app"
rm -rf "$here/build"
mkdir -p "$app/fonts"
cp -R "$here/app/." "$app/"
cp "$fonts/inter_regular.ttf" "$fonts/inter_medium.ttf" "$fonts/rajdhani_bold.ttf" "$app/fonts/"
if [ $# -gt 0 ]; then
  [[ "$1" =~ ^([0-9]+)\.([0-9]+)\.([0-9]+)$ ]] || { echo "build: the version is three numbers, like 0.5.2" >&2; exit 1; }
  # Roku's versions are major.minor.build; ours has a patch too, so the build holds both.
  build=$((BASH_REMATCH[3] * 10000 + ${2:-0}))
  sed -e "s/^major_version=.*/major_version=${BASH_REMATCH[1]}/" -e "s/^minor_version=.*/minor_version=${BASH_REMATCH[2]}/" \
    -e "s/^build_version=.*/build_version=$build/" "$here/app/manifest" > "$app/manifest"
fi
# The same files give the same zip: names in order, one date.
python3 -I - "$app" "$here/build/vcrx-roku.zip" << 'PY'
import os, sys, zipfile
root, out = sys.argv[1:]
names = sorted(os.path.relpath(os.path.join(d, f), root) for d, _, fs in os.walk(root) for f in fs if f != ".DS_Store")
with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as z:
    for name in names:
        info = zipfile.ZipInfo(name.replace(os.sep, "/"), (2026, 1, 1, 0, 0, 0))
        info.compress_type = zipfile.ZIP_DEFLATED
        info.external_attr = 0o644 << 16
        with open(os.path.join(root, name), "rb") as f:
            z.writestr(info, f.read())
print(f"build: {out} ({len(names)} files, {os.path.getsize(out)} bytes)")
PY
