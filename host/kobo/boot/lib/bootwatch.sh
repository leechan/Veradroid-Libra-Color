# SPDX-License-Identifier: GPL-3.0-or-later
# Watch Android boot: turn its own boot_progress events into the progress bar and text; release the display bridge when boot completes (or times out).
boot_stage() {   # $1 = last boot_progress event name (may be empty) -> sets PCT / TXT
    case "$1" in
    boot_progress_enable_screen)   PCT=92; TXT=$(L "Showing home screen" "正在显示桌面") ;;
    boot_progress_ams_ready)       PCT=86; TXT=$(L "Preparing home screen" "准备桌面") ;;
    boot_progress_pms_ready)       PCT=78; TXT=$(L "Preparing home screen" "准备桌面") ;;
    boot_progress_pms_scan_end)    PCT=72; TXT=$(L "Apps ready" "应用已就绪") ;;
    boot_progress_pms_data_scan_start) PCT=64; TXT=$(L "Scanning installed apps" "扫描已安装的应用") ;;
    boot_progress_pms_system_scan_start) PCT=60; TXT=$(L "Scanning system apps" "扫描系统应用") ;;
    boot_progress_pms_start)       PCT=57; TXT=$(L "Starting package manager" "启动包管理") ;;
    boot_progress_system_run)      PCT=52; TXT=$(L "Starting system services" "启动系统服务") ;;
    boot_progress_preload_end)     PCT=48; TXT=$(L "Starting system services" "启动系统服务") ;;
    boot_progress_preload_start)   PCT=34; TXT=$(L "Loading common libraries" "加载常用类库") ;;
    boot_progress_start)           PCT=28; TXT=$(L "Starting Android" "启动 Android") ;;
    *)                             PCT=20; TXT=$(L "Starting Android core services" "正在启动 Android 内核服务") ;;
    esac
}

# The "elapsed" time on the splash advances every 5 s; while PackageManager optimizes (dexopt) apps, show which number and which app
# ("Running dexopt ... pkg=..." from PackageManager.DexOptimizer in logcat; only checked during the package manager phase, filtered to this one tag, cheap)
boot_tick() {
    type splash_tick >/dev/null 2>&1 || return 0
    if [ "${PCT:-0}" -ge 57 ] 2>/dev/null && [ "${PCT:-0}" -lt 86 ] 2>/dev/null; then
        dx=$($(vd_in) /system/bin/sh -c 'export PATH=/system/bin; logcat -d -s PackageManager.DexOptimizer 2>/dev/null' 2>/dev/null | grep "Running dexopt")
        if [ -n "$dx" ]; then
            dn=$(printf '%s\n' "$dx" | grep -c .); dp=$(printf '%s\n' "$dx" | tail -n 1 | sed -n 's/.* pkg=\([A-Za-z0-9._]*\).*/\1/p')
            echo "$(L "Optimizing app $dn · ${dp:-?}" "正在优化应用 第 $dn 个 · ${dp:-?}")" > $W/splash.dexopt
        fi
    fi
    splash_tick
}
boot_watch() {
    rm -f $W/splash.dexopt
    last=0; n=0; lastev=; forced=; es=0
    # TCG/older-PW5 boots are much slower than PW6 hardware; do not abort at 45 s.
    stall=${KFB_BOOT_TIMEOUT:-150}
    while [ $n -lt 180 ]; do
        n=$((n + 1))
        kill -0 "$P" 2>/dev/null || break
        # tail / sed run on the host side: the kindle32 system image's toybox has no working tail (measured on PW3: `tail -1` prints every line),
        # so ev was always the first event (preload_start) and progress stuck at 28-34%
        out=$($(vd_in) /system/bin/sh -c 'export PATH=/system/bin; logcat -b events -d 2>/dev/null | grep boot_progress; echo "BC=$(getprop sys.boot_completed)"' 2>/dev/null)
        done_flag=$(echo "$out" | sed -n 's/^BC=//p' | tail -n 1)
        ev=$(echo "$out" | grep boot_progress | tail -n 1 | sed "s/.* I \(boot_progress[a-z_]*\).*/\1/")
        case "$ev" in boot_progress*) ;; *) ev= ;; esac
        if [ "$done_flag" = 1 ]; then splash_update 100 "$(L "Boot complete" "启动完成")"; rm -f $W/boot.retry; break; fi
        # The home screen is already up (enable_screen) but sys.boot_completed never comes (3.0 kernel without SELinux + an old system image
        # without the property_service patch: init rejects every setprop). If still not complete 60 rounds after the screen came up, release the display instead of waiting.
        if [ "$ev" = boot_progress_enable_screen ] && [ -z "$forced" ]; then
            es=$((${es:-0} + 1))
            [ $es -ge 60 ] && { t "boot watch: screen enabled but sys.boot_completed never set: releasing the display"; rm -f $W/boot.retry; break; }
        fi
        boot_stage "$ev"
        # No boot_progress event yet: keep crawling, but never park at 27%
        # forever (the old clamp made a slow/quiet boot look frozen).
        [ -z "$ev" ] && { PCT=$((20 + n / 2)); [ $PCT -gt 45 ] && PCT=45; }
        [ "$PCT" -gt "$last" ] && { [ -n "$forced" ] || splash_update $PCT "$TXT"; last=$PCT; }
        # A quiet/slow boot must not leave the splash stuck forever. If we
        # still have no boot_completed and no late events after 120s, release
        # the display bridge so the user can see Android or the error screen.
        # Keep watching after releasing the screen: this used to break here, so the "stuck -> retry / back to Kindle" branch below was never reached
        # and a device that failed to boot sat on a blank screen with the Kindle UI paused, needing a forced reboot.
        if [ -z "$forced" ] && [ $n -ge 60 ] && [ $last -lt 60 ]; then
            splash_update 90 "$(L "Showing home screen" "正在显示桌面")"
            splash_end
            forced=1
            t "boot watch: forced splash end after ${n}s (last=$last%)"
        fi
        # Stuck in early boot (around 27%): go back to Kindle automatically and retry once; if it fails again, stay on Kindle instead of looping
        if [ $n -ge "$stall" ] && [ $last -lt 60 ]; then
            if [ -f $W/boot.retry ]; then
                t "boot stalled again at ${last}%: return to kindle"
                log_release
                sh $VD/boot/stop.sh >/dev/null 2>&1
            else
                touch $W/boot.retry
                t "boot stalled at ${last}% after ${n}s: retry"
                ( log_release; sh $VD/boot/stop.sh >/dev/null 2>&1; setsid sh $VD/boot/veradroid.sh home </dev/null >/tmp/vdretry.out 2>&1 & ) &
            fi
            return
        fi
        [ -n "$forced" ] || boot_tick
        sleep 2
    done
    [ -n "$forced" ] || splash_end
    t "boot watch: done after ${n}s (last=$last%)"
}
