# SPDX-License-Identifier: GPL-3.0-or-later
# Watchdog: checks every 10 seconds whether the container is still there. Launcher commands go through the FIFO in lib/cmd.sh (instant); only the old "command files" remain here as a fallback:
#   $X/ctl/exit return to Kindle   $X/ctl/stop shut down   $X/ctl/restart restart the system only   $X/ctl/diag save diagnostic logs
# Diagnostic logs: saved to Diagnostics/<time>/ in Android storage, without any book files
diag_save() {
    d=$SYS/data/media/0/Diagnostics/$(date +%Y%m%d-%H%M%S)
    mkdir -p $d && chmod 777 $SYS/data/media/0/Diagnostics $d 2>/dev/null
    {
        echo "VeraDroid diagnostics (Kobo)"
        date
        echo "model=$(cat $SYS/model 2>/dev/null)"
        echo "version=$(cat $SYS/version 2>/dev/null)"
        echo "firmware=$(kobo_firmware 2>/dev/null)"
        echo "mode=$(cat $W/mode 2>/dev/null || echo chroot)"
        echo "kernel=$(uname -a 2>/dev/null)"
        echo "cmdline=$(cat /proc/cmdline 2>/dev/null)"
        echo "soc=$(cat /proc/device-tree/compatible 2>/dev/null | tr '\0' ' ')"
        echo "fb=$(cat /sys/class/graphics/fb0/virtual_size 2>/dev/null)"
        echo "battery=$(kobo_batt_cap 2>/dev/null)"
    } > $d/README.txt 2>/dev/null
    cp $LOG $d/veradroid.log 2>/dev/null
    cp $W/epd.log $d/epd.log 2>/dev/null
    cp $W/input.log $d/input.log 2>/dev/null
    # Stop / install records are not in veradroid.log: in a user diagnostic, after an update it once "got stopped 10 s after start, then tapping start did nothing for 20 minutes",
    # and what stop.sh and the installer wrote at the time was not included
    tail -c 65536 /tmp/veradroid-stop.log > $d/stop.log 2>/dev/null
    # File names in the diagnostic bundle stay the same (veradroid-install.log etc.): if the new location veradroid/logs/ lacks one, take the copy old versions wrote in the root   (root-legacy: just the name in the diagnostic bundle)
    for f in install install-detail uninstall autoupdate fsck localupdate; do
        dsl=$VD/logs/$f.log
        [ -f "$dsl" ] && tail -c 65536 "$dsl" | tr '\r' '\n' | grep -av '下载中' > "$d/veradroid-$f.log" 2>/dev/null
    done
    ls -la $VD/apps $VD/update 2>/dev/null > $d/kobo-apps-folder.txt
    # Full host-side picture, not a 300-line tail.
    dmesg > $d/kobo-dmesg.txt 2>/dev/null
    cat /proc/last_kmsg > $d/kobo-last_kmsg.txt 2>/dev/null
    cat /proc/meminfo > $d/kobo-meminfo.txt 2>/dev/null
    cat /proc/loadavg > $d/kobo-loadavg.txt 2>/dev/null
    cat /proc/interrupts > $d/kobo-interrupts.txt 2>/dev/null
    cat /proc/diskstats > $d/kobo-diskstats.txt 2>/dev/null
    cat /proc/mounts > $d/kobo-mounts.txt 2>/dev/null
    ps > $d/kobo-ps.txt 2>/dev/null
    df -h > $d/kobo-df.txt 2>/dev/null
    free > $d/kobo-free.txt 2>/dev/null
    for f in version cmdline cpuinfo partitions filesystems modules devices buddyinfo vmstat zoneinfo slabinfo pagetypeinfo softirqs locks keys; do
        cat /proc/$f > $d/kobo-proc-$f.txt 2>/dev/null
    done
    cp -a /sys/fs/pstore "$d/kobo-pstore" 2>/dev/null || true
    for f in /var/log/messages /var/log/syslog; do
        [ -f "$f" ] && cp "$f" "$d/host-$(basename $f).txt" 2>/dev/null || true
    done
    # Android crash/ANR state is more useful than another summary dump.
    for x in anr tombstones system/dropbox log; do
        if [ -e "$SYS/data/$x" ]; then
            cp -a "$SYS/data/$x" "$d/android-$(echo $x | tr / -)" 2>/dev/null || true
        fi
    done
    if kill -0 "$P" 2>/dev/null && [ ! -f $W/frozen ]; then
        # Full Android state: all logcat buffers (main/system/crash/events/
        # kernel/radio), every dumpsys service, props, settings, network.
        adb_sh 'export PATH=/system/bin:/system/xbin; logcat -G 8M' >/dev/null 2>&1 || true
        adb_sh 'export PATH=/system/bin:/system/xbin; logcat -b all -d -v threadtime' > $d/android-logcat-all.txt 2>&1
        adb_sh 'export PATH=/system/bin:/system/xbin; logcat -b events -d -v threadtime' > $d/android-logcat-events.txt 2>&1
        adb_sh 'export PATH=/system/bin:/system/xbin; logcat -b crash -d -v threadtime' > $d/android-logcat-crash.txt 2>&1
        adb_sh 'export PATH=/system/bin:/system/xbin; getprop' > $d/android-getprop.txt 2>&1
        # Before boot completes (system_server won't start, binder down) every dumpsys / settings / pm only leaves a single line
        # "Aborted" (user diagnostic: dozens of 23-byte files). Logs and properties are already above; just note one line here.
        if ! grep -q '^\[sys.boot_completed\]: \[1\]' $d/android-getprop.txt 2>/dev/null; then
            echo "android has not finished booting: dumpsys skipped (see android-logcat-all.txt and android-tombstones)" > $d/android-NOT-BOOTED.txt
        else
            adb_sh 'export PATH=/system/bin:/system/xbin; dumpsys' > $d/android-dumpsys-all.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; dumpsys meminfo' > $d/android-meminfo.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; dumpsys activity activities' > $d/android-activities.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; dumpsys activity processes' > $d/android-processes.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; dumpsys window' > $d/android-window.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; dumpsys input' > $d/android-input.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; dumpsys battery' > $d/android-battery.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; dumpsys power' > $d/android-power.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; dumpsys connectivity' > $d/android-connectivity.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; dumpsys wifi' > $d/android-wifi.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; dumpsys display' > $d/android-display.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; dumpsys SurfaceFlinger' > $d/android-surfaceflinger.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; dumpsys package com.tencent.weread.eink' > $d/android-weread-package.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; settings list global' > $d/android-settings-global.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; settings list secure' > $d/android-settings-secure.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; ip addr' > $d/android-ip.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; netstat -tunlp' > $d/android-netstat.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; top -n 1 -d 1 -m 40' > $d/android-top.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; top -H -n 1 -d 1 -m 60' > $d/android-top-threads.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; ps -A -o USER,PID,PPID,VSZ,RSS,STAT,NAME' > $d/android-ps-all.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; dumpsys -l' > $d/android-dumpsys-list.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; dumpsys cpuinfo' > $d/android-cpuinfo.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; dumpsys meminfo -a' > $d/android-meminfo-all.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; dumpsys procstats --hours 6' > $d/android-procstats.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; dumpsys batterystats --charged' > $d/android-batterystats.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; dumpsys alarm' > $d/android-alarm.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; dumpsys jobscheduler' > $d/android-jobscheduler.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; dumpsys package' > $d/android-package-all.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; dumpsys activity top' > $d/android-activity-top.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; dumpsys gfxinfo com.veradroid.home' > $d/android-gfx-home.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; dumpsys gfxinfo com.tencent.weread.eink' > $d/android-gfx-weread.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; dumpsys media.audio_flinger' > $d/android-audio.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; dumpsys thermalservice' > $d/android-thermal.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; dumpsys sensorservice' > $d/android-sensors.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; dumpsys deviceidle' > $d/android-deviceidle.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; dumpsys usagestats' > $d/android-usagestats.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; dumpsys diskstats' > $d/android-diskstats.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; df -h' > $d/android-df.txt 2>&1
            adb_sh 'export PATH=/system/bin:/system/xbin; mount' > $d/android-mounts.txt 2>&1
        fi
    fi
    t "diagnostics saved: $d"
}

# Return to Kobo: by default Kobo stops completely to release the mounts for USB storage.
do_exit() {
    settings_load
    t "return to kobo requested"
    if [ "$RETURN_MODE" = freeze ] && [ -d $FZ ]; then
        touch $X/ctl/sleep
        type appprof_density_reset >/dev/null 2>&1 && appprof_density_reset
        if android_freeze; then
            touch $W/frozen
            cpu_gov_restore 2>/dev/null || true
            input_release
            wifi_ps_restore 2>/dev/null || true
            for f in sleep lipc guard watchdog; do kill $(cat $W/$f.pid 2>/dev/null) 2>/dev/null; done
            type usb_watch_stop >/dev/null 2>&1 && usb_watch_stop
            framework_start
            userstore_check freeze
            t "frozen, kobo ui back"
            exit 0
        fi
        t "freeze failed, stopping"
    fi
    log_release; sh $VD/boot/stop.sh >/dev/null 2>&1
    exit 0
}
# Before calling stop.sh, move our own output off veradroid.log on the system disk: stop.sh doesn't kill the process that called it,
# and this open file would keep the loop system disk from unmounting.
log_release() { t "releasing the log on the system image (stop follows)"; exec >>/tmp/veradroid-stop.log 2>&1; }
do_stop() {
    t "stop requested (pid $$ ppid $PPID watchdog=$(cat $W/watchdog.pid 2>/dev/null) cmd=$(cat $W/cmd.pid 2>/dev/null))"
    if [ -f "$VD/debugstop" ]; then
        mkdir -p "$VD/logs" 2>/dev/null
        ps > "$VD/logs/ps-at-stop.txt" 2>&1 || true
        ls -la "$X/ctl" > "$VD/logs/ctl-at-stop.txt" 2>&1 || true
        tail -n 80 /tmp/veradroid-actions.log > "$VD/logs/actions-at-stop.txt" 2>/dev/null || true
        cp "$W/input.log" "$VD/logs/input-at-stop.log" 2>/dev/null || true
        cp "$W/input.err" "$VD/logs/input-err-at-stop.txt" 2>/dev/null || true
        cp "$W/epd.log" "$VD/logs/epd-at-stop.log" 2>/dev/null || true
        if type adb_sh >/dev/null 2>&1; then
            t "capturing android state before stop"
            adb_sh 'export PATH=/system/bin:/system/xbin; logcat -b all -d -v threadtime' > "$VD/logs/android-logcat-at-stop.txt" 2>&1 || true
            adb_sh 'ps' > "$VD/logs/android-ps-at-stop.txt" 2>&1 || true
            adb_sh 'dumpsys activity activities' > "$VD/logs/android-activities-at-stop.txt" 2>&1 || true
            adb_sh 'dumpsys window windows' > "$VD/logs/android-window-at-stop.txt" 2>&1 || true
        fi
    fi
    log_release; sh $VD/boot/stop.sh >/dev/null 2>&1; exit 0
}
do_restart() {
    t "restart requested"; touch $W/restarting
    log_release; sh $VD/boot/stop.sh >/dev/null 2>&1
    sh $VD/boot/veradroid.sh </dev/null >/dev/null 2>&1 &
    exit 0
}
do_reboot() {
    t "device reboot requested"; touch "$W/restarting"
    log_release; sh "$VD/boot/stop.sh" >/dev/null 2>&1
    sync
    /sbin/reboot 2>/dev/null || reboot
    exit 0
}
do_poweroff() {
    t "device poweroff requested"; touch "$W/restarting"
    log_release; sh "$VD/boot/stop.sh" >/dev/null 2>&1
    kobo_light_set 0 2>/dev/null || true
    sync
    /sbin/poweroff 2>/dev/null || poweroff
    exit 0
}

# /tmp tmpfs log limit: the display bridge writes a line per refresh; over the limit, keep the second half
log_cap() {   # log_cap <file> <bytes>
    sz=$(wc -c < "$1" 2>/dev/null || echo 0)
    [ "$sz" -gt "$2" ] 2>/dev/null || return 0
    tail -c $(($2 / 2)) "$1" > "$1.tmp" 2>/dev/null && cat "$1.tmp" > "$1"; rm -f "$1.tmp"
}
# Kobo has no Kindle fastmetrics telemetry directory; keep an empty hook for watchdog compatibility
var_guard() { return 0; }

helpers_supervise() {
    if [ -x "$VD/bin/veradroid-epd" ] && [ -f $W/epd.pid ] && ! alive $W/epd.pid; then
        n=$(cat $W/epd.restarts 2>/dev/null || echo 0)
        if [ "$n" -lt 3 ]; then
            echo $((n + 1)) > $W/epd.restarts
            t "display bridge (pid $(cat $W/epd.pid)) gone, restarting it ($((n + 1))/3); last log: $(tail -n 2 $W/epd.log 2>/dev/null | tr '\n' ' ')"
            cp $W/epd.log $W/epd.log.crashed 2>/dev/null
            display_start; epd_send REDRAW
        fi
    fi
    if [ -f $W/input.pid ] && ! alive $W/input.pid && [ ! -f $W/frozen ]; then
        n=$(cat $W/input.restarts 2>/dev/null || echo 0)
        if [ "$n" -lt 3 ]; then
            echo $((n + 1)) > $W/input.restarts
            t "touch front end (pid $(cat $W/input.pid)) gone, restarting it ($((n + 1))/3); last log: $(tail -n 2 $W/input.log 2>/dev/null | tr '\n' ' ')"
            cp $W/input.log $W/input.log.crashed 2>/dev/null
            if input_touch_start; then
                # /dev/input/event0, event1 inside the container were bound in at boot; Android's EventHub deletes them when the old device hangs up,
                # and only reopens when a new file appears in the directory (inotify). Create two new nodes in the container's /dev/input with the new device numbers
                ci=/proc/$(cat $W/pid 2>/dev/null)/root/dev/input   # The container's own /dev (tmpfs in the mount namespace); the host's $R/dev can't see it
                rm -f $ci/event1[0-9] 2>/dev/null
                k=0; for d in $KFB_TOUCH $KFB_KEYS_VIRT; do
                    dn=$(cat /sys/class/input/${d##*/}/dev 2>/dev/null)
                    [ -n "$dn" ] && mknod -m 666 $ci/event1$((n * 2 + k)) c ${dn%%:*} ${dn##*:} 2>/dev/null   # Must be 666 on creation: EventHub opens it as soon as inotify fires; chmod one step later is Permission denied
                    k=$((k + 1))
                done
                t "touch front end restarted: $KFB_TOUCH / $KFB_KEYS_VIRT handed to android as $(ls $ci | grep '^event1[0-9]' | tr '\n' ' ')"
            else t "touch front end: restart failed"; fi
        fi
    fi
}

# Watchdog self-guard: restarts watchdog up to 5 times if killed/crashed while Android is awake.
wd_guard() {
    wg_n=0
    while :; do
        sleep ${WD_GUARD_S:-30}
        kill -0 "$P" 2>/dev/null || break
        [ -f $W/frozen ] || [ -f $W/restarting ] && break
        wg_s=$(cat /tmp/veradroid-stop.pid 2>/dev/null); [ -n "$wg_s" ] && kill -0 "$wg_s" 2>/dev/null && break
        alive $W/watchdog.pid && continue
        [ $wg_n -ge 5 ] && { t "guard: watchdog gone again after $wg_n restarts, giving up"; break; }
        wg_n=$((wg_n + 1))
        t "guard: watchdog (pid $(cat $W/watchdog.pid 2>/dev/null)) is gone, restarting it ($wg_n/5)"
        watchdog &
        echo $! > $W/watchdog.pid
    done
}

# Battery uevent poke: after vdnocap strips CAP_WAKE_ALARM from healthd, healthd stops arming
# 10-min CLOCK_BOOTTIME_ALARM wakeups and relies solely on uevents. Poke change every 60s while
# awake (and right after thaw) so Android's BatteryService stays fresh without wakeup alarms.
bat_poke_tick() {
    bp_now=$(cut -d. -f1 ${BAT_UPTIME:-/proc/uptime})
    [ $((bp_now - ${BAT_POKE_T:-0})) -ge ${BAT_POKE_S:-60} ] || return 0
    BAT_POKE_T=$bp_now
    for bp_d in ${BAT_PS_DIR:-/sys/class/power_supply}/*; do
        [ "$(cat $bp_d/type 2>/dev/null)" = Battery ] && [ -w $bp_d/uevent ] && echo change > $bp_d/uevent 2>/dev/null
    done
    return 0
}

# Protect tiny host daemon processes from being picked by OOM/LMK alongside Android foreground apps.
host_oom_protect() {
    [ -n "${HOST_OOM_ADJ--800}" ] || return 0
    for ho_n in cmd watchdog guard sleep input epd; do
        ho_p=$(cat $W/$ho_n.pid 2>/dev/null)
        case "$ho_p" in ''|*[!0-9]*) continue ;; esac
        [ "$(cat /proc/$ho_p/oom_score_adj 2>/dev/null)" = "${HOST_OOM_ADJ--800}" ] || echo "${HOST_OOM_ADJ--800}" > /proc/$ho_p/oom_score_adj 2>/dev/null
    done
    return 0
}

# Low-frequency performance snapshot (one group of lines every 5 minutes, logs/perf.log): CPU frequency, load, memory, zram, foreground app, top.
# Only writes a file, takes part in no decision; used to find "where it stalls" on the real device.
perf_snapshot() {
    pf="$VD/logs/perf.log"
    mkdir -p "$VD/logs" 2>/dev/null || true
    [ -f "$pf" ] && [ "$(wc -c < "$pf" 2>/dev/null || echo 0)" -gt 262144 ] && mv -f "$pf" "$pf.1" 2>/dev/null || true
    {
        echo "=== $(date '+%F %T') up=$(cut -d. -f1 /proc/uptime) fg=$(cat $X/fg 2>/dev/null)"
        echo "load $(cut -d' ' -f1-3 /proc/loadavg)"
        for c in /sys/devices/system/cpu/cpu[0-9]*; do
            [ -d "$c/cpufreq" ] || continue
            echo "cpu${c##*cpu} cur=$(cat "$c/cpufreq/scaling_cur_freq" 2>/dev/null) min=$(cat "$c/cpufreq/scaling_min_freq" 2>/dev/null) max=$(cat "$c/cpufreq/scaling_max_freq" 2>/dev/null) gov=$(cat "$c/cpufreq/scaling_governor" 2>/dev/null)"
        done
        # Accumulated time per frequency (kHz time*10ms): tells whether the CPU sits at the top frequency all the time
        _tis=/sys/devices/system/cpu/cpu0/cpufreq/stats/time_in_state
        [ -r "$_tis" ] && echo "time_in_state $(tr '\n' ' ' < "$_tis")"
        awk '/^(MemTotal|MemFree|MemAvailable|Cached|SwapTotal|SwapFree):/{printf "%s=%dMB ", substr($1,1,length($1)-1), int($2/1024)} END{print ""}' /proc/meminfo
        [ -r /sys/block/zram0/mm_stat ] && echo "zram algo=$(cat /sys/block/zram0/comp_algorithm 2>/dev/null) $(cat /sys/block/zram0/mm_stat)"
        awk '/^(Dirty|Writeback|SwapCached|Active\(file\)|Inactive\(file\)):/{printf "%s=%dMB ", substr($1,1,length($1)-1), int($2/1024)} END{print ""}' /proc/meminfo
        [ -f /proc/pressure/cpu ] && cat /proc/pressure/cpu 2>/dev/null
        _d=0; for _f in /proc/[0-9]*/stat; do
            _st=$(awk '{ sub(/^[^)]*\) /,""); print $1 }' "$_f" 2>/dev/null)
            [ "$_st" = "D" ] && _d=$((_d + 1))
        done
        echo "dstate=$_d compile_queue=$(wc -l < $W/compile.queue 2>/dev/null || echo 0) dex2oat=$(pidof dex2oat 2>/dev/null | wc -w)"
        top -n 2 -d 2 2>/dev/null | sed -n '/^Mem:/,$p' | tail -n 14
        # WeRead's AOT filter (interpret-only = not compiled, keeps interpreting)
        od=$(ls $SYS/data/app/com.tencent.weread.eink-*/oat/arm/base.odex 2>/dev/null | head -n 1)
        [ -n "$od" ] && echo "weread odex=$(du -h "$od" 2>/dev/null | cut -f1) filter=$(dd if="$od" bs=4096 count=4 2>/dev/null | tr '\0' '\n' | sed -n '/^compiler-filter$/{n;p;q;}')"
        echo
    } >> "$pf" 2>/dev/null
}

# ---------------------------------------------------------------- Performance / WeRead log
# One line per minute: foreground, free memory, zram, load, iowait, WeRead's RSS/swap/adj/CPU.
# When the WeRead process disappears or changes pid (killed / crashed / restarted), copy the LMK, ANR and kernel OOM state at that moment into logs/weread.log.
perf_minute() {
    [ -f "$W/booted" ] || return 0
    _now=$(cut -d. -f1 /proc/uptime 2>/dev/null || echo 0)
    _last=$(cat "$W/perf.min.ts" 2>/dev/null || echo 0)
    case "$_last" in ''|*[!0-9]*) _last=0 ;; esac
    [ $((_now - _last)) -ge "${DIAG_PERF_MINUTE_S:-600}" ] || return 0
    _pwin=$((_now - _last)); [ "$_pwin" -gt 0 ] && [ "$_last" -gt 0 ] || _pwin=60
    echo "$_now" > "$W/perf.min.ts"
    _fg=$(cat "$X/fg" 2>/dev/null)
    _av=$(awk '/^MemAvailable:/{printf "%d", $2/1024}' /proc/meminfo 2>/dev/null)
    _sw=$(awk '/^SwapFree:/{f=$2} /^SwapTotal:/{t=$2} END{printf "%d/%d", (t-f)/1024, t/1024}' /proc/meminfo 2>/dev/null)
    _zr=$(awk '{printf "%d/%d", $1/1048576, $2/1048576}' /sys/block/zram0/mm_stat 2>/dev/null)
    _load=$(cut -d' ' -f1-3 /proc/loadavg 2>/dev/null)
    _io=$(awk '/^cpu /{print $6, $2+$3+$4+$5+$6+$7+$8+$9+$10+$11}' /proc/stat 2>/dev/null)
    _iop=
    if [ -n "$_io" ]; then
        set -- $_io
        _li=$(cat "$W/perf.io" 2>/dev/null | cut -d' ' -f1)
        _lt=$(cat "$W/perf.io" 2>/dev/null | cut -d' ' -f2)
        echo "$1 $2" > "$W/perf.io"
        case "$_li" in ''|*[!0-9]*) ;; *)
            _dt=$(( $2 - _lt )); _di=$(( $1 - _li ))
            [ "$_dt" -gt 0 ] && _iop=$(( _di * 100 / _dt )) ;;
        esac
    fi
    _wp=$(pidof com.tencent.weread.eink 2>/dev/null | awk '{print $1}')
    _w=
    if [ -n "$_wp" ] && [ -r "/proc/$_wp/status" ]; then
        _rss=$(awk '/^VmRSS:/{print int($2/1024)}' "/proc/$_wp/status" 2>/dev/null)
        _wsw=$(awk '/^VmSwap:/{print int($2/1024)}' "/proc/$_wp/status" 2>/dev/null)
        _adj=$(cat "/proc/$_wp/oom_score_adj" 2>/dev/null)
        _st=$(awk '{print $14+$15}' "/proc/$_wp/stat" 2>/dev/null)
        _wc=$(cat "$W/weread.cpu" 2>/dev/null)
        _wcpu=
        case "$_wc" in ''|*[!0-9]*) ;; *)
            _d=$(( _st - _wc ))
            [ "$_d" -ge 0 ] && _wcpu=$(( _d * 100 / 100 / _pwin )) ;;   # sampling window in seconds, HZ=100
        esac
        echo "${_st:-0}" > "$W/weread.cpu"
        _w="weread pid=$_wp rss=${_rss:-?}M swap=${_wsw:-?}M adj=${_adj:-?}${_wcpu:+ cpu=$_wcpu%}"
    fi
    echo "$(date '+%F %T') fg=${_fg:-?} avail=${_av:-?}M swap=${_sw:-?}M zram=${_zr:-?} load=${_load:-?}${_iop:+ iowait=$_iop%} ${_w}" >> "$VD/logs/perf.log" 2>/dev/null
    _l1=$(cut -d' ' -f1 /proc/loadavg 2>/dev/null)
    case "$_l1" in ''|*[!0-9.]*) _l1=0 ;; esac
    awk -v v="$_l1" 'BEGIN { exit !(v >= 8) }' 2>/dev/null && type cpu_snapshot >/dev/null 2>&1 && cpu_snapshot
}

# ANR state: the traces in /data/anr/ are the only direct evidence of "where the main thread is stuck" (logcat has only a one-line reason).
# Copy once after WeRead is killed by ANR and once at every start, so the next ANR doesn't overwrite it.
anr_collect() {
    mkdir -p "$VD/logs" 2>/dev/null || return 0
    _i=0
    for _f in $(ls -t "$SYS"/data/anr/* 2>/dev/null | head -n 3); do
        [ -f "$_f" ] || continue
        _i=$((_i + 1))
        _ts=$(stat -c %Y "$_f" 2>/dev/null || date +%s)
        _out="$VD/logs/anr-$_ts-$_i.txt"
        [ -f "$_out" ] && continue
        dd if="$_f" bs=3000000 count=1 > "$_out" 2>/dev/null || true
        t "anr: saved ${_f##*/} -> ${_out##*/} ($(wc -c < "$_out" 2>/dev/null) bytes)"
    done
    ls -t "$VD"/logs/anr-*.txt 2>/dev/null | tail -n +7 2>/dev/null | while read -r _o; do rm -f "$_o"; done
}

# While WeRead is in the foreground, one line every 20 seconds: thread states of the main process / :seg, wchan (what it waits on), adj, nice, free memory, load.
# Looking back at these lines after an ANR kill tells apart "can't get CPU / waiting on binder / waiting on IO / waiting on a lock".
weread_health() {
    [ "$(cat "$X/fg" 2>/dev/null)" = "com.tencent.weread.eink" ] || return 0
    # Power saving: one line every 5 minutes by default (used to be every 20 s, constantly waking the CPU and writing FAT while reading)
    _whn=$(cut -d. -f1 /proc/uptime 2>/dev/null || echo 0)
    _whl=$(cat "$W/weread.health.ts" 2>/dev/null || echo 0)
    case "$_whl" in ''|*[!0-9]*) _whl=0 ;; esac
    [ $((_whn - _whl)) -ge "${DIAG_WEREAD_HEALTH_S:-300}" ] || return 0
    echo "$_whn" > "$W/weread.health.ts"
    _f="$VD/logs/weread-health.log"
    [ -f "$_f" ] && [ "$(wc -c < "$_f" 2>/dev/null || echo 0)" -gt 262144 ] && mv -f "$_f" "$_f.1" 2>/dev/null || true
    _mp=$(pidof com.tencent.weread.eink 2>/dev/null | awk '{print $1}')
    _sp=$(pidof 'com.tencent.weread.eink:seg' 2>/dev/null | awk '{print $1}')
    if [ -z "$_mp" ] || [ -z "$_sp" ]; then   # Scan again when the host's pidof doesn't recognise long names containing ':'
        for _d in /proc/[0-9]*; do
            { read -r _cm < "$_d/cmdline"; } 2>/dev/null || continue
            case "$_cm" in
                com.tencent.weread.eink) [ -n "$_mp" ] || _mp=${_d#/proc/} ;;
                com.tencent.weread.eink:seg) [ -n "$_sp" ] || _sp=${_d#/proc/} ;;
            esac
            [ -n "$_mp" ] && [ -n "$_sp" ] && break
        done
    fi
    _one() {
        [ -n "$1" ] && [ -d "/proc/$1" ] || { echo "gone"; return; }
        _st=$(awk '{print $3}' "/proc/$1/stat" 2>/dev/null)
        _wc=$(cat "/proc/$1/wchan" 2>/dev/null)
        _ad=$(cat "/proc/$1/oom_score_adj" 2>/dev/null)
        _ni=$(awk '{print $19}' "/proc/$1/stat" 2>/dev/null)
        echo "state=${_st:-?} wchan=${_wc:-?} adj=${_ad:-?} nice=${_ni:-?}"
    }
    echo "$(date '+%F %T') main=${_mp:-none} $(_one "$_mp") | seg=${_sp:-none} $(_one "$_sp") | avail=$(awk '/^MemAvailable:/{printf "%d", $2/1024}' /proc/meminfo 2>/dev/null)M load=$(cut -d' ' -f1-3 /proc/loadavg 2>/dev/null)" >> "$_f" 2>/dev/null
}

# ANR of any app: when a new trace appears in /data/anr, copy it and grab the ANR CPU usage block from logcat
# (which process, how much CPU, who competes; also pinpoints apps other than WeRead, e.g. Duokan :eink).
anr_watch() {
    [ -d "$SYS/data/anr" ] || return 0
    _new=$(ls -t "$SYS"/data/anr/* 2>/dev/null | head -n 1)
    [ -n "$_new" ] || return 0
    _sig=$(stat -c '%Y %s' "$_new" 2>/dev/null)
    [ -n "$_sig" ] || return 0
    [ "$_sig" = "$(cat "$W/anr.sig" 2>/dev/null)" ] && return 0
    echo "$_sig" > "$W/anr.sig"
    anr_collect 2>/dev/null || true
    _f="$VD/logs/app-anr.log"
    [ -f "$_f" ] && [ "$(wc -c < "$_f" 2>/dev/null || echo 0)" -gt 524288 ] && mv -f "$_f" "$_f.1" 2>/dev/null || true
    {
        echo "=== $(date '+%F %T') ANR trace ${_new##*/} ($_sig)"
        adb_sh 'logcat -b events -d -t 400' 2>/dev/null | tr -d '\r' | grep -a -E 'am_anr|am_kill|am_proc_died' | tail -n 24
        echo "--- CPU usage block"
        adb_sh 'logcat -d -b system -t 4000' 2>/dev/null | tr -d '\r' | grep -a -A 60 'ANR in ' | tail -n 240
    } >> "$_f" 2>/dev/null
    t "anr: new trace ${_new##*/} captured"
}

# Under high load (>8), diff per-process CPU via /proc once (2 s window), and list processes in D state (stuck on IO) with wchan.
# Only called from perf_minute (once per 60 s); doesn't depend on top, and still shows on 2-core models who hogs the CPU / who is stuck on IO.
cpu_snapshot() {
    _cs1="$W/cpu1.$$"; _cs2="$W/cpu2.$$"
    awk '{
        line=$0
        comm=line; sub(/^.*\(/,"",comm); sub(/\).*$/,"",comm); gsub(/[ \t]/,"_",comm)
        rest=line; sub(/^.*\) /,"",rest); split(rest,f," ")
        print $1 "\t" comm "\t" f[1] "\t" f[12] "\t" f[13]
    }' /proc/[0-9]*/stat 2>/dev/null > "$_cs1"
    sleep 2
    awk '{
        line=$0
        comm=line; sub(/^.*\(/,"",comm); sub(/\).*$/,"",comm); gsub(/[ \t]/,"_",comm)
        rest=line; sub(/^.*\) /,"",rest); split(rest,f," ")
        print $1 "\t" comm "\t" f[1] "\t" f[12] "\t" f[13]
    }' /proc/[0-9]*/stat 2>/dev/null > "$_cs2"
    _f="$VD/logs/load.log"
    [ -f "$_f" ] && [ "$(wc -c < "$_f" 2>/dev/null || echo 0)" -gt 262144 ] && mv -f "$_f" "$_f.1" 2>/dev/null || true
    {
        echo "=== $(date '+%F %T') load=$(cut -d' ' -f1-3 /proc/loadavg 2>/dev/null) avail=$(awk '/^MemAvailable:/{printf "%d",$2/1024}' /proc/meminfo 2>/dev/null)M"
        awk -F'\t' 'NR==FNR { u[$1]=$4; s[$1]=$5; next }
            { d=($4-u[$1])+($5-s[$1]); if (d > 0) printf "%s %s %s %.1f\n", $1, $2, $3, d/2 }' "$_cs1" "$_cs2"             | sort -k4 -nr | head -n 12 | while read -r _p _c _st _pc; do
                printf "  cpu=%5s%% pid=%-6s state=%s %s\n" "$_pc" "$_p" "$_st" "$_c"
            done
        _d=0
        for _p in $(awk -F'\t' '$3=="D" { print $1 }' "$_cs2" 2>/dev/null | head -n 12); do
            _c=$(awk -F'\t' -v p="$_p" '$1==p {print $2; exit}' "$_cs2" 2>/dev/null)
            printf "  D pid=%-6s %-20s wchan=%s\n" "$_p" "$_c" "$(cat /proc/$_p/wchan 2>/dev/null)"
            _d=$((_d + 1))
        done
        echo "  D-state=$_d"
    } >> "$_f" 2>/dev/null
    rm -f "$_cs1" "$_cs2"
}

weread_events() { # $1 = old pid  $2 = new pid (empty = gone)
    f="$VD/logs/weread.log"
    mkdir -p "$VD/logs" 2>/dev/null || true
    [ -f "$f" ] && [ "$(wc -c < "$f" 2>/dev/null || echo 0)" -gt 524288 ] && mv -f "$f" "$f.1" 2>/dev/null || true
    {
        echo "=== $(date '+%F %T') weread ${1:-?} -> ${2:-gone} ==="
        awk '/^(MemTotal|MemAvailable|SwapTotal|SwapFree):/{printf "%s=%dMB ", substr($1,1,length($1)-1), int($2/1024)} END{print ""}' /proc/meminfo
        [ -r /sys/block/zram0/mm_stat ] && echo "zram $(cat /sys/block/zram0/mm_stat)"
        echo "--- events"
        adb_sh 'logcat -b events -d -t 600' 2>/dev/null | tr -d '\r' \
            | grep -a -E 'am_kill|am_proc_died|am_anr|am_crash|am_low_memory|am_pss' | tail -n 40
        echo "--- kernel"
        dmesg 2>/dev/null | grep -i -E 'lowmemorykiller|oom|killed process|out of memory' | tail -n 20
        echo "--- crash buffer"
        adb_sh 'logcat -d -b crash -t 300' 2>/dev/null | tr -d '\r' | tail -n 60
        echo "--- anr trace"
        anr_collect 2>/dev/null || true
        _an=$(ls -t "$VD"/logs/anr-*.txt 2>/dev/null | head -n 1)
        [ -n "$_an" ] && echo "latest=${_an##*/}"
        echo "--- anr logcat (CPU usage block)"
        adb_sh 'logcat -d -b system -t 4000' 2>/dev/null | tr -d '\r' | grep -a -A 60 'ANR in ' | tail -n 240
        echo
    } >> "$f" 2>/dev/null
}

weread_watch() {
    _wp=$(pidof com.tencent.weread.eink 2>/dev/null | awk '{print $1}')
    _old=$(cat "$W/weread.pid" 2>/dev/null)
    case "$_old" in ''|*[!0-9]*) _old= ;; esac
    if [ "$_wp" != "$_old" ]; then
        # Only record when it really ran before or has just come up (the first start is recorded too, for comparison)
        [ -n "$_old" ] || [ -n "$_wp" ] && ( weread_events "$_old" "$_wp" ) </dev/null >>"$LOG" 2>&1 &
        [ -n "$_wp" ] && echo "$_wp" > "$W/weread.pid" || rm -f "$W/weread.pid"
    fi
}

dump_android_crash() {  # $1 = old pid, $2 = new pid
    f="$VD/logs/android-crash.log"
    mkdir -p "$VD/logs" 2>/dev/null || true
    [ -f "$f" ] && [ "$(wc -c < "$f" 2>/dev/null || echo 0)" -gt 524288 ] && mv -f "$f" "$f.1" 2>/dev/null || true
    {
        echo "=== $(date '+%F %T') system_server $1 -> $2 ==="
        adb_sh 'logcat -d -b crash -t 400' 2>/dev/null | tr -d '\r' | tail -n 120
        adb_sh 'logcat -d -b system -t 4000' 2>/dev/null | tr -d '\r' \
            | grep -a -i -E 'watchdog killing|watchdog.*overdue|fatal exception|anr in |lowmemorykiller|lmkd.*kill|system_server.*crash' | tail -n 80
        echo
    } >> "$f" 2>/dev/null
}

watchdog() {
    # PERF: poll every 60s while frozen to cut host wakeups. FIFO cmd.sh still handles UI.
    # MEM: re-apply kernel LMK each tick (lab126 can reset minfree).
    last_st_bat=
    last_st_chg=
    last_st_ip=
    while :; do
        if [ -f $W/saver_frozen ] || [ -f $W/frozen ]; then sleep_for=60; else sleep_for=20; fi
        sleep $sleep_for
        kill -0 $P 2>/dev/null || { t "system exited"; log_release; sh $VD/boot/stop.sh >/dev/null 2>&1; break; }
        lmk_kernel_tune 2>/dev/null || true
        host_oom_protect
        var_guard
        log_cap $W/epd.log 262144; log_cap $W/input.log 131072; log_cap $W/input.err 65536
        if [ ! -f $W/saver_frozen ] && [ ! -f $W/frozen ]; then
            # Command listener gone (FIFO can't be created, killed): the launcher's "Return to Kindle", settings and gestures all stop responding, only a Kindle restart helps. Start a new one.
            alive $W/cmd.pid || { t "cmd listener gone, restarting it"; cmd_listen & echo $! > $W/cmd.pid; }
            alive $W/sleep.pid || { t "sleep_watch gone, restarting it"; sleep_watch & echo $! > $W/sleep.pid; }
            # Display bridge / touch front end gone (crashed, OOM-killed): nobody handled this before; the screen froze on the last frame forever or Android never got touch again,
            # only a Kindle restart helped. Start a new one (at most 3 times each per boot; more means the program itself can't start, left for diagnostics).
            helpers_supervise
            # After a system_server restart (soft restart after a Watchdog kill), ActivityManager writes the lmkd thresholds back to the stock large-screen phone profile,
            # and on 512 MB models WeRead in the foreground gets killed over and over again (user diagnostic). Set them again whenever the pid changes.
            ss=$(pidof system_server 2>/dev/null | cut -d' ' -f1)
            if [ -n "$ss" ] && [ "$ss" != "$(cat $W/ss.pid 2>/dev/null)" ]; then
                if [ -f $W/ss.pid ] && [ -f $W/booted ]; then
                    t "system_server restarted ($(cat $W/ss.pid) -> $ss): re-tuning lmkd"
                    # Keep a copy of Android's crash / Watchdog records, to find out "why it soft-restarted again"
                    ( dump_android_crash "$(cat $W/ss.pid 2>/dev/null)" "$ss" ) </dev/null >>"$LOG" 2>&1 &
                    ( sleep 20; lmk_tune; i=0; while [ $i -lt 30 ] && [ "$(adb_sh 'getprop sys.boot_completed' 2>/dev/null | tr -d '\r\n')" != 1 ]; do sleep 5; i=$((i+1)); done; trust_unlock ) &
                fi
                echo "$ss" > $W/ss.pid
            fi
        fi
        [ -f $W/saver_frozen ] || [ -f $W/frozen ] || { [ -f $X/ctl/settings.new ] && settings_apply; }
        # Wi-Fi power saving (network.sh), queued pre-compilation of newly installed / updated apps (compile.sh), battery log (energy.sh)
        if [ ! -f $W/saver_frozen ] && [ ! -f $W/frozen ]; then
            type wifi_ps_tick >/dev/null 2>&1 && wifi_ps_tick
            [ -f $W/booted ] && type bgnice_tick >/dev/null 2>&1 && bgnice_tick     # Lower the priority of background apps (bgnice.sh)
            type anr_watch >/dev/null 2>&1 && anr_watch
            type weread_health >/dev/null 2>&1 && weread_health
            type weread_watch >/dev/null 2>&1 && weread_watch
            type perf_minute >/dev/null 2>&1 && perf_minute
            [ -f $W/booted ] && type compile_watch >/dev/null 2>&1 && compile_watch
            cur_st_bat=$(kobo_battery 2>/dev/null)
            kobo_is_charging && cur_st_chg=1 || cur_st_chg=0
            kobo_status_led_sync
            cur_st_ip=$(kobo_wifi_ip 2>/dev/null)
            if [ "$cur_st_bat" != "$last_st_bat" ] || [ "$cur_st_chg" != "$last_st_chg" ] || [ "$cur_st_ip" != "$last_st_ip" ]; then
                last_st_bat=$cur_st_bat; last_st_chg=$cur_st_chg; last_st_ip=$cur_st_ip
                type status_write >/dev/null 2>&1 && status_write 2>/dev/null || true
            fi
        fi
        type bat_log >/dev/null 2>&1 && bat_log
        # Bottom-edge swipe up: the running gesture config may still be old (only rewritten at boot / on settings change); fix it directly here so it takes effect without a restart
        if [ -f $W/gestures ] && grep -q '^G_BACK_REVEAL=1' $W/gestures 2>/dev/null; then
            sed -i 's/^G_BACK_REVEAL=.*/G_BACK_REVEAL=0/' $W/gestures 2>/dev/null
            cp -f $W/gestures "$VD/logs/gestures.txt" 2>/dev/null || true
            t "gestures: forced G_BACK_REVEAL=0 (bottom swipe returns directly)"
        fi
        # Gesture diagnostics: copy new "swipe up / back button" events from input.log into the main log (to debug "swipe up shows no back button")
        if [ -f $W/input.log ]; then
            _isz=$(wc -c < $W/input.log 2>/dev/null || echo 0)
            _ioff=$(cat $W/input.log.off 2>/dev/null || echo 0)
            case "$_ioff" in ''|*[!0-9]*) _ioff=0 ;; esac
            [ "$_isz" -lt "$_ioff" ] && _ioff=0
            if [ "$_isz" -gt "$_ioff" ]; then
                tail -c +$((_ioff + 1)) $W/input.log 2>/dev/null | grep -a -E 'edge swipe|back button|edge thirds|gconf:|top edge|bottom edge' | tail -n 6 | while IFS= read -r _il; do t "input: $_il"; done
                echo "$_isz" > $W/input.log.off
            fi
        fi
        if [ -f $W/booted ] && [ ! -f $W/frozen ] && [ ! -f $W/saver_frozen ]; then
            _now=$(cut -d. -f1 /proc/uptime 2>/dev/null || echo 0)
            _last=$(cat $W/perf.ts 2>/dev/null || echo 0)
            case "$_last" in ''|*[!0-9]*) _last=0 ;; esac
            if [ $((_now - _last)) -ge "${DIAG_PERF_SNAPSHOT_S:-3600}" ]; then
                echo "$_now" > $W/perf.ts
                perf_snapshot
            fi
        fi
        if [ -f $W/saver_frozen ] || [ -f $W/frozen ]; then BAT_POKE_T=0; else bat_poke_tick; fi
        # Auto-grow the system disk when it is nearly full (storage.sh). Not while frozen.
        [ -f $W/saver_frozen ] || [ -f $W/frozen ] || { type st_auto_tick >/dev/null 2>&1 && st_auto_tick; }
        if [ -f $X/ctl/diag ]; then rm -f $X/ctl/diag; ( diag_save; touch $X/ctl/diag.done ) & fi
        [ -f $X/ctl/stop ] && { t "ctl/stop file present (created outside cmd.sh)"; rm -f $X/ctl/stop; do_stop; }
        [ -f $X/ctl/restart ] && { rm -f $X/ctl/restart; do_restart; }
        [ -f $X/ctl/exit ] && { rm -f $X/ctl/exit; do_exit; }
    done
}
