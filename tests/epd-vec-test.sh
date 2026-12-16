#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# Byte-exact regression test for the NEON paths in display/legacy/epd.c (180 rotation,
# COLORBOOST). Native, no panel, no FBInk: tests/epd-vec/fbink.h is a stand-in with only
# the symbols epd.c uses. Needs an ARM host with NEON (A53 device or Apple silicon).
set -eu
case "$(uname -m)" in
    arm64|aarch64|armv7l|armv8l) ;;
    *) echo "SKIP epd-vec-test: needs an ARM host with NEON"; exit 0 ;;
esac
command -v cc >/dev/null 2>&1 || { echo "SKIP epd-vec-test: no cc"; exit 0; }
R=$(cd "$(dirname "$0")/.." && pwd)
T=$(mktemp -d)
trap 'rm -rf "$T"' EXIT
EXTRA=
case "$(uname -m)" in armv7l|armv8l) EXTRA="-mfpu=neon" ;; esac
cc -O2 -pthread $EXTRA -I"$R/tests/epd-vec" -I"$R/display" -DFBINK_FOR_KOBO \
    -o "$T/epd-vec" "$R/tests/epd-vec/main.c" -lm
"$T/epd-vec"
