#!/usr/bin/env bash
# Runs test/tests.brs over the app's rules. The simulator's exit code says nothing about them, so the last line is read.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."
out="$(node node_modules/brs-node/bin/brs.cli.js app/source/lib/{text,caps,vtt,play}.brs test/tests.brs 2>&1)" || { echo "$out"; exit 1; }
home="$(node node_modules/brs-node/bin/brs.cli.js app/source/lib/text.brs app/components/screens/HomeScreen.brs test/home.brs 2>&1)" || { echo "$home"; exit 1; }
echo "$home"
grep -Eq '^home: [1-9][0-9]* right, 0 wrong$' <<< "${home//$'\r'/}"
echo "$out"
grep -Eq '^tests: [1-9][0-9]* right, 0 wrong$' <<< "${out//$'\r'/}"
