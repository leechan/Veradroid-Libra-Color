# SPDX-License-Identifier: GPL-3.0-or-later
# Sleep / screensaver manager for Kobo.
# Driven by hardware KEY_POWER (via veradroid-input -> action.sh power -> $W/power.fifo),
# VeraHome "sleep" command, and optional idle timeout ($SLEEP_TIMEOUT).

saver_resolve_img() {
    # After a screen rotation the launcher builds a cache rotated to the current angle (SaverImage .r<deg>.png):
    # sleep drawing uses fbink, which doesn't know our logical orientation, so prefer the rotated cache here.
    # Read the current angle from the settings the host actually published, not the KFB_ROTATE from when sleep_watch started:
    # when the user switches "left / right hand" at runtime only the cmd process re-runs settings_load; the variables in sleep_watch
    # still hold the boot-time values, so the screen would be rotated while the sleep wallpaper still used the 0° original.
    _r=$(sed -n 's/^KFB_ROTATE=//p' "$X/settings" 2>/dev/null | tail -n 1)
    case "$_r" in 90|180|270) ;; *) _r=$(rot_deg 2>/dev/null || echo 0) ;; esac
    case "$_r" in 90|180|270) ;; *) _r=0 ;; esac
    _base=
    case "$1" in
        "$SYS/data/media/0/Screensaver/"*) _base="sd-${1##*/}" ;;
        "$VD/screensaver/"*)               _base="vd-${1##*/}" ;;
        "$SYS/data/media/0/.vdhome/theme/"*) _base="wp-${1##*/}" ;;
    esac
    if [ -n "$_base" ] && [ "$_r" != 0 ]; then
        c="$SYS/data/media/0/Screensaver/.vd-cache/$_base.r$_r.png"
        if [ -f "$c" ]; then
            # With a .src, check the original's size + mtime, so a replaced image with the same name doesn't draw the old cache
            if [ -f "$c.src" ]; then
                _st=$(stat -c '%s %Y' "$1" 2>/dev/null)
                [ -n "$_st" ] && [ "$_st" = "$(cat "$c.src" 2>/dev/null)" ] && { echo "$c"; return 0; }
            else
                echo "$c"; return 0
            fi
        fi
    fi
    # Colour screen (Kaleido) skips greyscale conversion: draw the original when sleeping, for the most accurate colours. Only greyscale screens use the converted image in .vd-cache.
    if [ "${FB_COLOR:-0}" = 1 ]; then echo "$1"; return 0; fi
    case "$1" in
        "$SYS/data/media/0/Screensaver/"*)
            c="$SYS/data/media/0/Screensaver/.vd-cache/sd-${1##*/}.png"
            [ -f "$c" ] && { echo "$c"; return 0; } ;;
        "$VD/screensaver/"*)
            c="$SYS/data/media/0/Screensaver/.vd-cache/vd-${1##*/}.png"
            [ -f "$c" ] && { echo "$c"; return 0; } ;;
    esac
    echo "$1"
}

# Current screen orientation: read the settings the host actually published. KFB_ROTATE in sleep_watch is the value from process start;
# switching "left / right hand" at runtime doesn't update it, and using it gives "screen rotated, lock-screen wallpaper not".
saver_rot() {
    _r=$(sed -n 's/^KFB_ROTATE=//p' "$X/settings" 2>/dev/null | tail -n 1)
    case "$_r" in 90|180|270) echo "$_r" ;; *) rot_deg 2>/dev/null || echo 0 ;; esac
}

saver_resolve_img() {
    # After a screen rotation the launcher builds a cache rotated to the current angle (SaverImage .r<deg>.png):
    # sleep drawing uses fbink, which doesn't know our logical orientation, so prefer the rotated cache here.
    _r=$(saver_rot)
    _base=
    case "$1" in
        "$SYS/data/media/0/Screensaver/"*) _base="sd-${1##*/}" ;;
        "$VD/screensaver/"*)               _base="vd-${1##*/}" ;;
        "$SYS/data/media/0/.vdhome/theme/"*) _base="wp-${1##*/}" ;;
    esac
    if [ -n "$_base" ] && [ "$_r" != 0 ]; then
        c="$SYS/data/media/0/Screensaver/.vd-cache/$_base.r$_r.png"
        [ -f "$c" ] && { echo "$c"; return 0; }
    fi
    # Colour screen (Kaleido) skips greyscale conversion: draw the original when sleeping, for the most accurate colours. Only greyscale screens use the converted image in .vd-cache.
    if [ "${FB_COLOR:-0}" = 1 ]; then echo "$1"; return 0; fi
    case "$1" in
        "$SYS/data/media/0/Screensaver/"*)
            c="$SYS/data/media/0/Screensaver/.vd-cache/sd-${1##*/}.png"
            [ -f "$c" ] && { echo "$c"; return 0; } ;;
        "$VD/screensaver/"*)
            c="$SYS/data/media/0/Screensaver/.vd-cache/vd-${1##*/}.png"
            [ -f "$c" ] && { echo "$c"; return 0; } ;;
    esac
    echo "$1"
}

# Pick the next screensaver image into SAVER_IMG (index already advanced). Uses a global variable instead of stdout
# because there are t log calls inside, and command substitution would write the log into the file name.
saver_pick_image() {
    SAVER_IMG=
    SAVER_FB_IMG="$VD/bin/fbink-img"
    [ -x "$SAVER_FB_IMG" ] || SAVER_FB_IMG="$FBINK"
    list=$W/saver.list
    : > "$list"
    smode=; sone=
    type saver_choice >/dev/null 2>&1 && saver_choice
    if [ "$smode" = default ]; then
        # "Default screensaver" = the three bundled default images, a random one each time
        type saver_default_list >/dev/null 2>&1 && saver_default_list >> "$list"
    elif [ "$smode" = one ] && [ -n "$sone" ]; then
        echo "$sone" >> "$list"
    elif [ "$smode" = kindle ]; then
        for d in /mnt/onboard/.kobo/screensaver /mnt/onboard/.adds/koreader/screensaver; do
            [ -d "$d" ] || continue
            for f in "$d"/*.[pP][nN][gG] "$d"/*.[jJ][pP][gG] "$d"/*.[jJ][pP][eE][gG] "$d"/*.[bB][mM][pP] "$d"/*.[gG][iI][fF]; do
                [ -f "$f" ] && [ ! -L "$f" ] && echo "$f" >> "$list"
            done
            [ -s "$list" ] && break
        done
    else
        for d in "$VD/screensaver" "$SYS/data/media/0/Screensaver" /mnt/onboard/.kobo/screensaver; do
            [ -d "$d" ] || continue
            for f in "$d"/*.[pP][nN][gG] "$d"/*.[jJ][pP][gG] "$d"/*.[jJ][pP][eE][gG] "$d"/*.[bB][mM][pP] "$d"/*.[gG][iI][fF] "$d"/*.[wW][eE][bB][pP]; do
                [ -f "$f" ] && [ ! -L "$f" ] || continue
                case "$f" in */default.png|*/default.PNG) continue ;; esac
                echo "$f" >> "$list"
            done
        done
    fi
    if [ "$smode" = wall ]; then
        for f in "$SYS/data/media/0/.vdhome/theme/wallpaper.png" \
                 "$SYS/data/media/0/.vdhome/theme/wallpaper.jpg" \
                 "$SYS/data/media/0/.vdhome/theme/wallpaper.jpeg" \
                 "$SYS/data/media/0/.vdhome/theme/wallpaper.webp"; do
            [ -f "$f" ] || continue
            echo "$f" >> "$list"
            t "screensaver: wall mode, using $f"
            break
        done
    fi
    n=$(wc -l < "$list" 2>/dev/null | tr -d ' ')
    # No screensaver image? Use the launcher wallpaper the user picked, so pressing
    # power always shows their picture instead of only the "Sleeping" splash.
    if [ "${n:-0}" -eq 0 ]; then
        for f in "$SYS/data/media/0/.vdhome/theme/wallpaper.png" \
                 "$SYS/data/media/0/.vdhome/theme/wallpaper.jpg" \
                 "$SYS/data/media/0/.vdhome/theme/wallpaper.jpeg" \
                 "$SYS/data/media/0/.vdhome/theme/wallpaper.webp"; do
            [ -f "$f" ] || continue
            echo "$f" >> "$list"
            n=1
            t "screensaver: no saver image, using home wallpaper $f"
            break
        done
    fi
    if [ "${n:-0}" -eq 0 ] && type saver_default_list >/dev/null 2>&1; then
        saver_default_list >> "$list"
        n=$(wc -l < "$list" 2>/dev/null | tr -d ' ')
        [ "${n:-0}" -gt 0 ] && t "screensaver: using bundled default images"
    fi
    SAVER_N=${n:-0}
    SAVER_MODE=${smode:-default}
    if [ "${n:-0}" -gt 0 ] && [ -x "$SAVER_FB_IMG" ]; then
        i=$(cat "$W/saver.index" 2>/dev/null || echo 0)
        case "$i" in ''|*[!0-9]*) i=0 ;; esac
        i=$(( (i % n) + 1 ))
        echo "$i" > "$W/saver.index"
        SAVER_IMG=$(sed -n "${i}p" "$list")
    fi
}

# Before locking, while Android is not frozen yet, have the launcher rotate "the one about to be shown" to the current orientation (wait at most 4 s).
# That way locking right after changing orientation still draws correctly; a successful result is also written to .vd-cache for a direct hit next time.
saver_prepare_rotation() {
    _img=$1
    [ -n "$_img" ] && [ -f "$_img" ] || return 0
    _r=$(saver_rot)
    [ "$_r" != 0 ] || return 0
    [ "$(saver_resolve_img "$_img")" = "$_img" ] || return 0    # already cached
    # The launcher didn't respond last time (killed / frozen): don't make the lock screen wait 4 s again within 10 minutes
    _ft=$(cat "$W/saver.rotate.fail" 2>/dev/null)
    case "$_ft" in ''|*[!0-9]*) _ft=0 ;; esac
    [ $(( $(date +%s) - _ft )) -lt 600 ] && return 0
    _in="$X/saver.once.in"
    _png="$X/ctl/saver.once.png"
    _done="$X/ctl/saver.once.done"
    cp -f "$_img" "$_in" 2>/dev/null || return 0
    rm -f "$_png" "$_done" 2>/dev/null
    printf '%s\n' "$_r" > "$X/ctl/saver.once.tmp" 2>/dev/null || { rm -f "$_in"; return 0; }
    mv -f "$X/ctl/saver.once.tmp" "$X/ctl/saver.once" 2>/dev/null || { rm -f "$_in"; return 0; }
    _i=0
    while [ "$_i" -lt 40 ] && [ ! -f "$_done" ]; do
        usleep 100000; _i=$((_i + 1))
    done
    if [ -f "$_png" ]; then
        _base=
        case "$_img" in
            "$SYS/data/media/0/Screensaver/"*) _base="sd-${_img##*/}" ;;
            "$VD/screensaver/"*)               _base="vd-${_img##*/}" ;;
            "$SYS/data/media/0/.vdhome/theme/"*) _base="wp-${_img##*/}" ;;
        esac
        if [ -n "$_base" ]; then
            _dir="$SYS/data/media/0/Screensaver/.vd-cache"
            mkdir -p "$_dir" 2>/dev/null || true
            if cp -f "$_png" "$_dir/$_base.r$_r.png.tmp" 2>/dev/null; then
                mv -f "$_dir/$_base.r$_r.png.tmp" "$_dir/$_base.r$_r.png" 2>/dev/null || true
                chmod 644 "$_dir/$_base.r$_r.png" 2>/dev/null || true
                _st=$(stat -c '%s %Y' "$_img" 2>/dev/null)
                if [ -n "$_st" ]; then
                    printf '%s\n' "$_st" > "$_dir/$_base.r$_r.png.src.tmp" 2>/dev/null \
                        && mv -f "$_dir/$_base.r$_r.png.src.tmp" "$_dir/$_base.r$_r.png.src" 2>/dev/null || true
                    chmod 644 "$_dir/$_base.r$_r.png.src" 2>/dev/null || true
                fi
            fi
        fi
        rm -f "$W/saver.rotate.fail" 2>/dev/null
        t "screensaver: rotated for ${_r}° on demand ($((_i * 100)) ms)"
    else
        date +%s > "$W/saver.rotate.fail" 2>/dev/null || true
        t "screensaver: on-demand rotate timeout (desktop not responding)"
    fi
    rm -f "$_in" "$X/ctl/saver.once" "$_done" "$_png" 2>/dev/null
}

# Draw the screensaver. kobo_enter_sleep runs saver_pick_image first (and may rotate the image on the spot); use that one here;
# when called on its own (old path), pick one itself.
screensaver_show() {
    if [ "${SAVER_PICKED:-0}" = 1 ]; then
        img=$SAVER_IMG
        SAVER_PICKED=0
    else
        saver_pick_image
        img=$SAVER_IMG
    fi
    fb_img=${SAVER_FB_IMG:-}
    if [ -z "$fb_img" ]; then
        fb_img="$VD/bin/fbink-img"
        [ -x "$fb_img" ] || fb_img="$FBINK"
    fi
    if [ -n "$img" ] && [ -f "$img" ] && [ -x "$fb_img" ]; then
        draw_img=$(saver_resolve_img "$img")
        if [ -f "$draw_img" ]; then
            if [ -p "$X/epd.fifo" ] && [ -f "$W/epd.pid" ] && kill -0 "$(cat "$W/epd.pid" 2>/dev/null)" 2>/dev/null; then
                ( printf 'IMG %s\n' "$draw_img" > "$X/epd.fifo" ) &
                sleep 1
                t "screensaver: img via bridge $draw_img"
                return 0
            fi
            if "$fb_img" -q -c -f -i "$draw_img" -g w=-2,h=-2,halign=CENTER,valign=CENTER,dither >/dev/null 2>&1; then
                t "screensaver: $img"
                return 0
            fi
            t "screensaver: fbink failed for $draw_img"
            dflt=$(type saver_default_list >/dev/null 2>&1 && saver_default_list | head -n 1)
            if [ -n "$dflt" ] \
               && "$fb_img" -q -c -f -i "$dflt" -g w=-2,h=-2,halign=CENTER,valign=CENTER,dither >/dev/null 2>&1; then
                t "screensaver: fallback bundled default"
                return 0
            fi
        fi
    fi
    t "screensaver: no usable image (mode=${SAVER_MODE:-default}, n=${SAVER_N:-0}, fbink=$([ -x "$fb_img" ] && echo yes || echo no)) -> splash"
    # sleep_watch keeps boot-time settings; re-read the UI language so a runtime change applies
    _ul=$(sed -n 's/^UI_LANG=//p' "$SYS/settings.conf" 2>/dev/null | tail -n 1)
    case "$_ul" in zh) UI_LANG=zh ;; *) UI_LANG=en ;; esac
    splash "$(L "Sleeping · press power to wake" "已休眠 · 按电源键唤醒")" 40 || true
}
kobo_rtc_wakeup_set() { # $1 = enabled|disabled
    want=$1
    if [ "$want" = disabled ]; then
        [ -w /sys/class/rtc/rtc0/wakealarm ] && echo 0 > /sys/class/rtc/rtc0/wakealarm 2>/dev/null || true
    fi
    for f in ${RTC_WAKEUP_PATHS:-} \
             /sys/class/rtc/rtc0/device/power/wakeup \
             /sys/class/rtc/rtc0/power/wakeup; do
        [ -n "$f" ] || continue
        [ -w "$f" ] && echo "$want" > "$f" 2>/dev/null || true
    done
}

kobo_wake_irq_supported() {
    awk -v names="${SUSPEND_IRQ_NAMES:-Power Hall PageUp PageDown}" '
        BEGIN { n = split(names, a, " ") }
        { for (i = 1; i <= n; i++) if ($NF == a[i]) { found = 1; exit } }
        END { exit !found }' /proc/interrupts 2>/dev/null
}

kobo_wake_irq_sum() {
    awk -v names="${SUSPEND_IRQ_NAMES:-Power Hall PageUp PageDown}" '
        BEGIN { n = split(names, a, " ") }
        { for (i = 1; i <= n; i++) if ($NF == a[i]) { s += $2; break } }
        END { print s + 0 }' /proc/interrupts 2>/dev/null
}

sleep_timeout_get() {
    _to=$(sed -n 's/^SLEEP_TIMEOUT=//p' "$SYS/settings.conf" 2>/dev/null | tail -n 1)
    case "$_to" in
        ''|*[!0-9]*) _to=${SLEEP_TIMEOUT:-600} ;;
    esac
    echo "$_to"
}

sleep_wait_1s() {
    # Interruptible 1s wait: wakes immediately if user presses power/wake while waiting for EPDC VEE stable.
    if [ "${SLEEP_FIFO_READY:-0}" = 1 ]; then
        if read -t 1 -r _ev <&4 2>/dev/null; then
            case "$_ev" in
                wake|power|toggle) return 2 ;;
            esac
        fi
    else
        sleep 1
    fi
    return 0
}

kobo_deep_suspend() {
    # Enter true Linux mem suspend on Kobo (drops standby draw from ~1.8%/h / 34mA to ~0.1%/h).
    # Skipped while charging so USB charging & SSH debugging stay uninterrupted (screensaver stays active).
    # Spurious RTC/PMIC wakeups (e.g. Android 10-min healthd/AlarmManager alarmtimer) are filtered by
    # checking hardware Power/Hall IRQ counters in /proc/interrupts and immediately re-suspending.
    # Return codes:
    #   0 = resumed by real user wakeup (Power key / Hall sleepcover)
    #   2 = cancelled by user power/wake press during pre-suspend wait
    #   1 = skipped or failed (caller stays in screensaver fallback)
    [ -w /sys/power/state ] || { t "sleep: no /sys/power/state"; return 1; }
    # MTK mem wake-up leaves the Wi-Fi chip / data path half dead (can associate / get an IP, but the gateway is unreachable,
    # and netd gets stuck at 100% CPU). With a Wi-Fi connection prefer freeze (suspend-to-idle):
    # it doesn't call device suspend, the Wi-Fi chip stays powered and the network is there on wake; the cost is higher standby current than mem.
    suspend_state=
    _wifi_keep=0
    _sleep_wifi_off=${SLEEP_WIFI_OFF:-0}
    # Use freeze whenever Wi-Fi is on. Don't wait for "has an IP" before using freeze:
    # if Wi-Fi just dropped / is reconnecting before sleep and we go mem, MTK Wi-Fi is reset again and won't auto-reconnect on wake.
    # Power saving: by default (SLEEP_KEEP_WIFI=0) don't use freeze just to keep Wi-Fi; go straight to mem deep sleep;
    # before mem, Wi-Fi is properly turned off via /dev/wmtWifi, and after wake wifi_resume powers it up and reconnects.
    [ "${SLEEP_KEEP_WIFI:-0}" = 1 ] && [ "$(kobo_wifi_enabled 2>/dev/null)" = 1 ] && _wifi_keep=1
    for _ss in ${SUSPEND_STATES:-mem}; do
        [ "$_wifi_keep" = 1 ] && [ "$_ss" = mem ] && continue
        grep -qw "$_ss" /sys/power/state 2>/dev/null && { suspend_state=$_ss; break; }
    done
    if [ -z "$suspend_state" ] && [ "$_wifi_keep" = 1 ]; then
        # This kernel has no freeze: fall back to mem, but Wi-Fi must be turned off before sleep and gets a radio reset after wake.
        for _ss in ${SUSPEND_STATES:-mem}; do
            grep -qw "$_ss" /sys/power/state 2>/dev/null && { suspend_state=$_ss; break; }
        done
        _wifi_keep=0
    fi
    # The point of freeze is to keep Wi-Fi; once in mem, MTK Wi-Fi is reset, so only turn it off before mem.
    if [ "$suspend_state" = freeze ]; then
        _sleep_wifi_off=0
    elif [ "$suspend_state" = mem ] && [ "$(kobo_wifi_enabled 2>/dev/null)" = 1 ]; then
        _sleep_wifi_off=1
    fi
    [ -n "$suspend_state" ] || { t "sleep: no usable suspend state in '$(cat /sys/power/state 2>/dev/null)': cannot deep suspend"; return 1; }
    [ "$_wifi_keep" = 1 ] && t "sleep: Wi-Fi on, using $suspend_state to keep the data path alive"
    if kobo_is_charging; then
        t "sleep: deep suspend skipped (charging): $(kobo_power_summary)"
        return 1
    fi
    _bat0=$(kobo_battery); _dst0=$(date +%s)
    t "sleep: deep suspend $suspend_state (battery ${_bat0}%, wifi_off=${_sleep_wifi_off}, available: $(cat /sys/power/state 2>/dev/null | tr '\n' ' '))"

    [ -f "$W/saver_nofreeze" ] && return 1

    # Power off SDIO Wi-Fi on models that load it out-of-tree, so the radio
    # cannot block suspend or leak current. MTK combo Wi-Fi is built in and
    # stays associated (SLEEP_WIFI_OFF=0): interface down/up would drop SSH and
    # force a reconnect on every wake.
    if [ "${_sleep_wifi_off}" = 1 ] && [ "$(kobo_wifi_enabled)" = 1 ]; then
        echo 1 > "$W/sleep.wifi"
        kobo_wifi_set 0
        # MTK: properly power off via /dev/wmtWifi, same as Nickel. Otherwise the kernel turns Wi-Fi off itself in deep sleep,
        # the chrdev still thinks it is "on", writing 1 after wake is ignored and wlan0 never comes back.
        [ -e /dev/wmtWifi ] && type wifi_wmt_off >/dev/null 2>&1 && wifi_wmt_off
        t "sleep: wifi powered off for deep suspend (state=$suspend_state)"
    elif [ ! -f "$W/sleep.wifi" ]; then
        rm -f "$W/sleep.wifi"
    fi

    sync

    # Kobo (1264x1680) mxc_epdc_v2_fb enforces dwSafeTicksEP3V3 = 900 ticks (9.0s @ HZ=100)
    # after epdc_powerdown() for VEE rail stabilization; earlier /sys/power/state writes fail with -2.
    # Wait interruptibly until >= 10s have elapsed since screensaver draw (and EPDC power_state is off).
    # MTK hwtcon has no such rail: SUSPEND_VEE_WAIT=0 skips the wait entirely.
    t0=$(cat "$W/saver.t0" 2>/dev/null || echo 0)
    case "$t0" in ''|*[!0-9]*) t0=0 ;; esac
    if [ "${SUSPEND_VEE_WAIT:-1}" = 1 ]; then
        w=0
        while [ $w -lt 12 ]; do
            if kobo_is_charging; then
                [ -w /sys/power/state-extended ] && echo 0 > /sys/power/state-extended 2>/dev/null || true
                t "sleep: deep suspend aborted (charger connected)"
                return 1
            fi
            now=$(date +%s)
            pstate=$(cat /sys/class/graphics/fb0/power_state 2>/dev/null || echo off)
            if [ "$pstate" = off ] && { [ "$t0" -eq 0 ] || [ $((now - t0)) -ge 10 ] || [ "$now" -lt "$t0" ]; }; then
                break
            fi
            sleep_wait_1s
            if [ $? -eq 2 ]; then
                [ -w /sys/power/state-extended ] && echo 0 > /sys/power/state-extended 2>/dev/null || true
                t "sleep: deep suspend cancelled by user wakeup"
                return 2
            fi
            w=$((w + 1))
        done
    fi

    rc=1
    spurious_burst=0
    spurious_t0=0
    while :; do
        kobo_is_charging && { rc=1; break; }
        i=0
        mem_ok=0
        rm -f "$W/suspend.err"
        [ -w /sys/power/state-extended ] && echo 1 > /sys/power/state-extended 2>/dev/null || true
        # Disable hardware RTC wakeups across mem suspend; also guard against kernel alarmtimer
        # re-arming rtc_ricoh619 inside suspend_devices_and_enter() via Power/Hall IRQ check below.
        kobo_rtc_wakeup_set disabled
        irq_before=$(kobo_wake_irq_sum)
        while [ $i -lt 8 ]; do
            kobo_is_charging && break
            i=$((i + 1))
            _st0=$(date +%s)
            # Mark "this was a real mem deep sleep". After wake wifi_resume uses it to decide:
            # if the connection did not survive, first do a clean WMT radio cycle instead of directly
            # doing ifconfig up on a possibly half-dead MTK interface (that deadlocks netd).
            date +%s > "$W/wifi.deep_resume" 2>/dev/null || true
            if echo "$suspend_state" > /sys/power/state 2>"$W/suspend.err"; then
                mem_ok=1
                t "sleep: left $suspend_state after $(( $(date +%s) - _st0 ))s"
                break
            fi
            rm -f "$W/wifi.deep_resume" 2>/dev/null
            sleep_wait_1s
            if [ $? -eq 2 ]; then
                kobo_rtc_wakeup_set enabled
                [ -w /sys/power/state-extended ] && echo 0 > /sys/power/state-extended 2>/dev/null || true
                t "sleep: deep suspend cancelled by user wakeup (after $i tries)"
                return 2
            fi
        done

        if [ "$mem_ok" -ne 1 ]; then
            # While keeping the Wi-Fi association, the kernel occasionally refuses mem (driver wakeup source / firmware busy).
            # Don't give up deep sleep over it: fall back to "turn Wi-Fi off before sleep", and after wake still go through
            # the clean radio cycle of wifi.deep_resume. That way there is no night without sleep / battery drain.
            if [ "${SLEEP_WIFI_OFF:-1}" = 0 ] && [ "$(kobo_wifi_enabled)" = 1 ] && [ ! -f "$W/sleep.wifi" ]; then
                t "sleep: mem suspend did not take with Wi-Fi up, power it off and retry"
                echo 1 > "$W/sleep.wifi"
                kobo_wifi_set 0
                [ -e /dev/wmtWifi ] && type wifi_wmt_off >/dev/null 2>&1 && wifi_wmt_off
                sync
                sleep 1
                date +%s > "$W/wifi.deep_resume" 2>/dev/null || true
                if echo "$suspend_state" > /sys/power/state 2>"$W/suspend.err"; then
                    mem_ok=1
                else
                    rm -f "$W/wifi.deep_resume" 2>/dev/null
                fi
            fi
        fi

        if [ "$mem_ok" -ne 1 ]; then
            rm -f "$W/wifi.deep_resume" 2>/dev/null
            rc=1
            break
        fi

        # Give GPIO/PMIC IRQ accounting a brief moment to settle, then check if Power or Hall woke us.
        usleep 150000
        irq_after=$(kobo_wake_irq_sum)
        if [ "${irq_after:-0}" != "${irq_before:-0}" ]; then
            rc=0
            t "sleep: real user wakeup from mem suspend (tries=$i irq $irq_before->$irq_after)"
            break
        fi
        # MTK boards do not expose the i.MX IRQ labels. Trust the first resume
        # (SUSPEND_TRUST_WAKE=1) instead of treating every wake as a spurious
        # RTC alarm and re-suspending five times.
        if [ "${SUSPEND_TRUST_WAKE:-0}" = 1 ] && ! kobo_wake_irq_supported; then
            rc=0
            t "sleep: woke from mem suspend (IRQ accounting unavailable, trusting wake)"
            break
        fi

        # If a charger was plugged in during mem suspend, stay in charging screensaver (do not light up screen).
        if kobo_is_charging; then
            rc=1
            t "sleep: mem suspend ended on charger connect, staying in charging screensaver"
            break
        fi

        # N428/MTK: the PMIC power-key IRQ counter often does not move on wake. vinput turns
        # the press into a power/toggle FIFO event within ~100 ms of resume; wait briefly for
        # it and treat that as a real user wake before assuming an RTC/PMIC spurious wakeup.
        if [ "${SLEEP_FIFO_READY:-0}" = 1 ]; then
            _w=0
            while [ "$_w" -lt 8 ]; do
                if read -t 0.1 -r _ev <&4 2>/dev/null; then
                    case "$_ev" in
                        wake|power|toggle) _w=99; break ;;
                    esac
                fi
                _w=$((_w + 1))
            done
            if [ "$_w" = 99 ]; then
                rc=0
                t "sleep: real user wakeup (power event after mem, tries=$i)"
                break
            fi
        fi

        # Spurious wakeup (e.g. kernel alarmtimer / rtc_ricoh61x 10-min alarm or PMIC noise): re-suspend silently.
        now_s=$(date +%s)
        if [ "$spurious_t0" -eq 0 ] || [ $((now_s - spurious_t0)) -gt 30 ]; then
            spurious_t0=$now_s
            spurious_burst=1
        else
            spurious_burst=$((spurious_burst + 1))
        fi
        t "sleep: ignoring spurious mem wakeup (tries=$i irq=$irq_after burst=$spurious_burst), re-suspending"
        if [ "$spurious_burst" -ge 5 ]; then
            t "sleep: spurious wakeup burst limit reached, falling back to screensaver"
            rc=1
            break
        fi
        sleep_wait_1s
        if [ $? -eq 2 ]; then
            kobo_rtc_wakeup_set enabled
            [ -w /sys/power/state-extended ] && echo 0 > /sys/power/state-extended 2>/dev/null || true
            t "sleep: user wakeup pressed during re-suspend wait"
            return 2
        fi
    done

    # Resume subsystems immediately on real wakeup or fallback.
    kobo_rtc_wakeup_set enabled
    [ -w /sys/power/state-extended ] && echo 0 > /sys/power/state-extended 2>/dev/null || true
    usleep 250000
    if [ "$rc" -ne 0 ]; then
        err=$(tr '\n' ' ' < "$W/suspend.err" 2>/dev/null)
        t "sleep: left deep suspend (rc=$rc err=${err:-charger_or_retry})"
    fi
    t "sleep: deep suspend $suspend_state ended rc=$rc after $(( $(date +%s) - _dst0 ))s, battery ${_bat0}% -> $(kobo_battery)%"
    return $rc
}

sleep_net_bytes() {
    _nd=${WIFI_IF:-wlan0}
    echo $(( $(cat "/sys/class/net/$_nd/statistics/rx_bytes" 2>/dev/null || echo 0) + $(cat "/sys/class/net/$_nd/statistics/tx_bytes" 2>/dev/null || echo 0) ))
}

sleep_transfer_busy() {
    alive "$W/installing" || [ -f "$W/compile.lock" ] || alive "$W/compile.guard" && return 0
    [ -f "$W/fwd.id" ] || return 1
    # Opening the Transfer page leaves fwd.id, and only the launcher sending fwdoff deletes it. Leaving the page directly / pressing power keeps it forever;
    # that used to prevent deep sleep all night with Android at full clock (measured 00:01 -> 09:29 without sleep).
    # Now it only counts as "transferring" when Wi-Fi is really moving data (> 64 KB within 15 s, or a transfer within the last 60 s).
    _nb=$(sleep_net_bytes); _nt=$(date +%s)
    _pb=; _pt=
    [ -f "$W/sleep.netmark" ] && read -r _pb _pt < "$W/sleep.netmark"
    echo "$_nb $_nt" > "$W/sleep.netmark" 2>/dev/null
    case "$_pb$_pt" in ''|*[!0-9]*) return 0 ;; esac          # First sample: treat as busy, look again next round
    [ $((_nt - _pt)) -gt 60 ] && return 0                      # Sample too old to compare: look again next round
    if [ $((_nb - _pb)) -gt 65536 ]; then
        touch "$W/sleep.netactive" 2>/dev/null
        return 0
    fi
    _la=$(stat -c %Y "$W/sleep.netactive" 2>/dev/null || echo 0)
    [ $((_nt - _la)) -lt 60 ] && return 0
    return 1
}

kobo_enter_sleep() {
    [ -f "$W/saver_frozen" ] || [ -f "$W/sleeping" ] && return 0
    touch "$W/sleeping" "$X/ctl/sleep"
    kobo_wifi_enabled > "$W/wifi.was" 2>/dev/null || true
    usleep 250000
    cur_fl=$(kobo_light_get)
    if [ "${cur_fl:-0}" -eq 0 ] && [ -f "$W/fl.dimmed" ]; then
        dim_fl=$(tr -cd '0-9' < "$W/fl.dimmed" 2>/dev/null)
        [ "${dim_fl:-0}" -gt 0 ] && cur_fl=$dim_fl
        rm -f "$W/fl.dimmed"
    fi
    # Reads 0 right after the driver slept / something else turned the light off: fall back to the last non-zero brightness
    if [ "${cur_fl:-0}" -eq 0 ] && [ -f "$W/fl.last" ]; then
        last_fl=$(tr -cd '0-9' < "$W/fl.last" 2>/dev/null)
        [ "${last_fl:-0}" -gt 0 ] && cur_fl=$last_fl
    fi
    echo "${cur_fl:-0}" > "$W/sleep.fl"
    kobo_light_set 0
    # Pick this image first and rotate it to the current orientation while Android is not frozen yet (at most 4 s):
    # even locking right after changing "handedness" must not draw the original first.
    saver_pick_image
    SAVER_PICKED=1
    [ -n "$SAVER_IMG" ] && saver_prepare_rotation "$SAVER_IMG"
    if sleep_transfer_busy; then
        touch "$W/saver_nofreeze"
        t "sleep: transfer/install in progress, leaving android running"
    else
        android_freeze && touch "$W/saver_frozen"
        type wifi_ps_restore >/dev/null 2>&1 && wifi_ps_restore
    fi
    screensaver_show
    # When charging there is no deep sleep and Android / the lock-screen window may turn the front light on again: check once at 3 s and 8 s after entering the screensaver,
    # and as long as we are still asleep, force the front light back to 0.
    if [ "${cur_fl:-0}" -gt 0 ]; then
        ( sleep 3; [ -f "$W/sleeping" ] && kobo_light_set 0 ) </dev/null >/dev/null 2>&1 &
        ( sleep 8; [ -f "$W/sleeping" ] && kobo_light_set 0 ) </dev/null >/dev/null 2>&1 &
    fi
    t "sleep: frontlight ${cur_fl:-0} -> 0 (charging=$(kobo_is_charging && echo 1 || echo 0))"
    usleep 400000
    date +%s > "$W/saver.t0"
    t "sleep: entered screensaver (saved frontlight=$cur_fl, charging=$(kobo_is_charging && echo 1 || echo 0))"
    t "sleep: power: $(kobo_power_summary)"

    kobo_deep_suspend
    ds_rc=$?
    if [ "$ds_rc" -eq 0 ]; then
        kobo_exit_sleep
        MEM_WAKE_TS=$(date +%s)
    elif [ "$ds_rc" -eq 2 ]; then
        kobo_exit_sleep
    fi
}

kobo_exit_sleep() {
    [ -f "$W/sleeping" ] || [ -f "$W/saver_frozen" ] || return 0
    [ -w /sys/power/state-extended ] && echo 0 > /sys/power/state-extended 2>/dev/null || true
    if [ -f "$W/saver_nofreeze" ]; then
        rm -f "$W/saver_nofreeze"
    else
        android_thaw 2>/dev/null || true
    fi
    rm -f "$W/saver_frozen" "$W/sleeping"
    if [ -f "$W/sleep.fl" ]; then
        want_fl=$(tr -cd '0-9' < "$W/sleep.fl" 2>/dev/null)
        kobo_light_set "${want_fl:-0}"
        rm -f "$W/sleep.fl"
        # After wake the driver sometimes writes brightness back to 0 (or Android writes 0 on screen off): check once after 3 s / 8 s
        if [ "${want_fl:-0}" -gt 0 ]; then
            ( sleep 3; [ "$(kobo_light_get)" = 0 ] && kobo_light_set "$want_fl" ) </dev/null >/dev/null 2>&1 &
            ( sleep 8; [ "$(kobo_light_get)" = 0 ] && kobo_light_set "$want_fl" ) </dev/null >/dev/null 2>&1 &
        fi
    fi
    touch "$W/lastinput" "$X/lasttouch" 2>/dev/null || true
    chmod 644 "$X/lasttouch" 2>/dev/null || true
    rm -f "$X/ctl/sleep"
    # Reset vinput slot state again after opening the sleep gate so any stale Elan resume event is cleared.
    type vinput_reset >/dev/null 2>&1 && vinput_reset thaw
    epd_send REDRAW
    type status_write >/dev/null 2>&1 && status_write 2>/dev/null || true
    # After wake everything goes through wifi_resume: it checks for fake connections ("has an address but supplicant not connected"),
    # and on failure does one hard recovery (interface down/up + supplicant restart) and retries.
    if [ -f "$W/sleep.wifi" ]; then
        rm -f "$W/sleep.wifi"
        type wifi_ps_set >/dev/null 2>&1 && wifi_ps_set on
    fi
    type wifi_resume >/dev/null 2>&1 && ( wifi_resume ) </dev/null >>"$LOG" 2>&1 &
    t "sleep: woke up and redrew screen (battery $(kobo_battery)%)"
}

sleep_watch() {
    pf=$W/power.fifo
    rm -f "$pf"; mkfifo "$pf" 2>/dev/null || return 1
    chmod 666 "$pf"
    touch "$W/lastinput" "$X/lasttouch" 2>/dev/null || true
    chmod 644 "$X/lasttouch" 2>/dev/null || true
    exec 4<>"$pf"
    SLEEP_FIFO_READY=1
    MEM_WAKE_TS=0
    SUSPEND_BACKOFF_UNTIL=0
    while :; do
        # Non-blocking check with 15s timeout (FIFO events still wake immediately with 0ms latency)
        if read -t 15 -r ev <&4 2>/dev/null; then
            case "$ev" in
                toggle|power)
                    if [ -f "$W/sleeping" ] || [ -f "$W/saver_frozen" ]; then
                        SUSPEND_BACKOFF_UNTIL=0
                        kobo_exit_sleep
                    else
                        now=$(date +%s)
                        if [ "${MEM_WAKE_TS:-0}" -gt 0 ] && [ $((now - MEM_WAKE_TS)) -lt 2 ]; then
                            t "sleep: ignoring trailing $ev right after mem wakeup"
                            continue
                        fi
                        SUSPEND_BACKOFF_UNTIL=0
                        kobo_enter_sleep
                    fi ;;
                sleep) SUSPEND_BACKOFF_UNTIL=0; kobo_enter_sleep ;;
                wake)  SUSPEND_BACKOFF_UNTIL=0; kobo_exit_sleep ;;
            esac
            continue
        fi
        # While sleeping in screensaver fallback (e.g. unplugged after charging sleep or transient suspend failure),
        # automatically upgrade to true mem deep suspend once not charging.
        if [ -f "$W/sleeping" ]; then
            # Android kept running during sleep because of a transfer / install: recheck every 15 s, once done freeze Android and deep sleep,
            # instead of staying up all night.
            if [ -f "$W/saver_nofreeze" ] && ! sleep_transfer_busy; then
                t "sleep: transfer/install finished, freezing android for deep sleep"
                rm -f "$W/saver_nofreeze"
                android_freeze && touch "$W/saver_frozen"
                type wifi_ps_restore >/dev/null 2>&1 && wifi_ps_restore
            fi
            now=$(date +%s)
            if ! kobo_is_charging && [ ! -f "$W/saver_nofreeze" ] && [ "$now" -ge "${SUSPEND_BACKOFF_UNTIL:-0}" ]; then
                kobo_deep_suspend
                ds_rc=$?
                if [ "$ds_rc" -eq 0 ]; then
                    SUSPEND_BACKOFF_UNTIL=0
                    kobo_exit_sleep
                    MEM_WAKE_TS=$(date +%s)
                elif [ "$ds_rc" -eq 2 ]; then
                    SUSPEND_BACKOFF_UNTIL=0
                    kobo_exit_sleep
                elif ! kobo_is_charging; then
                    SUSPEND_BACKOFF_UNTIL=$(( $(date +%s) + 120 ))
                fi
            fi
            continue
        fi
        # Idle timeout check (runs both on battery and while charging; deep mem suspend is skipped while charging)
        to=$(sleep_timeout_get)
        case "$to" in ''|0|*[!0-9]*) continue ;; esac
        last=$(stat -c %Y "$W/lastinput" 2>/dev/null || echo 0)
        now=$(date +%s)
        if [ "$last" -gt "$now" ]; then
            touch "$W/lastinput" "$X/lasttouch" 2>/dev/null || true
    chmod 644 "$X/lasttouch" 2>/dev/null || true
            last=$now
        fi
        if [ "$last" -gt 0 ] && [ $((now - last)) -ge "$to" ]; then
            # Transfer / install in progress: don't sleep yet, but don't reset the idle timer; check again in 15 s; once done, sleep per the timeout right away
            # (it used to reset the timer every time, so a leftover transfer marker kept auto-sleep from ever firing).
            if sleep_transfer_busy; then
                continue
            fi
            t "sleep: idle ${to}s reached (charging=$(kobo_is_charging && echo 1 || echo 0))"
            kobo_enter_sleep
        fi
    done
}
