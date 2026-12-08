#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# Shell inside the container (like adb shell): sh ashell.sh [command...]
# Sets the basic Android environment: without ANDROID_ROOT / ANDROID_DATA app_process cannot start and
# pm, am, settings etc. just abort (libjavacore fails to initialize ICU) -- once misdiagnosed as "pm / am are broken".
W=/tmp/veradroid
P=$(cat $W/pid 2>/dev/null)
[ -n "$P" ] && kill -0 $P 2>/dev/null || { echo "VeraDroid container is not running"; exit 1; }
# Same as vd_art_stack in lib/common.sh: old images with the boot image at 0x70000000 need the bottom-up layout (ulimit -s unlimited);
# images from 0.8.7 on (ro.vd.artbase) use the default top-down layout
case "$(uname -r)" in 3.*|4.1.*)
    if grep -q '^ro.vd.artbase=' /proc/$P/root/system/build.prop 2>/dev/null; then ulimit -s 8192 2>/dev/null; else ulimit -s unlimited 2>/dev/null; fi ;;
esac
E='export PATH=/system/bin:/system/xbin ANDROID_ROOT=/system ANDROID_DATA=/data ANDROID_STORAGE=/storage EXTERNAL_STORAGE=/sdcard LD_PRELOAD=/system/lib/libvdshim.so:/system/lib/libkobo_madvise.so; '
if [ $# -gt 0 ]; then C="$E$*"; else C="${E}exec /system/bin/sh"; fi
if [ "$(cat $W/mode 2>/dev/null)" = chroot ]; then exec chroot /proc/$P/root /system/bin/sh -c "$C"; fi   # 3.0 kernel: no /proc/PID/ns
exec nsenter -t $P -m -u -i -n -p -r -w /system/bin/sh -c "$C"
