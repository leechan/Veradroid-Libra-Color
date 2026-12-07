# SPDX-License-Identifier: GPL-3.0-or-later
# Sleep / screensaver manager for Kobo.
# Driven by hardware KEY_POWER (via veradroid-input -> action.sh power -> $W/power.fifo),
# VeraHome "sleep" command, and optional idle timeout ($SLEEP_TIMEOUT).

saver_resolve_img() {
    # 屏幕旋转后，桌面会按当前角度生成旋转好的缓存（SaverImage .r<deg>.png）：
    # 休眠直画用的是 fbink，它不认我们的逻辑方向，所以这里优先挑旋转缓存。
    # 从宿主实际发布的 settings 读当前角度，而不是用 sleep_watch 进程启动时的 KFB_ROTATE：
    # 用户在运行中切换“左手/右手”时，只有 cmd 进程会重新 settings_load，sleep_watch 里
    # 的变量还是开机时的旧值，会导致屏幕转了、休眠壁纸仍然用 0° 的原图。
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
            # 有 .src 就核对原图的 大小+修改时间，避免同名图片换了以后还画旧缓存
            if [ -f "$c.src" ]; then
                _st=$(stat -c '%s %Y' "$1" 2>/dev/null)
                [ -n "$_st" ] && [ "$_st" = "$(cat "$c.src" 2>/dev/null)" ] && { echo "$c"; return 0; }
            else
                echo "$c"; return 0
            fi
        fi
    fi
    # 彩屏（Kaleido）不做灰度转换：休眠时直接画原图，颜色最准。灰屏才用 .vd-cache 里的灰度转换图。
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

# 当前屏幕方向：读宿主实际发布的设置。sleep_watch 里的 KFB_ROTATE 是进程启动时的值，
# 运行中切换“左手/右手”不会更新它，直接用会出现“屏幕转了、锁屏壁纸没转”。
saver_rot() {
    _r=$(sed -n 's/^KFB_ROTATE=//p' "$X/settings" 2>/dev/null | tail -n 1)
    case "$_r" in 90|180|270) echo "$_r" ;; *) rot_deg 2>/dev/null || echo 0 ;; esac
}

saver_resolve_img() {
    # 屏幕旋转后，桌面会按当前角度生成旋转好的缓存（SaverImage .r<deg>.png）：
    # 休眠直画用的是 fbink，它不认我们的逻辑方向，所以这里优先挑旋转缓存。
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
    # 彩屏（Kaleido）不做灰度转换：休眠时直接画原图，颜色最准。灰屏才用 .vd-cache 里的灰度转换图。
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

# 选下一张屏保图，结果放 SAVER_IMG（索引已经推进）。用全局变量而不是 stdout，
# 因为里面有 t 日志，命令替换会把日志写进文件名。
saver_pick_image() {
    SAVER_IMG=
    SAVER_FB_IMG="$VD/bin/fbink-img"
    [ -x "$SAVER_FB_IMG" ] || SAVER_FB_IMG="$FBINK"
    list=$W/saver.list
    : > "$list"
    smode=; sone=
    type saver_choice >/dev/null 2>&1 && saver_choice
    if [ "$smode" = default ]; then
        # 「默认屏保」= 随包的三张默认图，每次随机一张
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
    # power always shows their picture instead of only the "已休眠" splash.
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

# 锁屏前趁 Android 还没冻结，让桌面按当前方向把“马上要显示的那张”转好（最多等 4 秒）。
# 这样改完方向立刻锁屏也能画对；成功的结果顺便写进 .vd-cache，下次直接命中。
saver_prepare_rotation() {
    _img=$1
    [ -n "$_img" ] && [ -f "$_img" ] || return 0
    _r=$(saver_rot)
    [ "$_r" != 0 ] || return 0
    [ "$(saver_resolve_img "$_img")" = "$_img" ] || return 0    # 已经有缓存
    # 桌面最近一次没响应（被杀/冻结）：10 分钟内不要再让锁屏等 4 秒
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

# 画屏保。kobo_enter_sleep 会先 saver_pick_image（并可能现场转图），这里用那张；
# 单独调用时（旧路径）自己选一张。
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
    splash "已休眠 · 按电源键唤醒" 40 || true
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
    # MTK 的 mem 唤醒会把 Wi-Fi 芯片/数据面弄成半死状态（能关联/拿 IP，但网关不通，
    # 还会把 netd 卡在 100% CPU）。有 Wi-Fi 连接时优先 freeze（suspend-to-idle）：
    # 它不调用设备 suspend，Wi-Fi 芯片不掉电，醒来直接有网；代价是待机电流比 mem 高。
    suspend_state=
    _wifi_keep=0
    _sleep_wifi_off=${SLEEP_WIFI_OFF:-0}
    # 只要 Wi-Fi 是开着的就用 freeze。不要等到“已有 IP”才 freeze：
    # 休眠前刚好掉线/正在重连时若走 mem，会再次把 MTK Wi-Fi 复位，醒来就不自动重连了。
    # 省电：默认（SLEEP_KEEP_WIFI=0）不为了保住 Wi-Fi 用 freeze，直接 mem 深睡；
    # mem 前会经 /dev/wmtWifi 正式关 Wi-Fi，唤醒后 wifi_resume 重新上电重连。
    [ "${SLEEP_KEEP_WIFI:-0}" = 1 ] && [ "$(kobo_wifi_enabled 2>/dev/null)" = 1 ] && _wifi_keep=1
    for _ss in ${SUSPEND_STATES:-mem}; do
        [ "$_wifi_keep" = 1 ] && [ "$_ss" = mem ] && continue
        grep -qw "$_ss" /sys/power/state 2>/dev/null && { suspend_state=$_ss; break; }
    done
    if [ -z "$suspend_state" ] && [ "$_wifi_keep" = 1 ]; then
        # 这个内核没有 freeze：退回 mem，但休眠前必须关 Wi-Fi，唤醒后走射频复位。
        for _ss in ${SUSPEND_STATES:-mem}; do
            grep -qw "$_ss" /sys/power/state 2>/dev/null && { suspend_state=$_ss; break; }
        done
        _wifi_keep=0
    fi
    # freeze 的目的就是保住 Wi-Fi；mem 一旦进入就会复位 MTK Wi-Fi，所以 mem 前才关。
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
        # MTK：和 Nickel 一样经 /dev/wmtWifi 正式断电。否则内核深睡时自己把 Wi-Fi 关掉，
        # chrdev 仍以为“开着”，唤醒后写 1 被忽略，wlan0 回不来。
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
            # 标记“这次是真的 mem 深睡”。唤醒后 wifi_resume 用它判断：
            # 如果连接没续上，先做一次干净的 WMT 射频循环，而不是直接
            # ifconfig up 一个可能已经半死的 MTK 接口（那会把 netd 卡死）。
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
            # 保留 Wi-Fi 关联时，内核偶尔会拒绝 mem（驱动 wakeup 源/固件忙）。
            # 不要因此放弃深睡：退回到“休眠前关 Wi-Fi”，唤醒后照样走
            # wifi.deep_resume 的干净射频循环。这样不会出现整夜没睡/掉电。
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
    # 传书页打开过就会留下 fwd.id，只有桌面发 fwdoff 才删。直接离开页面/按电源键时它会一直留着，
    # 以前因此整夜不深睡、Android 满频跑（实测 00:01 -> 09:29 没睡）。
    # 现在只有 Wi-Fi 真的在传数据（15 秒内 > 64 KB，或最近 60 秒内传过）才算“正在传书”。
    _nb=$(sleep_net_bytes); _nt=$(date +%s)
    _pb=; _pt=
    [ -f "$W/sleep.netmark" ] && read -r _pb _pt < "$W/sleep.netmark"
    echo "$_nb $_nt" > "$W/sleep.netmark" 2>/dev/null
    case "$_pb$_pt" in ''|*[!0-9]*) return 0 ;; esac          # 第一次采样：先当作忙，下一轮再看
    [ $((_nt - _pt)) -gt 60 ] && return 0                      # 采样太旧，不可比：下一轮再看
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
    # 驱动刚休眠/刚被别的东西关过灯时读到 0：用最后一次非零亮度兜底
    if [ "${cur_fl:-0}" -eq 0 ] && [ -f "$W/fl.last" ]; then
        last_fl=$(tr -cd '0-9' < "$W/fl.last" 2>/dev/null)
        [ "${last_fl:-0}" -gt 0 ] && cur_fl=$last_fl
    fi
    echo "${cur_fl:-0}" > "$W/sleep.fl"
    kobo_light_set 0
    # 先选好这一张，并在 Android 还没冻结时按当前方向转好（最多 4 秒）：
    # 刚改完“使用手”就锁屏，也不能先画一张原图。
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
    # 充电时不会深睡，Android / 锁屏窗口可能又把前光打开：进屏保后 3 秒、8 秒各确认一次，
    # 只要还在休眠状态就把前光压回 0。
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
        # 唤醒后驱动有时会再把亮度写回 0（或 Android 关屏时写 0）：3 秒 / 8 秒后各检查一次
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
    # 唤醒后统一走 wifi_resume：它会检查“有地址但 supplicant 没连上”的假连接，
    # 失败后再做一次硬恢复（接口 down/up + 重启 supplicant）并重试。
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
            # 休眠时因为传书/安装让 Android 继续跑：每 15 秒复查，做完了就冻结 Android 进深睡，
            # 不再整夜开着。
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
            # 正在传书/安装：先不睡，但不重置空闲计时，15 秒后再查；做完就立即按超时休眠
            #（以前每次都把计时清零，残留的传书标记会让自动休眠永远不触发）。
            if sleep_transfer_busy; then
                continue
            fi
            t "sleep: idle ${to}s reached (charging=$(kobo_is_charging && echo 1 || echo 0))"
            kobo_enter_sleep
        fi
    done
}
