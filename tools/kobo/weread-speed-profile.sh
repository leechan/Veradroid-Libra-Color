#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# Refresh com.tencent.weread.eink AOT compilation.
# 512 MB RAM devices: ART speed-profile with the recorded hot-method profile
# (/data/misc/profiles/cur/0/com.tencent.weread.eink/primary.prof), shrinking
# base.odex to save page cache.
# 1 GB devices (>= 850 MB MemTotal): full ART speed compilation. speed-profile
# left bookshelf/open-book paths in the interpreter + runtime JIT (observed on
# Libra Colour: 17% interpreter samples, 7% JIT) and made loading much slower,
# while the 161 MB odex only costs reclaimable page cache.
# Zero modification to base.apk.
set -eu

VD=${VD:-$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)}
SYS=$VD/sys
PKG=com.tencent.weread.eink
PROF=$SYS/data/misc/profiles/cur/0/$PKG/primary.prof
REF_PROF=$SYS/data/misc/profiles/ref/$PKG/primary.prof

# Flush any live in-memory ART JIT hot-method profile via SIGUSR1 before checking $PROF
for wpid in $(ps | grep "com\.tencent\.weread\.eink" | grep -v grep | awk '{print $1}'); do
    kill -USR1 "$wpid" 2>/dev/null || true
done
sleep 1

[ -s "$PROF" ] || { echo "weread-speed-profile: no non-empty profile at $PROF" >&2; exit 2; }
mkdir -p "$(dirname "$REF_PROF")" 2>/dev/null || true
cp -f "$PROF" "$REF_PROF" 2>/dev/null || true
chmod 644 "$PROF" "$REF_PROF" 2>/dev/null || true

ODEX=
for o in "$SYS"/data/app/"$PKG"-*/oat/arm/base.odex; do
    [ -f "$o" ] && { ODEX=$o; break; }
done
[ -n "$ODEX" ] || { echo "weread-speed-profile: base.odex not found" >&2; exit 3; }

echo "Profile: $(ls -lh "$PROF" | awk '{print $5, $NF}')"
echo "Before:  $(ls -lh "$ODEX" | awk '{print $5}') filter=$(dd if="$ODEX" bs=4096 count=4 2>/dev/null | tr '\0' '\n' | sed -n '/^compiler-filter$/{n;p;q;}')"

# Stop WeRead before recompiling so it never maps a half-written odex
sh "$VD/boot/ashell.sh" "am force-stop $PKG" >/dev/null 2>&1 || true
sleep 1

MT=$(awk '/^MemTotal:/{print $2}' /proc/meminfo 2>/dev/null || echo 0)
case "$MT" in ''|*[!0-9]*) MT=0 ;; esac
if [ "$MT" -ge 850000 ]; then FILTER=speed; else FILTER=speed-profile; fi
# Full speed on 1 GB; speed-profile on 512 MB. Single-threaded dex2oat on low memory.
if [ "$FILTER" = speed-profile ] || [ "$MT" -lt 850000 ]; then THR=1; else THR=; fi
if [ -n "$THR" ]; then sh "$VD/boot/ashell.sh" "setprop dalvik.vm.dex2oat-threads 1; setprop dalvik.vm.dex2oat-flags --no-watch-dog; cmd package compile -m $FILTER -f $PKG"; else sh "$VD/boot/ashell.sh" "setprop dalvik.vm.dex2oat-flags --no-watch-dog; cmd package compile -m $FILTER -f $PKG"; fi

echo "After:   $(ls -lh "$ODEX" | awk '{print $5}') filter=$(dd if="$ODEX" bs=4096 count=4 2>/dev/null | tr '\0' '\n' | sed -n '/^compiler-filter$/{n;p;q;}') (requested $FILTER)"
