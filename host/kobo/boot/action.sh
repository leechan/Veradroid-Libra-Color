#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# Gesture & hardware-key action handler for VeraDroid on Kobo.
# Called by veradroid-input: sh action.sh <action> [arg]

VD=${VD:-$(cd "$(dirname "$0")/.." && pwd)}
W=/tmp/veradroid
X=$W/kfb
SYS=${SYS:-$VD/sys}

AL=/tmp/veradroid-actions.log
if [ "$1" != poke ]; then
    [ -f "$AL" ] && [ "$(wc -c < "$AL" 2>/dev/null || echo 0)" -gt 65536 ] && { tail -c 32768 "$AL" > "$AL.tmp" 2>/dev/null && mv -f "$AL.tmp" "$AL"; }
    echo "[$(date +%T)] action $1 $2" >> "$AL"
fi

send() { kill -0 "$(cat "$W/cmd.pid" 2>/dev/null)" 2>/dev/null || return 0; ( echo "$1" > "$X/ctl/cmd" ) & }
power_send() { [ -p "$W/power.fifo" ] && ( echo "$1" > "$W/power.fifo" ) & }

POS=t
fifo_put() { ( echo "$1" > "$X/epd.fifo" ) & fp=$!; ( sleep 3; kill "$fp" 2>/dev/null ) </dev/null >/dev/null 2>&1 & }
badge() {
    [ -p "$X/epd.fifo" ] && kill -0 "$(cat "$W/epd.pid" 2>/dev/null)" 2>/dev/null || return 0
    fifo_put "BADGE $1 $2 $3 $4"
}
hint() { [ "${GESTURE_HINT:-all}" = all ] && badge 800 "$POS" "$1" "$2"; return 0; }

watch_ctl() {
    [ "${GESTURE_HINT:-all}" = off ] && return 0
    ( sleep 2
      [ -e "$X/ctl/$1" ] || exit 0
      case "$1" in
          act.home) echo "[$(date +%T)] no response: $1 -> forced HOME key" >> "$AL"; send home; rm -f "$X/ctl/$1" ;;
          act.back) echo "[$(date +%T)] no response: $1 -> forced BACK key" >> "$AL"; send back; rm -f "$X/ctl/$1" ;;
          act.panel) echo "[$(date +%T)] no response: $1 -> start PanelActivity" >> "$AL"; send panel; rm -f "$X/ctl/$1" ;;
          *) echo "[$(date +%T)] no response: $1" >> "$AL"; badge 3000 "$POS" stuck "NO RESPONSE|没有响应|长按左下角返回 Kobo" ;;
      esac
    ) </dev/null >/dev/null 2>&1 &
}

# Settings overrides are a small key=value file and are needed by the fast path below (GESTURE_HINT, WIFI_PS).
[ -f "$SYS/settings.conf" ] && . "$SYS/settings.conf"

# Fast path for the hot actions. These only create a ctl file (HostService watches it with inotify),
# refresh the idle timestamp or toggle Wi-Fi PS. Skip sourcing the 55 KB kobo.sh and the model
# profile for them: on a 2-core A53 that removes ~0.1 s from the gesture / touch-down response and
# keeps the CPU free for the foreground app at the exact moment the user is waiting for it.
case "$1" in
    hint) exit 0 ;;
    poke)
        touch "$W/lastinput" "$X/lasttouch" 2>/dev/null || true
        chmod 644 "$X/lasttouch" 2>/dev/null || true
        if [ "${WIFI_PS:-auto}" = auto ] && [ ! -f "$W/wifi.ps" ] && [ ! -f "$W/sleeping" ] && [ ! -f "$W/saver_frozen" ] && [ -w /sys/module/8723ds/parameters/rtw_power_mgnt ]; then
            ( echo 0 > /sys/module/8723ds/parameters/rtw_power_mgnt 2>/dev/null || true
              iwpriv wlan0 pm_set "lps=0" >/dev/null 2>&1 || true
              iwpriv wlan0 pm_set "ips=0" >/dev/null 2>&1 || true
              touch "$W/wifi.ps" 2>/dev/null || true ) </dev/null >/dev/null 2>&1 &
        fi
        exit 0 ;;
    eb|panel)
        _act=
        if [ "$1" = panel ]; then
            POS=t; _act=panel
        else
            POS=b
            case "$2" in
                home|appopt|back|panel) _act=$2 ;;
                switch) _act=switch; hint switch "SWITCH APPS|切换" ;;
            esac
        fi
        if [ -n "$_act" ]; then
            mkdir -p "$X/ctl" 2>/dev/null || true
            # ">" guarantees FileObserver CLOSE_WRITE (same event HostService handles for touch)
            : > "$X/ctl/act.$_act" 2>/dev/null || touch "$X/ctl/act.$_act"
            watch_ctl "act.$_act"
            exit 0
        fi ;;
esac

[ -f "$VD/boot/lib/kobo.sh" ] && . "$VD/boot/lib/kobo.sh"
_m=$(kobo_model); [ -f "$VD/models/$_m.conf" ] && . "$VD/models/$_m.conf"
kobo_light_init

frontlight() {
    cur=$(kobo_light_get)
    case "$1" in
        lightoff) want=off ;;
        lighton)  want=on ;;
        *) [ "${cur:-0}" -gt 0 ] && want=off || want=on ;;
    esac
    if [ "$want" = off ]; then
        [ "${cur:-0}" -gt 0 ] && echo "$cur" > "$W/fl.saved"
        kobo_light_set 0
    else
        [ "${cur:-0}" -gt 0 ] && return 0
        n=$(cat "$W/fl.saved" 2>/dev/null)
        case "$n" in ''|*[!0-9]*|0) n=35 ;; esac
        kobo_light_set "$n"
    fi
}

step_light() {
    cur=$(kobo_light_get)
    [ "$1" = "+" ] && n=$((cur + 10)) || n=$((cur - 10))
    [ "$n" -lt 0 ] && n=0; [ "$n" -gt 100 ] && n=100
    kobo_light_set "$n"
    hint light "LIGHT|亮度 ${n}%"
}

step_warmth() {
    cur=$(kobo_warmth_get)
    [ "$1" = "+" ] && n=$((cur + 3)) || n=$((cur - 3))
    [ "$n" -lt 0 ] && n=0; [ "$n" -gt 24 ] && n=24
    kobo_warmth_set "$n"
    hint warm "WARMTH|暖光 $((n * 100 / 24))%"
}

run_action() {
    case "$1" in
        ''|none) ;;
        back|home|panel|switch|appopt)
            # 底边上滑：直接执行，不要再亮 "返回 / 桌面" 的小按钮（每个动作都会亮 800ms）
            case "$1" in back|home) ;; panel) ;; switch) hint switch "SWITCH APPS|切换" ;; esac
            touch "$X/ctl/act.$1"; watch_ctl "act.$1" ;;
        kindle|return) hint kindle "KOBO|返回 Kobo"; send exit ;;
        clear|refresh) hint clear "REFRESH|清残影"; [ -p "$X/epd.fifo" ] && kill -0 "$(cat "$W/epd.pid" 2>/dev/null)" 2>/dev/null && fifo_put FULL ;;
        invert) hint invert "INVERT|反色"; send invert ;;
        stop) hint power "STOP|关闭 Android"; send stop ;;
        restart) hint restart "RESTART|重启 Android"; send restart ;;
        screenshot) hint camera "SCREENSHOT|截图"; send screenshot ;;
        frontlight|lighton|lightoff)
            frontlight "$1"
            [ "$(kobo_light_get)" = 0 ] && hint light "LIGHT|前光 关" || hint light "LIGHT|前光 开" ;;
        light+) step_light "+" ;;
        light-) step_light "-" ;;
        sleep) power_send sleep ;;
        wake)  power_send wake ;;
        power) power_send toggle ;;
        wifi)
            if [ "$(kobo_wifi_enabled)" = 1 ]; then hint wifi "WI-FI|Wi-Fi 关"; send "wifi 0"
            else hint wifi "WI-FI|Wi-Fi 开"; send "wifi 1"; fi ;;
        app.*)
            pkg=${1#app.}
            case "$pkg" in ''|*[!A-Za-z0-9._]*) ;; *) hint app "OPEN APP|打开应用"; echo "$pkg" > "$X/ctl/app.tmp" && mv -f "$X/ctl/app.tmp" "$X/ctl/app"; watch_ctl app ;; esac ;;
    esac
}

case "$1" in
    clear)  POS=t; run_action "${G_TWO_TAP_ACT:-clear}" ;;
    invert) POS=t; run_action "${G_TWO_LONG_ACT:-invert}" ;;
    light)  POS=l; step_light "$2" ;;
    warmth) POS=r; step_warmth "$2" ;;
    panel)  POS=t; run_action panel ;;
    tl) POS=tl; run_action "${G_TL:-none}" ;;
    tr) POS=tr; run_action "${G_TR:-none}" ;;
    bl) POS=bl; run_action "${G_BL:-kindle}" ;;
    br) POS=br; run_action "${G_BR:-none}" ;;
    eb) POS=b; run_action "$2" ;;
    keylong) POS=r; run_action "$2" ;;
    rotate) echo "$2" > "$W/rotate"; send "autorot $2" ;;
    power)  power_send toggle ;;
    sleep)  power_send sleep ;;
    wake)   power_send wake ;;
    hint)   : ;;   # vinput 在快速路径已经直接退出；保留给旧调用
esac
