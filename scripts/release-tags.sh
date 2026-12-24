#!/usr/bin/env bash
# Prints the image tags that release <tag> may move, one a line: "X.Y" when no
# higher release is tagged in that minor line, "latest" when none is tagged at
# all. The repository's tags come on standard input, one a line, as names or
# refs. A release run that is run again, or that finishes after a newer one,
# never moves a tag backwards. A pre-release moves nothing.
# Usage: release-tags.sh vX.Y.Z < tags
set -euo pipefail

tag="${1:?usage: release-tags.sh vX.Y.Z < tags}"
version="${tag#v}"
all=$(sed 's|^refs/tags/||')
releases=$(grep -E '^v[0-9]+\.[0-9]+\.[0-9]+$' <<< "$all" | sed 's/^v//' | sort -t. -k1,1n -k2,2n -k3,3n || true)

if ! [[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]; then
  echo "release-tags: $tag is not a plain release, so no tag moves" >&2
  exit 0
fi
# A list without this release is a list that was not read.
grep -qxF "$version" <<< "$releases" || { echo "release-tags: $tag is not among the repository's tags" >&2; exit 1; }

line="${version%.*}"
highest=$(tail -n 1 <<< "$releases")
in_line=$(grep -E "^${line//./\\.}\." <<< "$releases" | tail -n 1)
if [ "$in_line" = "$version" ]; then
  echo "$line"
else
  echo "release-tags: $line stays: v$in_line is higher than $tag" >&2
fi
if [ "$highest" = "$version" ]; then
  echo latest
else
  echo "release-tags: latest stays: v$highest is higher than $tag. If v$highest was never published and never will be, delete that tag and run this job again." >&2
fi
