# SPDX-License-Identifier: GPL-3.0-or-later
# Status reporter for VeraHome / panel on Kobo (Libra 2 / Libra Colour).

status_write() {
    type kobo_light_probe >/dev/null 2>&1 && kobo_light_probe
    bat=$(kobo_battery)
    kobo_is_charging && chg=1 || chg=0
    fl=$(kobo_light_get)
    warm=$(kobo_warmth_get)
    # 亮度诊断：值变了才记一行，方便查“前光正常但状态里是 0”
    _lf="$W/status.light"
    [ "$(cat "$_lf" 2>/dev/null)" = "$fl/${KOBO_BL_MAX:-100}" ] || { echo "$fl/${KOBO_BL_MAX:-100}" > "$_lf"; t "status: light=$fl lightmax=${KOBO_BL_MAX:-100}"; }
    wifi=$(kobo_wifi_enabled)
    _wip=$(kobo_wifi_ip)
    _wcur=$(kobo_wifi_current)
    # 有地址还不够：默认路由必须真的走 wlan0，否则是半连接/旧路由，界面会显示“已连接但没网”
    _wroute=1
    type wifi_route_ok >/dev/null 2>&1 && { wifi_route_ok || _wroute=0; }
    if [ "$wifi" = 1 ] && [ -n "$_wip" ] && [ -n "$_wcur" ] && [ "$_wroute" = 1 ]; then
        type wifi_state_write >/dev/null 2>&1 && wifi_state_write state=online "ssid=$_wcur" "ip=$_wip"
    else
        type wifi_state_write >/dev/null 2>&1 && wifi_state_write state=offline ssid="" "ip="
    fi
    slp=$(sed -n 's/^SLEEP_TIMEOUT=//p' "$SYS/settings.conf" 2>/dev/null | tail -n 1)
    case "$slp" in ''|*[!0-9]*) slp=${SLEEP_TIMEOUT:-600} ;; esac
    # 只有真的关联上、有地址、有默认路由时才把这个地址给“传输”页用；否则旧租约/半连接会显示一个打不开的地址
    if [ "$wifi" = 1 ] && [ -n "$_wip" ] && [ -n "$_wcur" ] && [ "$_wroute" = 1 ]; then lan=$_wip; else lan=; fi
    sshp=$(kobo_ssh_port)
    inv=$(sed -n 's/^KFB_INVERT=//p' "$X/settings" 2>/dev/null)
    {
        echo "battery=${bat:-0}"
        echo "charging=${chg:-0}"
        echo "light=${fl:-0}"
        echo "lightmax=${KOBO_BL_MAX:-100}"
        echo "warmth=${warm:-0}"
        echo "wifi=${wifi:-1}"
        echo "invert=${inv:-0}"
        echo "sleep=${slp:-600}"
        echo "lanip=$lan"
        echo "ssh=${sshp:-0}"
        lowmem && echo "lowmem=1" || echo "lowmem=0"
        echo "lowmem_setting=${LOWMEM:-auto}"
        echo "kindleui=$(kindle_ui_mode)"
        echo "sysversion=$(head -n 1 "$VD/VERSION" 2>/dev/null | sed 's/-.*//' | tr -cd '0-9.')"
        echo "imageclass=kobo-${MODEL_ID:-libra2}"
        echo "update_available="
        echo "memtotal_mb=$(awk '/^MemTotal:/{print int($2/1024)}' /proc/meminfo)"
        echo "memavail_mb=$(awk '/^MemAvailable:/{a=$2} /^MemFree:/{f=$2} /^Cached:/{c=$2} END{print int((a ? a : f + c) / 1024)}' /proc/meminfo)"
        kobo_has_warmth && echo "haswarmth=1" || echo "haswarmth=0"
        echo "hassleeptime=1"
        kobo_has_light && echo "haslight=1" || echo "haslight=0"
        echo "haslightauto=0"
        type bat_status_lines >/dev/null 2>&1 && bat_status_lines
        ps=$(type wifi_ps_state >/dev/null 2>&1 && wifi_ps_state)
        [ -n "$ps" ] && echo "wifips=$ps"
        echo "wifipsmode=${WIFI_PS:-auto}"
        echo "model=${MODEL_ID:-libra2}"
        echo "modelname=${MODEL_NAME:-Kobo}"
    } > "$X/ctl/status.tmp" && mv -f "$X/ctl/status.tmp" "$X/ctl/status"
}
