# SPDX-License-Identifier: GPL-3.0-or-later
# App precompilation: newly installed apps get very little compilation (interpret-only / verify), so cold start is more than twice as slow
# (WeRead on PW6 measured 10.6 s -> 4.5 s after speed compile). After install, in the background, at low priority, one at a time, run
#   cmd package compile -m speed -f <pkg>
# to compile it. Triggers: host install command, after_boot APK installs, apps installed / updated inside Android (watchdog sees packages.list change),
# and the command `compile all|<pkg>`. Not while battery is low (< 20 % and not charging), memory is tight, or Android is frozen; resumes when conditions improve.
#
# Progress goes to $X/ctl/compile.status (KEY=value, one per line; the launcher reads it to show "Optimising WeRead (2/5)", looking up the name by package):
#   state=idle|running|waiting|paused   pkg=<package being compiled>   index=<position>   total=<count in this batch>
#   reason=battery|memory|frozen|off|foreground|busy (when waiting / paused); for foreground / busy, reason is human-readable text (old launchers display it as is), machines read code=   last=<pkg> ok|fail <seconds>
#   msg=<one sentence for the user> (shown directly if present; old launchers don't know foreground / busy, new launchers prefer it)
# Setting APP_COMPILE=auto|speed|off (settings.sh): auto = speed on 957 MB models; for 512 MB models see compile_mode.
#
# When to compile (0.89 user diag: after a system update WeRead's odex was invalidated and the host recompiled WeRead itself for 357 s while the user was reading -- dex2oat 173 MB
# + WeRead 221 MB, MemAvailable dropped into zram paging, system_server lowmem, WeRead's :seg service ANR, WindowManager lock waited 8.9 s):
# - The foreground app ($X/fg, written by VeraHome's HostService on task stack changes) isn't compiled: skip it and compile others first; compile it once it leaves the foreground.
#   If it comes to the foreground mid-compile: stop dex2oat immediately (same as yielding to an install) and requeue.
# - User active (touched the screen within COMPILE_IDLE_S seconds: action.sh's poke touches $W/lastinput at most every 20 s): dex2oat single-threaded,
#   don't start with less than COMPILE_ACTIVE_MB available (400 on 1 GB models, 200 on 512 MB); if it drops below COMPILE_ACTIVE_ABORT_MB
#   (200 / 100) while compiling, stop and requeue, then wait until the user is idle to start again.
# - Charging + idle: dex2oat uses the system default thread count (fastest); otherwise always single-threaded.
# - In screensaver Android is frozen and can't compile (sleep.sh freezes the whole container); we don't thaw or delay the screensaver for compiling; continue after wake.
# The filter is still speed (not speed-profile): 7.1's speed-profile only compiles hot methods recorded by the JIT; the odex is small and quick to build, but an app just started after an update
# has no profile yet, so the result is nearly interpret-only; for reading apps, page turns / opening books measured better with speed.
# The cost (long compile, lots of memory) is handled by the scheduling above, not by skimping on the filter.
#
# Whether already compiled: read the odex OAT header directly on the host (compiler-filter in the key-value area); no JVM for one lookup, and readable while frozen.
CQ=$W/compile.queue
CST=$X/ctl/compile.status
CLOG=$SYS/data/.vd-compile.log     # result log (package filter seconds result), also used to avoid retrying the same install after repeated failures

# Compiler filter used by the odex of the current install (/data/app/<pkg>-N); empty if there is no odex
odex_filter() { # pkg
    for d in $SYS/data/app/$(app_dir "$1"); do
        [ -d "$d" ] || continue
        for o in "$d"/oat/arm/base.odex "$d"/oat/arm64/base.odex; do
            [ -f "$o" ] || continue
            # The OAT header is at the start of the ELF oatdata section (0x1000 on the 7.1 image, measured); the key-value area is \0-separated string pairs
            dd if="$o" bs=4096 count=4 2>/dev/null | tr '\0' '\n' 2>/dev/null | sed -n '/^compiler-filter$/{n;p;q;}'
            return 0
        done
    done
}
# Code directory of the current install (N in /data/app/<pkg>-N), to tell "this install failed to compile before" from "already updated to a new version"
# With two directories, use codePath from packages.xml so we don't compile against or protect the odex of a leftover old directory
app_dir() {
    ad_n=0; ad_f=
    for d in $SYS/data/app/"$1"-*; do [ -d "$d" ] && { ad_n=$((ad_n + 1)); [ -n "$ad_f" ] || ad_f=${d##*/}; }; done
    [ -n "$ad_f" ] || return 1
    if [ "$ad_n" -gt 1 ]; then
        ad_c=$(sed -n "s#.*<package name=\"$1\" codePath=\"/data/app/\([^\"/]*\)\".*#\1#p" $SYS/data/system/packages.xml 2>/dev/null | head -n 1)
        [ -n "$ad_c" ] && [ -d "$SYS/data/app/$ad_c" ] && ad_f=$ad_c
    fi
    echo "$ad_f"
}
# Third-party apps installed in the data partition (system apps are already precompiled in the image)
data_pkgs() {
    for d in $SYS/data/app/*-[0-9]*; do
        [ -d "$d" ] || continue
        p=${d##*/}; p=${p%-*}
        case "$p" in *[!A-Za-z0-9._]*|'') continue ;; esac
        echo "$p"
    done | sort -u
}

# APP_COMPILE setting -> filter actually used (empty = don't compile).
# 512 MB models (KT5 / KT6 / PW5): on the kt6-5192 emulator a speed compile of WeRead completes without being killed, but dex2oat takes ~200 MB
# and lots gets swapped out to zram meanwhile; so only start when there's enough memory (compile_mem_ok), and limit dex2oat to one thread (compile_one).
compile_mode() {
    case "${APP_COMPILE:-auto}" in
        off) echo "" ;;
        speed) echo speed ;;
        # auto: the model file may give a cheaper filter (COMPILE_FILTER=space / interpret-only: on a single-core A9 + 512 MB, speed-compiling large apps
        # takes very long and dex2oat uses 150-250 MB)
        auto) case "$COMPILE_FILTER" in space|interpret-only|balanced|speed) echo "$COMPILE_FILTER" ;; *) echo speed ;; esac ;;
        *) echo speed ;;
    esac
}
compile_done_filter() {
    case "$1" in speed|speed-profile|everything) return 0 ;; esac
    [ -n "$1" ] && [ "$1" = "$(compile_mode)" ] && return 0
    return 1
}
# Large apps (dex >= COMPILE_BIG_DEX_MB, default 120 MB) on 512 MB models are only compiled verify-at-runtime:
# avoids dex2oat filling swap on 512 MB, timing out and leaving an empty odex. COMPILE_BIG_LOW=off restores the old behaviour.
compile_dex_mb() { # pkg -> MB (returns 1 if unreadable); cached in $W by install directory + base.apk mtime
    cdm_d=$(app_dir "$1") || return 1
    cdm_a=$SYS/data/app/$cdm_d/base.apk
    cdm_k="$cdm_d $(stat -c %Y "$cdm_a" 2>/dev/null)"; cdm_c=$W/compile.dexmb.$1
    if [ -f "$cdm_c" ] && [ "$(head -n 1 "$cdm_c")" = "$cdm_k" ]; then sed -n 2p "$cdm_c"; return 0; fi
    command -v unzip >/dev/null 2>&1 || return 1
    cdm_m=$(unzip -l "$cdm_a" 2>/dev/null | awk '$4 ~ /^classes[0-9]*\.dex$/ { s += $1 } END { print int(s / 1048576) }')
    case "$cdm_m" in ''|*[!0-9]*) return 1 ;; esac
    printf '%s\n%s\n' "$cdm_k" "$cdm_m" > "$cdm_c" 2>/dev/null
    echo "$cdm_m"
}
compile_big() { cb_m=$(compile_dex_mb "$1") && [ "$cb_m" -ge ${COMPILE_BIG_DEX_MB:-120} ]; }
compile_low_big() { [ "${COMPILE_BIG_LOW:-on}" != off ] && lowmem_ram && compile_big "$1"; }
compile_pkg_mode() { if compile_low_big "$1"; then echo verify-at-runtime; else echo "$2"; fi; }   # pkg mode
# Whether this package needs compiling ($2=force: compile as long as it's installed)
compile_needed() { # pkg [force]
    app_dir "$1" >/dev/null || return 1
    [ "$2" = force ] && return 0
    compile_done_filter "$(odex_filter "$1")" && return 1
    # Large apps on 512 MB: having an odex (verify-at-runtime / interpret-only) counts as compiled; don't spend hundreds of MB on speed
    compile_low_big "$1" && [ -n "$(odex_filter "$1")" ] && return 1
    # The same install failed twice: no more automatic tries (the command compile <pkg> still forces it)
    nf=$(grep -c "^$1 $(app_dir "$1") fail" $CLOG 2>/dev/null); [ "${nf:-0}" -ge 2 ] && return 1
    grep -q "^$1 $(app_dir "$1") capped" $CLOG 2>/dev/null && return 1
    grep -q "^$1 $(app_dir "$1") timeout" $CLOG 2>/dev/null && return 1
    return 0
}

compile_status() { # KEY=value...
    [ -d $X/ctl ] || return 0
    printf '%s\n' "$@" > $CST.tmp 2>/dev/null && chmod 644 $CST.tmp 2>/dev/null && mv -f $CST.tmp $CST
}
# Queue (deduplicated). $2=force: force recompile
compile_enqueue() { # pkg [force]
    case "$1" in ''|*[!A-Za-z0-9._]*) return 1 ;; esac
    compile_needed "$1" "$2" || return 1
    grep -q "^$1\( \|\$\)" $CQ 2>/dev/null && return 0
    echo "$1${2:+ $2}" >> $CQ
    echo $(( $(cat $W/compile.total 2>/dev/null || echo 0) + 1 )) > $W/compile.total
    t "compile: queued $1${2:+ ($2)}"
}
# Apps whose compiled code has become invalid. The odex is compiled against "the boot image (boot.art) of that time"; after a system update (new rootfs, cleared dalvik-cache)
# the boot image is regenerated and relocated to another random address, and the old odex becomes kOatNeedsRelocation: ART only maps it as data (not executable),
# the whole app falls back to interpreter + JIT, while the filter in the OAT header still says speed, so odex_filter above can't tell.
# Measured on a real PW6 (after the 0.88 -> 0.89 update): all 5 third-party apps were like this; not one page of WeRead's 169 MB odex was mapped executable;
# page turn / open book / tab switch times after recompiling were measured on the real device.
# Here we ask Android's own judgement (dumpsys package dexopt, ~0.3 s per call); each package is recompiled for this at most once per boot.
compile_stale_pkgs() {
    [ -f $W/frozen ] || [ -f $W/saver_frozen ] && return 0
    # dumpsys wraps at 120 columns (a long package's "status=kOatUpToDate]" breaks into "kOatUpToD" + "ate]" on the next line); when the odex is broken / truncated
    # there's only "status: invalid[]" and no "status=" (pw5-5182 emulator: a failed speed compile left a 71 MB odex starting with all zeros,
    # which went undetected here, and WeRead kept running interpreted from the apk). So join the text from one path up to the next path / package header with whitespace removed, then check.
    adb_sh "dumpsys package dexopt" 2>/dev/null | tr -d '\r' | awk '
        function flush() { if (p != "" && b != "" && b !~ /status=kOatUpToDate/) { st = b; sub(/.*status=/, "", st); sub(/[],].*/, "", st); if (b !~ /status=/) st = "invalid"; print p, st } p = ""; b = "" }
        /path: \/data\/app\// { flush(); p = $2; sub(/^\/data\/app\//, "", p); sub(/-[0-9]+\/.*$/, "", p); next }
        /path:/ || /^ *\[/ { flush(); next }
        p != "" { l = $0; gsub(/[ \t]/, "", l); b = b l }
        END { flush() }' | sort -u
}
# Apps with no usable odex at all ("status: invalid[]" in dumpsys: apps installed back when dex2oat couldn't start at all, half-written odex from an interrupted compile):
# don't wait for charging; right after boot add an interpret-only compile in the background (WeRead 107 s on the PW4 emulator), at most once per boot. speed is still only compiled while charging.
compile_invalid_pkgs() {
    adb_sh "dumpsys package dexopt" 2>/dev/null | tr -d '\r' | awk '
        function flush() { if (p != "" && b ~ /^status:invalid/) print p; p = ""; b = "" }
        /path: \/data\/app\// { flush(); p = $2; sub(/^\/data\/app\//, "", p); sub(/-[0-9]+\/.*$/, "", p); next }
        /path:/ || /^ *\[/ { flush(); next }
        p != "" { l = $0; gsub(/[ \t]/, "", l); b = b l }
        END { flush() }' | sort -u
}
compile_fix_invalid() {
    [ -f $W/compile.invalid_done ] && return 0
    : > $W/compile.invalid_done
    (
        for p in $(compile_invalid_pkgs); do
            compile_held && break
            [ -f $W/frozen ] || [ -f $W/saver_frozen ] && break
            ci_f=interpret-only; compile_low_big "$p" && ci_f=verify-at-runtime
            compile_pm_start "$p" $W/compile.inv.out -m $ci_f -f "$p"
            compile_babysit $cp_ "$p"; compile_pm_wait
            t "compile: $p had no usable odex, $ci_f -> $(odex_filter "$p") ($(tr '\n' ' ' < $W/compile.inv.out | cut -c1-60))"
        done
    ) </dev/null >>$LOG 2>&1 &
}
compile_scan() { # queue every data-partition app not yet compiled
    # New version: previously recorded fails no longer count (the same install failing twice stops automatic compiles; 0.8.8's compile_held broke $f, and interruptions
    # from yielding to installs were recorded as fail; KO3 user diag: WeRead was never compiled because of this, and wouldn't be retried after upgrading). timeout / capped are kept.
    csv=$(cat $VD/version 2>/dev/null || cat $SYS/version 2>/dev/null)
    if [ -n "$csv" ] && [ "$(cat $SYS/data/.vd-compile.ver 2>/dev/null)" != "$csv" ]; then
        [ -f $CLOG ] && sed -i '/^[^ ]* [^ ]* fail /d' $CLOG 2>/dev/null
        echo "$csv" > $SYS/data/.vd-compile.ver 2>/dev/null
    fi
    [ -n "$(compile_mode)" ] || return 0
    compile_fix_invalid
    for p in $(data_pkgs); do compile_enqueue "$p"; done
    compile_stale_pkgs | while read -r p st; do
        grep -q "^$p\$" $W/compile.stale 2>/dev/null && continue
        echo "$p" >> $W/compile.stale
        # Record the real status Android gives (kOatBootImageOutOfDate / kOatDexOutOfDate / kOatNeedsRelocation / invalid):
        # in a KO3 user diag 3 of 8 boots recompiled every app (~10 min); this is needed to tell why (compile interrupted by returning to Kindle? boot image really changed?)
        t "compile: $p compiled code not usable (${st:-?}, runs interpreted), recompiling"
        : > $W/compile.nocode.$p      # no usable compiled code right now: may compile even while in use (compile_nocode)
        compile_enqueue "$p" force
    done
    [ -s $CQ ] && compile_kick
    return 0
}
# Scan when packages.list changes (apps installed / removed / updated). Called every watchdog round: only compares mtime and size, nearly free
compile_watch() {
    # Only start one minute after boot completes (after_boot writes $W/booted): don't compete for CPU with the first app the user opens
    b=$(cat $W/booted 2>/dev/null); [ -n "$b" ] || return 0
    [ $(( $(cut -d. -f1 /proc/uptime) - b )) -ge 60 ] || return 0
    # The worker stopped earlier because memory stayed short (queue still there): start again at the agreed time so the queue eventually finishes
    if [ -s $CQ ] && [ -f $W/compile.retry_at ] && ! alive $W/compile.pid &&
       [ "$(cut -d. -f1 /proc/uptime)" -ge "$(cat $W/compile.retry_at 2>/dev/null || echo 0)" ]; then
        rm -f $W/compile.retry_at; compile_kick
    fi
    # Charging + idle (>=120s): refresh WeRead speed-profile AOT when live JIT profile grew >=2KB (at most once/24h)
    if [ -x "$VD/boot/weread-speed-profile.sh" ] && ! alive $W/compile.pid && ! alive $W/weread.prof.pid \
        && type kobo_is_charging >/dev/null 2>&1 && kobo_is_charging \
        && [ "$(compile_idle_s)" -ge 120 ]; then
        wp_cur=$SYS/data/misc/profiles/cur/0/com.tencent.weread.eink/primary.prof
        wp_ref=$SYS/data/misc/profiles/ref/com.tencent.weread.eink/primary.prof
        wp_st=$SYS/data/local/tmp/kobo-weread-prof.stamp
        wp_now=$(date +%s 2>/dev/null || echo 0)
        wp_last=$(stat -c %Y "$wp_st" 2>/dev/null || echo 0)
        wp_csz=$(wc -c < "$wp_cur" 2>/dev/null || echo 0)
        wp_rsz=$(wc -c < "$wp_ref" 2>/dev/null || echo 0)
        if [ $((wp_now - wp_last)) -ge 86400 ] && [ "$wp_csz" -ge $((wp_rsz + 2048)) ]; then
            t "compile: charging+idle WeRead speed-profile refresh (cur=${wp_csz}B ref=${wp_rsz}B)"
            ( nice -n 19 sh "$VD/boot/weread-speed-profile.sh" >>"$LOG" 2>&1 && touch "$wp_st" || true; rm -f "$W/weread.prof.pid" ) </dev/null &
            echo $! > "$W/weread.prof.pid"
        fi
    fi
    f=$SYS/data/system/packages.list
    s=$(stat -c '%Y %s' $f 2>/dev/null) || return 0
    [ "$s" = "$(cat $W/pkglist.stamp 2>/dev/null)" ] && return 0
    echo "$s" > $W/pkglist.stamp
    compile_scan
}
compile_kick() { # start a worker if none is running (watchdog and install command may call at the same time: mkdir as lock)
    [ -s $CQ ] || return 0
    if ! mkdir $W/compile.lock 2>/dev/null; then
        alive $W/compile.pid && return 0
        rm -rf $W/compile.lock; mkdir $W/compile.lock 2>/dev/null || return 0
    fi
    compile_worker </dev/null >>$LOG 2>&1 &
    echo $! > $W/compile.pid
}

# Yield to app install / uninstall: while dex2oat runs, PackageManager holds the install lock (mInstallLock), so installs in the meantime (transfer web page, store, apps folder)
# wait for the compile to finish -- WeRead at nice 19 takes several minutes; on the emulator an install waited 400+ s and the web page timed out at 10 min.
# Before install, compile_hold: mark "an install is waiting" and immediately stop dex2oat / patchoat compiling installed apps (recording the package name); the worker sees the mark and doesn't start the next one.
# After install, compile_release: remove the mark, force-requeue the interrupted packages and continue. The mark is $W/compile.hold/<pid>; it expires automatically if the holder dies.
# It's not only our own cmd package compile that holds the lock: Android's own BackgroundDexOptService also compiles 1 minute after boot (when an app's odex doesn't match the new
# boot image -- exactly WeRead after a system update) and when charging + idle, also holding the install lock, one package after another. We used to act only when our own worker was compiling
# and ignored Android's own compiles (PW6 5.19.5 real device: installing a small APK waited 99 s). Now we decide by which file dex2oat is compiling: anything under /data/app/<pkg>-N/
# (installed apps) is stopped, whoever started it; the install's own compile is under /data/app/vmdl*.tmp/ and is left alone. While held, a guard process rechecks every 0.5 s
# (Android's background job moves on to the next package when one is killed). installd deletes the unfinished output of a killed dex2oat itself (unlink on Dex2oatFileWrapper failure),
# so the package's odex is gone, and it is always force-recompiled.
compile_preempt() { # stop dex2oat / patchoat compiling installed apps; print one line per stopped package name
    for p in $(pgrep dex2oat 2>/dev/null) $(pgrep patchoat 2>/dev/null); do
        # Which app it is compiling: command line (--zip-location / --oat-location) plus open files (patchoat only has fds)
        pk=$( { tr '\0' '\n' < /proc/$p/cmdline; for fd in /proc/$p/fd/*; do readlink "$fd"; done; } 2>/dev/null |
              sed -n 's#.*/data/app/\([A-Za-z0-9._]*\)-[0-9][0-9]*/.*#\1#p' | head -n 1)
        [ -n "$pk" ] || continue
        kill -9 "$p" 2>/dev/null && echo "$pk"
    done
}
compile_preempt_note() { # record stopped packages in compile.interrupted (compile_release requeues them)
    for pk in "$@"; do grep -qx "$pk" $W/compile.interrupted 2>/dev/null || echo "$pk" >> $W/compile.interrupted; done
}
compile_hold() {
    mkdir -p $W/compile.hold 2>/dev/null
    read -r hp _ < /proc/self/stat; echo "$hp" > $W/compile.hold/$hp; CHOLD=$hp
    # Our own worker is compiling: tell compile_one this is yielding to an install (recorded as aborted, not fail, and no interpret-only fallback)
    pgrep -f "cmd package compile" >/dev/null 2>&1 && echo install > $W/compile.abort
    st=$(compile_preempt)
    if [ -n "$st" ]; then
        compile_preempt_note $st
        t "compile: stopped dexopt of $(echo $st) so an install can run (re-queued)"
    fi
    # Guard: while held, also stop Android's background compile when it moves on to the next package
    if ! alive $W/compile.guard; then
        (
            while compile_held; do
                g=$(compile_preempt)
                [ -n "$g" ] && { compile_preempt_note $g; t "compile: stopped dexopt of $(echo $g) during an install (re-queued)"; }
                usleep 500000 2>/dev/null || sleep 1
            done
            rm -f $W/compile.guard
        ) </dev/null >>$LOG 2>&1 &
        echo $! > $W/compile.guard
    fi
    [ -n "$st" ] || return 0
    # Wait for PackageManager to release the lock (cmd package compile returned, all dex2oat exited): at most 10 s
    i=0
    while [ $i -lt 50 ]; do
        pgrep -f "cmd package compile" >/dev/null 2>&1 || pgrep dex2oat >/dev/null 2>&1 || break
        usleep 200000 2>/dev/null || sleep 1; i=$((i + 1))
    done
    return 0
}
compile_held() {
    [ -d $W/compile.hold ] || return 1
    for ch_f in $W/compile.hold/*; do
        [ -f "$ch_f" ] || continue
        kill -0 "${ch_f##*/}" 2>/dev/null && return 0
        rm -f "$ch_f"
    done
    return 1
}
compile_release() {
    [ -n "$CHOLD" ] && rm -f $W/compile.hold/$CHOLD; CHOLD=
    compile_held && return 0                     # other installs still waiting: continue when the last one releases
    if [ -s $W/compile.interrupted ]; then
        for cr_p in $(cat $W/compile.interrupted); do compile_enqueue "$cr_p" force; done
        rm -f $W/compile.interrupted
    fi
    compile_kick
}

# Battery: pause when below 20 % and not charging
compile_battery_ok() {
    b=$(kobo_battery 2>/dev/null)
    kobo_is_charging && return 0
    case "$b" in ''|*[!0-9]*) return 0 ;; esac
    # Model file COMPILE_CHARGING_ONLY=1 (single-core older models): used to compile only while charging. User report (PW4, 0.8.8): for people always reading on battery, apps were never
    # compiled (a "paused (... not charging)" line every 5 min in the log, across several boots); WeRead kept running interpreted, "still rather laggy".
    # Now also compile on battery when charge is high enough (COMPILE_BATT_MIN, default 40 %): dex2oat is still nice 19 + idle IO, single-threaded, yields when the user is active and memory is tight
    # (compile_mem_need / babysit), and stops while frozen in screensaver. COMPILE_BATT_MIN=101 = back to compiling only while charging.
    [ "$COMPILE_CHARGING_ONLY" = 1 ] && { [ "$b" -ge "${COMPILE_BATT_MIN:-40}" ]; return; }
    [ "$b" -ge 20 ]
}
mem_avail_mb() { awk '/^MemAvailable:/{a=$2} /^MemFree:/{f=$2} /^Cached:/{c=$2} END{print int((a ? a : f + c) / 1024)}' /proc/meminfo; }
# Package name of the foreground app ($X/fg written by VeraHome; empty if none)
compile_fg() { head -n 1 $X/fg 2>/dev/null | tr -d '\r '; }
# Whether the app has any running process (foreground, background service, subprocesses like :push / :seg all count): find /proc by the uid in packages.list (the host sees container processes),
# read in one awk pass, no fork per process. dex2oat is started by installd with a shared 5xxxx gid, so it isn't counted as the app itself.
# Why check (0.98 gate, PW6 emulator, first boot 0.97 -> 0.98): cmd package compile -f first deletes the app's odex and writes a new one from scratch; until done
# (or forever if dex2oat crashes / is stopped midway) there's no usable odex. Processes already running hold the old file and are unaffected; processes started meanwhile (user opens it,
# a background service is started) get a missing / half-written odex and extract + interpret from the apk; large apps (WeRead) fail to open and keep crashing. So apps with running processes
# aren't compiled (wait for them to exit), and if the app starts a process mid-compile, dex2oat is stopped and the app requeued.
# This app has no usable compiled code at all right now (Android says the odex is unusable / filter is interpret-only / no odex): its processes already run interpreted from the apk,
# and processes started mid-compile are no worse than without compiling (no usable code either way), so no need to wait for it to exit; compile even while in use (COMPILE_RUNNING=auto, default).
# Why (2026-11-18 Oasis 3 user diag): after a system update WeRead's odex was invalidated; the speed compile ran 341 s and was stopped and requeued as soon as the user opened WeRead;
# this happened every boot and the user opened it within minutes, so it always ran interpreted -- "very laggy". Memory protection (stop when available memory < COMPILE_ACTIVE_ABORT_MB while in use) still applies.
# COMPILE_RUNNING=0: back to the old behaviour (running apps are never compiled).
compile_nocode() { # pkg
    [ "${COMPILE_RUNNING:-auto}" != 0 ] || return 1
    [ -f $W/compile.nocode.$1 ] && return 0
    case "$(odex_filter "$1")" in ''|interpret-only|verify-none|verify-at-runtime) return 0 ;; esac
    return 1
}
compile_app_uid() { awk -v p="$1" '$1 == p { print $2; exit }' $SYS/data/system/packages.list 2>/dev/null; }
compile_app_running() { # pkg
    car_u=$(compile_app_uid "$1"); [ -n "$car_u" ] || return 1
    # Read via cat: busybox awk aborts early when it can't open the status of an exited process, causing misjudgement
    cat /proc/[0-9]*/status 2>/dev/null | awk -v u="$car_u" '/^Uid:/ { if ($2 == u) { f = 1; exit } } END { exit !f }'
}
# Only running apps (not in front) remain in the queue: once the user has been idle for COMPILE_RUNNING_WAIT_S (default 600) seconds, ask Android to end the processes it can safely end
# (am kill: only background / cached processes, never the foreground or services in use), at most once per package per 10 min. If they can't be ended keep waiting; never force-compile.
compile_bg_kill() { # pkg...
    for cbk_p in "$@"; do
        cbk_f=$W/compile.runwait.$cbk_p
        [ -f "$cbk_f" ] || { : > "$cbk_f"; continue; }
        compile_user_active && continue
        [ $(( $(date +%s) - $(stat -c %Y "$cbk_f" 2>/dev/null || date +%s) )) -ge ${COMPILE_RUNNING_WAIT_S:-600} ] || continue
        touch "$cbk_f"
        adb_sh "am kill $cbk_p" >/dev/null 2>&1
        t "compile: $cbk_p kept running in the background, asked Android to end its background processes (am kill)$(compile_app_running "$cbk_p" && echo ", still running: waiting")"
    done
}
# Seconds since the last touch. If $W/lastinput doesn't exist (not touched yet this boot, or no poke because gestures are all off), count as idle
compile_idle_s() {
    l=$(stat -c %Y $W/lastinput 2>/dev/null) || { echo 999999; return 0; }
    d=$(( $(date +%s) - l )); [ $d -lt 0 ] && d=0; echo $d
}
compile_user_active() { [ "$(compile_idle_s)" -lt "${COMPILE_IDLE_S:-300}" ]; }
compile_charging() { kobo_is_charging; }
# Available memory (MB) required before starting: dex2oat compiling a large app (WeRead ~25 MB dex) needs 150-250 MB.
# While the user is active: require much more (compiling must not push the foreground app into zram); halved proportionally on 512 MB models
compile_mem_need() {
    if compile_user_active; then
        if lowmem_ram; then echo ${COMPILE_ACTIVE_MB_LOW:-200}; else echo ${COMPILE_ACTIVE_MB:-400}; fi
    else
        if lowmem_ram; then echo ${COMPILE_MIN_MB_LOW:-120}; else echo ${COMPILE_MIN_MB:-180}; fi
    fi
}
compile_mem_ok() { [ "$(mem_avail_mb)" -ge "$(compile_mem_need)" ]; }
# While compiling with the user active, if available memory drops below this: stop and compile when idle
compile_active_abort_mb() { if lowmem_ram; then echo ${COMPILE_ACTIVE_ABORT_MB_LOW:-100}; else echo ${COMPILE_ACTIVE_ABORT_MB:-200}; fi; }
# Stop only the dex2oat / patchoat compiling one particular package. Returns 0 = actually stopped at least one; 1 = none found / none killed
compile_preempt_pkg() { # pkg
    cpp_r=1
    for p in $(pgrep dex2oat 2>/dev/null) $(pgrep patchoat 2>/dev/null); do
        pk=$( { tr '\0' '\n' < /proc/$p/cmdline; for fd in /proc/$p/fd/*; do readlink "$fd"; done; } 2>/dev/null |
              sed -n 's#.*/data/app/\([A-Za-z0-9._]*\)-[0-9][0-9]*/.*#\1#p' | head -n 1)
        [ "$pk" = "$1" ] && kill -9 "$p" 2>/dev/null && cpp_r=0
    done
    return $cpp_r
}
# babysit decided to stop this package's compile: only once actually stopped, record the reason (compile.abort) and count it as killed; if not stopped, retry next round
compile_babysit_stop() { # reason pkg log
    if compile_preempt_pkg "$2"; then
        t "$3"; echo "$1" > $W/compile.abort; killed=$1
    elif [ "$cbs_miss" != "$1" ]; then
        cbs_miss=$1; t "compile: wanted to stop dexopt of $2 ($1) but found no dex2oat / patchoat for it yet, retrying"
    fi
}
# dex2oat is started by Android's installd, not our child process: our own nice doesn't reach it. While compiling, every 2 s set all
# dex2oat threads to nice 19 + idle IO (ionice -c3; just nice without ionice). When memory gets dangerously low, kill dex2oat outright:
# a failed compile only means the app keeps running interpreted, better than lowmemorykiller killing the foreground app or the device thrashing.
compile_babysit() { # cmd pid [pkg]
    killed=; cbs_miss=; t0=$(cut -d. -f1 /proc/uptime)
    # Apps without usable code (compile_nocode, decided before compiling starts: -f deletes the old odex right away): don't stop even if it comes to the front / starts a process
    nocode=; [ -n "$2" ] && [ -f $W/compile.nocode_now ] && nocode=1
    while kill -0 "$1" 2>/dev/null; do
        # Already decided to stop: while cmd hasn't returned, stop this package's dex2oat / patchoat again every round, without logging
        [ -n "$2" ] && [ -n "$killed" ] && [ "$killed" != memory ] && compile_preempt_pkg "$2"
        # The app being compiled was opened into the foreground: stop and compile after it leaves the foreground (compile_one requeues)
        if [ -n "$2" ] && [ -z "$killed" ] && [ -z "$nocode" ] && [ "$(compile_fg)" = "$2" ]; then
            compile_babysit_stop foreground "$2" "compile: $2 came to the foreground, stopping its dexopt (will finish after it leaves the foreground)"
        fi
        # The app started a process mid-compile (opened / background service started): it gets an unfinished odex; stop and compile after it exits
        if [ -n "$2" ] && [ -z "$killed" ] && [ -z "$nocode" ] && compile_app_running "$2"; then
            compile_babysit_stop running "$2" "compile: $2 started while it was being compiled, stopping its dexopt (will finish after it exits)"
        fi
        # User active, memory tight: stop and compile when idle
        if [ -n "$2" ] && [ -z "$killed" ] && compile_user_active && [ "$(mem_avail_mb)" -lt "$(compile_active_abort_mb)" ]; then
            compile_babysit_stop busy "$2" "compile: device in use and only $(mem_avail_mb) MB available, stopping dexopt of $2 (will retry when idle)"
        fi
        # Our own timeout (default 540 s, below PackageManager's 10-minute watchdog): after the timeout, force-kill regardless of earlier stops
        if [ $(( $(cut -d. -f1 /proc/uptime) - t0 )) -ge ${COMPILE_MAX_S:-540} ]; then
            cbs_k=
            for p in $(pgrep dex2oat 2>/dev/null) $(pgrep patchoat 2>/dev/null); do kill -9 "$p" 2>/dev/null && cbs_k=1; done
            if [ -z "$killed" ]; then
                t "compile: still running after ${COMPILE_MAX_S:-540}s, aborting dex2oat"
                killed=timeout; echo timeout > $W/compile.abort
            elif [ -n "$cbs_k" ] && [ "$cbs_miss" != timeout ]; then
                cbs_miss=timeout; t "compile: dex2oat still running ${COMPILE_MAX_S:-540}s after start although stopped ($killed), killed again"
            fi
        fi
        for p in $(pgrep dex2oat 2>/dev/null); do
            for tk in /proc/$p/task/*; do
                tid=${tk##*/}
                renice -n 19 -p "$tid" >/dev/null 2>&1
                command -v ionice >/dev/null 2>&1 && ionice -c 3 -p "$tid" >/dev/null 2>&1
            done
            if [ "$(mem_avail_mb)" -lt "${COMPILE_ABORT_MB:-40}" ] && [ -z "$killed" ]; then
                t "compile: memory critically low ($(mem_avail_mb) MB available), aborting dex2oat $p"
                kill -9 "$p" 2>/dev/null && { killed=memory; echo memory > $W/compile.abort; }
            fi
        done
        sleep 2
    done
}
# During compile, hard links keep the original odex / art, so opening the app during a background compile doesn't hit ClassNotFoundException or fall back to interpreting
compile_oat_dir() { # pkg -> host path $SYS/data/app/<pkg>-N/oat/<isa>
    cod_d=$(app_dir "$1") || return 1
    for cod_i in arm arm64; do
        [ -d "$SYS/data/app/$cod_d/oat/$cod_i" ] && { echo "$SYS/data/app/$cod_d/oat/$cod_i"; return 0; }
    done
    return 1
}
compile_elf_ok() { [ -s "$1" ] && [ "$(dd if="$1" bs=4 count=1 2>/dev/null | tail -c 3)" = ELF ]; }
compile_keep_begin() { # pkg
    ckb_o=$(compile_oat_dir "$1") || return 1
    rm -f "$ckb_o"/.vd-keep.* "$ckb_o"/.vd-new.* "$ckb_o"/.vd-tmp.* 2>/dev/null
    compile_elf_ok "$ckb_o/base.odex" || return 1
    ln -f "$ckb_o/base.odex" "$ckb_o/.vd-keep.odex" 2>/dev/null || return 1
    [ -f "$ckb_o/base.art" ] && ln -f "$ckb_o/base.art" "$ckb_o/.vd-keep.art" 2>/dev/null
    echo "$ckb_o"
}
compile_keep_put() { # dir ext
    if [ -f "$1/.vd-keep.$2" ]; then
        [ "$1/base.$2" -ef "$1/.vd-keep.$2" ] && return 0
        ln -f "$1/.vd-keep.$2" "$1/.vd-tmp.$2" && mv -f "$1/.vd-tmp.$2" "$1/base.$2"
    else rm -f "$1/base.$2"; fi
}
compile_keep_divert() { # dir ext
    [ -f "$1/base.$2" ] || return 1
    [ -f "$1/.vd-keep.$2" ] && [ "$1/base.$2" -ef "$1/.vd-keep.$2" ] && return 1
    [ -f "$1/.vd-new.$2" ] && [ "$1/base.$2" -ef "$1/.vd-new.$2" ] && { compile_keep_put "$1" "$2"; return 0; }
    ln -f "$1/base.$2" "$1/.vd-new.$2" 2>/dev/null || return 1
    compile_keep_put "$1" "$2"
}
compile_keep_guard() { # cmd pid  oat dir  output file
    while kill -0 "$1" 2>/dev/null; do
        compile_keep_divert "$2" odex; compile_keep_divert "$2" art
        [ -f "$2/.vd-new.odex" ] && [ ! -f "$2/base.odex" ] && compile_keep_put "$2" odex
        usleep 200000 2>/dev/null || sleep 1
    done
    compile_keep_end "$2" "$3"
}
compile_keep_end() { # oat dir  output file
    compile_keep_divert "$1" odex; compile_keep_divert "$1" art
    if grep -q Success "$2" 2>/dev/null && compile_elf_ok "$1/.vd-new.odex"; then
        mv -f "$1/.vd-new.odex" "$1/base.odex"
        if [ -f "$1/.vd-new.art" ]; then mv -f "$1/.vd-new.art" "$1/base.art"; else rm -f "$1/base.art"; fi
        touch -r "$1/../../base.apk" "$1/base.odex" 2>/dev/null
        t "compile: new odex of ${1#$SYS/data/app/} in place, the old one was kept until it was complete"
    elif [ -f "$1/.vd-new.odex" ]; then
        compile_keep_put "$1" odex; compile_keep_put "$1" art
        t "compile: compile of ${1#$SYS/data/app/} did not finish, the previous odex is back in place"
    else
        compile_keep_put "$1" odex; [ -f "$1/.vd-keep.art" ] && compile_keep_put "$1" art
    fi
    rm -f "$1"/.vd-keep.* "$1"/.vd-new.* "$1"/.vd-tmp.* 2>/dev/null
}
compile_pm_start() { # pkg output-file cmd args...
    cps_p=$1; cps_out=$2; shift 2
    cps_o=$(compile_keep_begin "$cps_p")
    adb_sh "cmd package compile $*" > "$cps_out" 2>&1 &
    cp_=$!; cpg_=
    if [ -n "$cps_o" ]; then compile_keep_guard $cp_ "$cps_o" "$cps_out" </dev/null >>$LOG 2>&1 & cpg_=$!; fi
}
compile_pm_wait() {
    wait $cp_; cpw_r=$?
    [ -n "$cpg_" ] && wait $cpg_
    return $cpw_r
}
compile_keep_cleanup() {
    for ckc_k in $SYS/data/app/*/oat/*/.vd-keep.odex $SYS/data/app/*/oat/*/.vd-new.odex; do
        [ -f "$ckc_k" ] || continue
        ckc_o=${ckc_k%/*}; ckc_p=${ckc_o#$SYS/data/app/}; ckc_p=${ckc_p%%/*}; ckc_p=${ckc_p%-*}
        compile_dex2oat_for "$ckc_p" && continue
        if [ -f "$ckc_o/.vd-keep.odex" ] && ! { compile_elf_ok "$ckc_o/base.odex" && ! [ "$ckc_o/base.odex" -ef "$ckc_o/.vd-new.odex" ]; }; then
            compile_keep_put "$ckc_o" odex; compile_keep_put "$ckc_o" art
            t "compile: ${ckc_o#$SYS/data/app/}: put the previous odex back after an unfinished compile"
        fi
        rm -f "$ckc_o"/.vd-keep.* "$ckc_o"/.vd-new.* "$ckc_o"/.vd-tmp.* 2>/dev/null
    done
}
compile_dex2oat_for() { # pkg
    for p in $(pgrep dex2oat 2>/dev/null) $(pgrep patchoat 2>/dev/null); do
        tr '\0' '\n' < /proc/$p/cmdline 2>/dev/null | grep -q "/data/app/$1-[0-9]*/" && return 0
    done
    return 1
}
compile_light() { # pkg [timeout]
    rf=interpret-only
    [ "$2" = timeout ] && [ -s "$SYS/data/misc/profiles/cur/0/$1/primary.prof" ] && rf=speed-profile
    compile_low_big "$1" && rf=verify-at-runtime
    compile_pm_start "$1" $W/compile.light.out -m $rf -f "$1"
    compile_babysit $cp_ "$1"; compile_pm_wait
}
compile_restore_next() {
    [ -s $W/compile.restore ] || return 1
    crn_fg=$(compile_fg); crn_p=
    for crn_q in $(cat $W/compile.restore); do
        if ! app_dir "$crn_q" >/dev/null || [ -n "$(odex_filter "$crn_q")" ]; then
            sed -i "/^$crn_q\$/d" $W/compile.restore; continue
        fi
        [ "$crn_q" = "$crn_fg" ] && continue
        compile_app_running "$crn_q" && continue
        crn_p=$crn_q; break
    done
    [ -n "$crn_p" ] || return 1
    rm -f $W/compile.abort
    if compile_nocode "$crn_p"; then : > $W/compile.nocode_now; else rm -f $W/compile.nocode_now; fi
    crn_s=$(cut -d. -f1 /proc/uptime)
    crn_t=$(adb_sh "getprop dalvik.vm.dex2oat-threads" 2>/dev/null | tr -d '\r\n')
    if lowmem_ram || compile_user_active || ! compile_charging; then adb_sh "setprop dalvik.vm.dex2oat-threads 1" >/dev/null 2>&1; fi
    compile_light "$crn_p"
    adb_sh "setprop dalvik.vm.dex2oat-threads '$crn_t'" >/dev/null 2>&1
    crn_f=$(odex_filter "$crn_p"); crn_a=$(cat $W/compile.abort 2>/dev/null)
    t "compile: $crn_p had no odex after an aborted compile, restored to ${crn_f:-none} ($rf, $(( $(cut -d. -f1 /proc/uptime) - crn_s ))s${crn_a:+, aborted: $crn_a})"
    [ -n "$crn_f" ] || [ -z "$crn_a" ] && sed -i "/^$crn_p\$/d" $W/compile.restore
    rm -f $W/compile.abort $W/compile.nocode_now
    return 0
}
compile_one() { # pkg mode force
    pkg=$1; mode=$2
    dir=$(app_dir "$pkg") || return 1
    rm -f $W/compile.abort
    # dex2oat thread count: system default (fastest) only when charging + idle (not in use); single-threaded when the user is active or on battery (much lower peak memory,
    # no CPU contention with the foreground); always single-threaded on 512 MB models. COMPILE_THREADS can force a value. Restored after compiling.
    thr=${COMPILE_THREADS:-}
    if [ -z "$thr" ]; then
        if lowmem_ram || compile_user_active || ! compile_charging; then thr=1; fi
    fi
    othr=$(adb_sh "getprop dalvik.vm.dex2oat-threads" 2>/dev/null | tr -d '\r\n')
    [ -n "$thr" ] && adb_sh "setprop dalvik.vm.dex2oat-threads $thr" >/dev/null 2>&1
    # dex2oat's own watchdog: it kills itself if not done in 9.5 min; the timeout is managed by compile_babysit itself.
    oflags=$(adb_sh "getprop dalvik.vm.dex2oat-flags" 2>/dev/null | tr -d '\r\n')
    case "$oflags" in *--no-watch-dog*) ;; '') adb_sh "setprop dalvik.vm.dex2oat-flags --no-watch-dog" >/dev/null 2>&1 ;;
        *) adb_sh "setprop dalvik.vm.dex2oat-flags '$oflags --no-watch-dog'" >/dev/null 2>&1 ;; esac
    s=$(cut -d. -f1 /proc/uptime)
    if compile_nocode "$pkg"; then : > $W/compile.nocode_now; else rm -f $W/compile.nocode_now; fi
    compile_pm_start "$pkg" $W/compile.out -m $mode -f $pkg
    compile_babysit $cp_ "$pkg"
    compile_pm_wait; rc=$?
    sec=$(( $(cut -d. -f1 /proc/uptime) - s ))
    f=$(odex_filter "$pkg")
    ab=$(cat $W/compile.abort 2>/dev/null)
    if [ "$f" = "$mode" ] && grep -q Success $W/compile.out; then r=ok
    elif [ "$ab" = install ]; then r=aborted
    elif [ "$ab" = foreground ] || [ "$ab" = running ] || [ "$ab" = busy ]; then r=aborted
    elif [ "$ab" = timeout ]; then r=timeout
    elif grep -q "Can't find service" $W/compile.out || ! alive $W/pid; then r=aborted
    elif [ -n "$f" ] && grep -q Success $W/compile.out; then r=capped
    else r=fail; fi
    case "$oflags" in *--no-watch-dog*) ;; *) adb_sh "setprop dalvik.vm.dex2oat-flags '$oflags'" >/dev/null 2>&1 ;; esac
    if { [ $r = fail ] || [ $r = timeout ]; } && ! compile_held && { [ -n "$nocode" ] || ! compile_app_running "$pkg"; } &&
       { [ -z "$f" ] || { [ $r = timeout ] && [ "$f" != speed-profile ] && [ -s "$SYS/data/misc/profiles/cur/0/$pkg/primary.prof" ]; }; }; then
        compile_light "$pkg" $r
        t "compile: $pkg restored to $(odex_filter "$pkg") ($rf)"
    fi
    case "$ab" in foreground|running|busy)
        [ $r = aborted ] && [ -z "$f" ] && { grep -qx "$pkg" $W/compile.restore 2>/dev/null || echo "$pkg" >> $W/compile.restore; } ;;
    esac
    [ -n "$thr" ] && adb_sh "setprop dalvik.vm.dex2oat-threads '$othr'" >/dev/null 2>&1
    [ $r = ok ] && rm -f $W/compile.nocode.$pkg
    t "compile: $pkg -m $mode -> $r$( [ -f $W/compile.nocode_now ] && echo " (had no usable code: compiled while in use)") (filter=${f:-none}, ${sec}s, rc=$rc$( [ -f $W/compile.abort ] && echo ", aborted: $(cat $W/compile.abort)"): $(tr '\n' ' ' < $W/compile.out | cut -c1-120))"
    { tail -n 199 $CLOG 2>/dev/null; echo "$pkg $dir $r $mode ${sec}s $(date +%Y%m%d-%H%M%S)"; } > $CLOG.tmp 2>/dev/null && mv -f $CLOG.tmp $CLOG
    echo "$pkg $r $sec" > $W/compile.last
    [ $r = ok ] || case "$ab" in
        foreground|running|busy)
            sed -i "/^$pkg\( \|\$\)/d" $CQ 2>/dev/null; echo "$pkg force" >> $CQ
            echo $(( $(cat $W/compile.total 2>/dev/null || echo 0) + 1 )) > $W/compile.total
            [ "$ab" = busy ] && : > $W/compile.needidle ;;
    esac
    [ "$r" != fail ]
}
compile_nap() { # seconds
    cn_i=0
    while [ $cn_i -lt "$1" ]; do
        alive $W/pid && [ ! -f $W/compile.quit ] || return 1
        sleep 5; cn_i=$((cn_i + 5))
    done
    return 0
}
compile_worker() {
    trap 'rm -f $W/compile.pid; rm -rf $W/compile.lock' EXIT
    compile_keep_cleanup
    idx=$(cat $W/compile.index 2>/dev/null || echo 0); gaveup=
    while [ -s $CQ ]; do
        alive $W/pid || break
        mode=$(compile_mode)
        [ -n "$mode" ] || { compile_status state=paused reason=off "total=$(cat $W/compile.total 2>/dev/null)"; rm -f $CQ; break; }
        last=$(cat $W/compile.last 2>/dev/null)
        if compile_held; then compile_status state=waiting reason=install "index=$idx" "total=$(cat $W/compile.total 2>/dev/null)" "last=$last"; compile_nap 5 || break; continue; fi
        if [ -f $W/frozen ] || [ -f $W/saver_frozen ]; then compile_status state=waiting reason=frozen "index=$idx" "total=$(cat $W/compile.total)" "last=$last"; compile_nap 30 || break; continue; fi
        if ! compile_battery_ok; then compile_status state=paused reason=battery "index=$idx" "total=$(cat $W/compile.total)" "last=$last" "msg=$(L "Battery low, app optimisation paused: it resumes when charging or above $( [ "$COMPILE_CHARGING_ONLY" = 1 ] && echo ${COMPILE_BATT_MIN:-40} || echo 20) % (apps not yet optimised will be a bit slower)" "电量低，应用优化暂停：充电或电量回到 $( [ "$COMPILE_CHARGING_ONLY" = 1 ] && echo ${COMPILE_BATT_MIN:-40} || echo 20) % 以上会继续（没优化完的应用会慢一些）")"; t "compile: paused (battery $(kobo_battery 2>/dev/null)%, not charging, need $( [ "$COMPILE_CHARGING_ONLY" = 1 ] && echo ${COMPILE_BATT_MIN:-40} || echo 20)%)"; compile_nap 300 || break; continue; fi
        tot=$(cat $W/compile.total 2>/dev/null)
        if [ -f $W/compile.needidle ] && compile_user_active; then
            cr_m=$(L "You're using the device; will optimise when idle" "你在用机器，等空闲时再优化"); compile_status state=waiting "reason=$cr_m" code=busy "index=$idx" "total=$tot" "last=$last" "msg=$cr_m"; compile_nap 30 || break; continue
        fi
        if alive $W/aot.pid; then cr_m=$(L "Optimising the launcher; will continue shortly" "正在优化桌面，稍后继续"); compile_status state=waiting "reason=$cr_m" code=busy "index=$idx" "total=$(cat $W/compile.total 2>/dev/null)" "last=$last" "msg=$cr_m"; compile_nap 5 || break; continue; fi
        # While the user has another app open (books / comics / web) don't start a new AOT: even at nice 19 dex2oat takes a core and the eMMC,
        # and slowing WeRead's :seg segmentation drags the main thread into ANR too (ANR stack: main stuck in getAllUrl's binder call).
        # Compile after returning to the launcher / idle; app AOT a little later doesn't hurt.
        case "$(compile_fg)" in
            ''|com.veradroid.home) ;;
            *) cr_m=$(L "You're using an app; will optimise after you return home" "你在用应用，回桌面后再优化"); compile_status state=waiting "reason=$cr_m" code=busy "index=$idx" "total=$(cat $W/compile.total 2>/dev/null)" "last=$last" "msg=$cr_m"; compile_nap 30 || break; continue ;;
        esac
        fg=$(compile_fg); line=; crun=
        while read -r cl_p cl_f; do
            [ -n "$cl_p" ] || continue
            if [ "$cl_p" = "$fg" ] || compile_app_running "$cl_p"; then
                compile_nocode "$cl_p" && { line="$cl_p${cl_f:+ $cl_f}"; break; }
                [ "$cl_p" = "$fg" ] && continue
                crun="$crun $cl_p"; continue
            fi
            line="$cl_p${cl_f:+ $cl_f}"; break
        done < $CQ
        if [ -z "$line" ] && [ -n "$crun" ]; then
            compile_bg_kill $crun
            cr1=${crun# }; cr1=${cr1%% *}
            cr_m=$(L "Will optimise after the app exits" "等应用退出后再优化"); compile_status state=waiting "reason=$cr_m" code=running "pkg=$cr1" "index=$idx" "total=$tot" "last=$last" "msg=$cr_m"
            compile_nap 30 || break; continue
        fi
        if [ -z "$line" ]; then
            cr_m=$(L "Will optimise when you're not using this app" "等你不用这个应用时再优化"); compile_status state=waiting "reason=$cr_m" code=foreground "pkg=$fg" "index=$idx" "total=$tot" "last=$last" "msg=$cr_m"
            compile_nap 10 || break; continue
        fi
        if ! compile_mem_ok; then
            if compile_user_active; then
                cr_m=$(L "You're using the device and memory is low; will optimise when idle" "你在用机器、内存不多，等空闲时再优化"); compile_status state=waiting "reason=$cr_m" code=busy "index=$idx" "total=$tot" "last=$last" "msg=$cr_m"
                compile_nap 30 || break; continue
            fi
            compile_status state=waiting reason=memory "index=$idx" "total=$tot" "last=$last"
            if [ -n "$crun" ]; then compile_bg_kill $crun; compile_nap 30 || break; continue; fi
            n=$(( $(cat $W/compile.memwait 2>/dev/null || echo 0) + 1 )); echo $n > $W/compile.memwait
            if [ $n -ge 20 ]; then
                t "compile: not enough free memory for 10 min ($(mem_avail_mb) MB), retrying in 30 min"
                rm -f $W/compile.memwait; echo $(( $(cut -d. -f1 /proc/uptime) + 1800 )) > $W/compile.retry_at
                compile_status state=paused reason=memory "index=$idx" "total=$tot" "last=$last"; gaveup=1; break
            fi
            compile_nap 30 || break; continue
        fi
        rm -f $W/compile.memwait
        compile_restore_next && continue
        set -- $line; pkg=$1; force=$2
        sed -i "/^$pkg\( \|\$\)/d" $CQ
        compile_needed "$pkg" "$force" || continue
        rm -f $W/compile.runwait.$pkg
        compile_user_active || rm -f $W/compile.needidle
        idx=$((idx + 1)); echo $idx > $W/compile.index
        compile_status state=running "pkg=$pkg" "index=$idx" "total=$tot" "last=$last"
        compile_one "$pkg" "$(compile_pkg_mode "$pkg" "$mode")"
    done
    [ -n "$gaveup" ] && return 0
    compile_status state=idle "last=$(cat $W/compile.last 2>/dev/null)" "done=$idx"
    [ -s $CQ ] || rm -f $W/compile.total $W/compile.index
}
# Command: compile all | compile <pkg>
# Compiles the user explicitly asked for also run with APP_COMPILE=off (temporarily switched to speed in a subshell, without affecting the command listener's own settings)
compile_cmd() {
    case "$1" in all) ;; *[!A-Za-z0-9._]*|'') return 1 ;; esac
    (
        [ -n "$(compile_mode)" ] || APP_COMPILE=speed
        if [ "$1" = all ]; then for p in $(data_pkgs); do compile_enqueue "$p"; done
        else compile_enqueue "$1" force; fi
        compile_kick
    )
}
