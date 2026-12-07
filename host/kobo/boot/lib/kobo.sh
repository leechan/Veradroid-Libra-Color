# SPDX-License-Identifier: GPL-3.0-or-later
# Kobo hardware abstraction layer (HAL) for Libra 2 (N418) and Libra Colour (N428).
# Replaces Kindle lipc/powerd/wifid calls with direct Kobo sysfs / wpa_cli / busybox helpers.

# Kobo OS 6 ships these as standalone utilities, while older firmware uses BusyBox.
unshare() {
    if [ -x /usr/bin/unshare ]; then
        /usr/bin/unshare "$@"
    else
        busybox unshare "$@"
    fi
}

nsenter() {
    if [ -x /usr/bin/nsenter ]; then
        /usr/bin/nsenter "$@"
    else
        busybox nsenter "$@"
    fi
}

kobo_model() {
    ver=$(tr -d '\r' < /mnt/onboard/.kobo/version 2>/dev/null)
    case "$ver" in
        N428*|*,00000000-0000-0000-0000-000000000390|*,00000000-0000-0000-0000-000000000394)
            echo libracolour ;;
        N418*) echo libra2 ;;
        *)
            case "$(cat /proc/device-tree/model 2>/dev/null)" in
                *"Libra Colour"*|*"Libra Color"*) echo libracolour ;;
                *"Libra 2"*) echo libra2 ;;
                *) echo libra2 ;;
            esac ;;
    esac
}

kobo_model_name() {
    case "$(kobo_model)" in
        libracolour) echo "Kobo Libra Colour" ;;
        *)           echo "Kobo Libra 2" ;;
    esac
}

kobo_model_code() {
    case "$(kobo_model)" in
        libracolour) echo N428 ;;
        *)           echo N418 ;;
    esac
}

kobo_is_mtk() {
    case "$(kobo_model)" in libracolour) return 0 ;; esac
    return 1
}

kobo_firmware() {
    awk -F, '{print $3}' /mnt/onboard/.kobo/version 2>/dev/null
}

# Battery capacity (0..100) and charging state (returns 0 if charging/external power).
kobo_battery() {
    for n in ${BATTERY_NODES:-mc13892_bat battery}; do
        p=/sys/class/power_supply/$n/capacity
        [ -r "$p" ] || continue
        v=$(cat "$p" 2>/dev/null | tr -cd '0-9')
        [ -n "$v" ] && { echo "$v"; return 0; }
    done
    for p in /sys/class/power_supply/*/capacity; do
        [ -r "$p" ] || continue
        v=$(cat "$p" 2>/dev/null | tr -cd '0-9')
        [ -n "$v" ] && { echo "$v"; return 0; }
    done
    echo 0
}

# one-line snapshot of all power_supply nodes (diagnosing wrong charge detection: a
# node that reports online=1 on battery keeps deep suspend disabled and drains it)
kobo_power_summary() {
    _s=
    for _p in /sys/class/power_supply/*; do
        [ -d "$_p" ] || continue
        _n=${_p##*/}
        _st=$(cat "$_p/status" 2>/dev/null)
        _on=$(cat "$_p/online" 2>/dev/null)
        _cp=$(cat "$_p/capacity" 2>/dev/null)
        _s="$_s $_n(status=${_st:-?} online=${_on:--} cap=${_cp:--})"
    done
    echo "${_s# }"
}

kobo_is_charging() {
    for n in ${BATTERY_NODES:-mc13892_bat battery}; do
        st=$(cat "/sys/class/power_supply/$n/status" 2>/dev/null)
        case "$st" in Charging|Full) return 0 ;; esac
    done
    for n in ${CHARGER_NODES:-acpwr usbpwr}; do
        for f in "/sys/class/power_supply/$n/online" "/sys/class/power_supply/$n/status"; do
            [ -r "$f" ] || continue
            v=$(cat "$f" 2>/dev/null)
            case "$v" in
                Charging|Full) return 0 ;;
                *) v=$(printf '%s' "$v" | tr -cd '0-9'); [ -n "$v" ] && [ "$v" -gt 0 ] 2>/dev/null && return 0 ;;
            esac
        done
    done
    # Fallback: any supply that says it is online. Skip Battery nodes: on N428
    # bd71827_bat reports online=1 ("battery present") while discharging, which
    # used to look like a charger and disabled deep suspend entirely.
    for p in /sys/class/power_supply/*/online; do
        d=${p%/online}
        [ "$(cat "$d/type" 2>/dev/null)" = Battery ] && continue
        case "${d##*/}" in *bat*) continue ;; esac
        v=$(cat "$p" 2>/dev/null | tr -cd '0-9')
        [ -n "$v" ] && [ "$v" -gt 0 ] 2>/dev/null && return 0
    done
    return 1
}

# On the Libra Colour, Nickel normally owns the small status LED. While
# Android is running, clear a latched LED only when external power is absent.
kobo_status_led_sync() {
    local led=/sys/class/leds/LED online brightness trigger
    [ "${MODEL_ID:-}" = libracolour ] || return 0
    [ -r /sys/class/power_supply/ac/online ] && [ -w "$led/brightness" ] || return 0
    online=$(cat /sys/class/power_supply/ac/online) || return 0
    case "$online" in
        1) kobo_status_led_restore; return 0 ;;
        0) ;;
        *) return 0 ;;
    esac
    brightness=$(cat "$led/brightness") || return 0
    case "$brightness" in ''|*[!0-9]*) return 0 ;; esac
    [ "$brightness" -gt 0 ] || return 0
    if [ ! -f "$W/status-led" ]; then
        trigger=$(sed -n 's/.*\[\([^]]*\)\].*/\1/p' "$led/trigger" 2>/dev/null)
        printf '%s %s\n' "${trigger:-none}" "$brightness" > "$W/status-led" || return 0
    fi
    if printf '0\n' > "$led/brightness"; then t "status LED: cleared on battery"; fi
}

kobo_status_led_restore() {
    local led=/sys/class/leds/LED trigger brightness
    [ -r "$W/status-led" ] && [ -w "$led/brightness" ] || return 0
    read -r trigger brightness < "$W/status-led" || return 0
    case "$brightness" in ''|*[!0-9]*) return 0 ;; esac
    printf '%s\n' "$brightness" > "$led/brightness" || return 0
    case "$trigger" in
        none|''|*[!a-zA-Z0-9_-]*) ;;
        *) [ -w "$led/trigger" ] && printf '%s\n' "$trigger" > "$led/trigger" ;;
    esac
    rm -f "$W/status-led"
}

# Frontlight brightness: 0..100 via /sys/class/backlight/<FL_COLD>/brightness
# ComfortLight PRO color mixer: 0..10, inverted (10 = coolest / 0 warmth, 0 = warmest / 24 warmth).
# Paths and range come from the model profile (FL_COLD / FL_WARM / FL_MAX).
KOBO_BL_BRIGHT=/sys/class/backlight/mxc_msp430.0/brightness
KOBO_BL_MAX=100
KOBO_BL_COLOR=/sys/class/backlight/lm3630a_led/color
KOBO_BL_COLOR_MAX=10

kobo_light_init() {
    KOBO_BL_BRIGHT=/sys/class/backlight/${FL_COLD:-mxc_msp430.0}/brightness
    KOBO_BL_COLOR=/sys/class/backlight/${FL_WARM:-lm3630a_led}/color
    KOBO_BL_MAX=${FL_MAX:-100}
    KOBO_BL_COLOR_MAX=10
}
kobo_light_init

# 亮度持久化：/tmp 掉电即失，电源循环后靠这里恢复（写卡只在值变化时发生）
kobo_light_state() {
    _d="${VD:-/mnt/onboard/.adds/Veradroid-LibraColour}/state"
    [ -d "$_d" ] || mkdir -p "$_d" 2>/dev/null
    echo "$_d/fl.last"
}

# 节点探测（每个工作会话一次）：面板亮度显示 0 时用来判断是不是节点/读数问题
kobo_light_probe() {
    [ -n "$W" ] || return 0
    [ -f "$W/light.probe.v2" ] && return 0
    mkdir -p "$W" 2>/dev/null
    : > "$W/light.probe.v2" 2>/dev/null || return 0
    _p="backlight dirs: $(ls /sys/class/backlight 2>/dev/null | tr '\n' ' ')"
    for _d in /sys/class/backlight/*; do
        [ -d "$_d" ] || continue
        _p="$_p | $(basename "$_d") max=$(cat "$_d/max_brightness" 2>/dev/null) cur=$(cat "$_d/brightness" 2>/dev/null) w=$([ -w "$_d/brightness" ] && echo 1 || echo 0)"
    done
    type t >/dev/null 2>&1 && t "$_p"
    type t >/dev/null 2>&1 && t "light.probe: cold=$KOBO_BL_BRIGHT($([ -r "$KOBO_BL_BRIGHT" ] && echo rw || echo missing)) warm=$KOBO_BL_COLOR($([ -r "$KOBO_BL_COLOR" ] && echo rw || echo missing)) max=$KOBO_BL_MAX"
    return 0
}

kobo_has_light() { [ -w "$KOBO_BL_BRIGHT" ]; }
kobo_has_warmth() { [ -w "$KOBO_BL_COLOR" ]; }

kobo_light_get() {
    [ -r "$KOBO_BL_BRIGHT" ] || { echo 0; return 1; }
    v=$(cat "$KOBO_BL_BRIGHT" 2>/dev/null | tr -cd '0-9')
    echo "${v:-0}"
}

kobo_light_set() {
    v=$1
    case "$v" in ''|*[!0-9]*) return 1 ;; esac
    [ "$v" -lt 0 ] && v=0
    [ "$v" -gt "$KOBO_BL_MAX" ] && v=$KOBO_BL_MAX
    [ -w "$KOBO_BL_BRIGHT" ] && printf '%d\n' "$v" > "$KOBO_BL_BRIGHT" 2>/dev/null
    t "light: set $v (node=$KOBO_BL_BRIGHT)"
    # 记住最后一次非零亮度：唤醒时驱动偶尔会把亮度清成 0，靠它兜底
    if [ "$v" -gt 0 ]; then
        [ -n "$W" ] && echo "$v" > "$W/fl.last" 2>/dev/null
        _sf=$(kobo_light_state)
        [ "$(cat "$_sf" 2>/dev/null)" = "$v" ] || echo "$v" > "$_sf" 2>/dev/null
    fi
    return 0
}

# 开机/重启后：节点读到 0（掉电后驱动归零）时，用记住的亮度恢复
kobo_light_restore() {
    [ "$(kobo_light_get)" = 0 ] || return 0
    for _f in "$W/fl.last" "$(kobo_light_state)" "$W/sleep.fl"; do
        [ -f "$_f" ] || continue
        _v=$(tr -cd '0-9' < "$_f" 2>/dev/null)
        if [ -n "$_v" ] && [ "$_v" -gt 0 ]; then
            kobo_light_set "$_v" && t "light: restored $_v from $_f"
            return 0
        fi
    done
    # 都没有记录时，用 Kobo 自己的前光设置（Nickel 的 FrontLightLevel）
    _cfg=/mnt/onboard/.kobo/Kobo/Kobo\ eReader.conf
    if [ -r "$_cfg" ]; then
        _v=$(sed -n 's/^FrontLightLevel=//p' "$_cfg" | tail -n 1 | tr -cd '0-9')
        if [ -n "$_v" ] && [ "$_v" -gt 0 ]; then
            kobo_light_set "$_v" && t "light: restored $_v from kobo conf"
            return 0
        fi
    fi
    return 0
}

# VeraHome warmth scale is 0..24 (0 = cool, 24 = warmest).
# Kobo lm3630a_led/color is 10..0 (10 = cool, 0 = warmest).
kobo_warmth_get() {
    [ -r "$KOBO_BL_COLOR" ] || { echo 0; return 1; }
    raw=$(cat "$KOBO_BL_COLOR" 2>/dev/null | tr -cd '0-9')
    [ -n "$raw" ] || { echo 0; return 1; }
    [ "$raw" -gt "$KOBO_BL_COLOR_MAX" ] && raw=$KOBO_BL_COLOR_MAX
    inv=$(( KOBO_BL_COLOR_MAX - raw ))
    echo $(( (inv * 24 + KOBO_BL_COLOR_MAX / 2) / KOBO_BL_COLOR_MAX ))
}

kobo_warmth_set() {
    v=$1
    case "$v" in ''|*[!0-9]*) return 1 ;; esac
    [ "$v" -lt 0 ] && v=0
    [ "$v" -gt 24 ] && v=24
    inv=$(( (v * KOBO_BL_COLOR_MAX + 12) / 24 ))
    raw=$(( KOBO_BL_COLOR_MAX - inv ))
    [ "$raw" -lt 0 ] && raw=0
    [ "$raw" -gt "$KOBO_BL_COLOR_MAX" ] && raw=$KOBO_BL_COLOR_MAX
    [ -w "$KOBO_BL_COLOR" ] && printf '%d\n' "$raw" > "$KOBO_BL_COLOR" 2>/dev/null
}

# Wi-Fi helpers (wlan0 + wpa_cli)
kobo_wifi_if() { echo "${WIFI_IF:-wlan0}"; }

# wpa_cli 有上限：supplicant 卡住时它会一直等，把 status/list_networks 和连接收尾一起拖死几分钟
kobo_wpa() {
    if type vd_timeout >/dev/null 2>&1; then vd_timeout 2 wpa_cli "$@"; else wpa_cli "$@"; fi
}

kobo_wifi_ip() {
    dev=$(kobo_wifi_if)
    # 唤醒/重启后 wlan0 上常留着上一次的地址，但 oper=down / supplicant=SCANNING。
    # 以前这里直接回退 ifconfig，会把旧地址当成当前 IP：boot ensure/面板就误以为
    # 已经连上，跳过自动选网，实际没有默认路由、上不了网。
    [ "$(cat /sys/class/net/$dev/operstate 2>/dev/null)" = up ] || return 1
    # 没有默认路由时同样不算“有网”（DHCP 还没完成或路由还没恢复）。
    ip route 2>/dev/null | awk '$1 == "default" { f = 1 } END { exit !f }' || return 1
    # 先问内核：默认路由实际用哪个源地址。重装/换租约后 wlan0 上可能还留着旧地址
    #（例如旧 .109 还在，新 DHCP 是 .108），ifconfig 取第一条会把旧地址当成当前 IP。
    src=$(ip route get 1.1.1.1 2>/dev/null | awk '{ for (i = 1; i <= NF; i++) if ($i == "src") { print $(i + 1); exit } }')
    [ -n "$src" ] && { printf '%s\n' "$src"; return 0; }
    ifconfig "$dev" 2>/dev/null | sed -n 's/.*inet addr:\([0-9.]*\).*/\1/p' | head -n 1
}

kobo_wifi_enabled() {
    dev=$(kobo_wifi_if)
    # 用户在面板里关掉 Wi-Fi 时写的是 wifi.off；接口/驱动可能还留着 up，必须以此为准，
    # 否则状态下发回 1，面板开关会自己弹回“开”。
    [ -n "${SYS:-}" ] && [ -f "$SYS/wifi.off" ] && { echo 0; return 0; }
    [ -d "/sys/class/net/$dev" ] || { echo 0; return 0; }
    # “开/关”是用户意图，不是“有没有连上”：接口在、且没被用户关掉就算开。
    # 以前这里按 operstate/IP 判断，正在连接时会返回 0，面板开关就自己弹回“关”。
    echo 1
}

# Report active SSH server listening port (e.g. 2222 for KOReader dropbear, 22 for sshd), or 0 if not running.
kobo_ssh_port() {
    if pidof dropbear >/dev/null 2>&1 || pidof sshd >/dev/null 2>&1; then
        if awk 'NR>1 && $4=="0A" && $2 ~ /:08AE$/ { found=1; exit } END { exit !found }' /proc/net/tcp 2>/dev/null; then
            echo 2222; return 0
        fi
        if awk 'NR>1 && $4=="0A" && $2 ~ /:0016$/ { found=1; exit } END { exit !found }' /proc/net/tcp 2>/dev/null; then
            echo 22; return 0
        fi
        p=$(netstat -tln 2>/dev/null | awk '$6=="LISTEN" && $4 ~ /:[0-9]+$/ { sub(/.*:/, "", $4); if ($4==2222 || $4==22) { print $4; exit } }')
        [ -n "$p" ] && { echo "$p"; return 0; }
    fi
    echo 0
}

kobo_wifi_set() { # $1 = 0|1
    dev=$(kobo_wifi_if)
    if [ "$1" = 0 ]; then
        cp -a /etc/resolv.conf /tmp/vd-resolv.bak 2>/dev/null || true
        if [ -x /sbin/dhcpcd ]; then
            /sbin/dhcpcd -k "$dev" >/dev/null 2>&1 || true
        fi
        killall -q -TERM udhcpc dhcpcd 2>/dev/null || true
        command -v wpa_cli >/dev/null 2>&1 && wpa_cli -i "$dev" terminate >/dev/null 2>&1 || true
        killall -q -TERM wpa_supplicant 2>/dev/null || true
        usleep 200000
        rm -f "/var/run/wpa_supplicant/$dev"
        ifconfig "$dev" down 2>/dev/null || true
        # Only unload SDIO modules on models that load them out-of-tree (i.MX6).
        # MTK combo Wi-Fi is built into 4.9.77; leaving it loaded keeps the
        # interface recoverable without a full driver re-init.
        if [ -n "${WIFI_MODULES:-}" ]; then
            wdir=${WIFI_KO_DIR:-/drivers/mx6sll-ntx/wifi}
            rev=
            for n in $WIFI_MODULES; do rev="$n $rev"; done
            for n in $rev; do
                if grep -q "^$n " /proc/modules 2>/dev/null; then
                    usleep 200000
                    rmmod "$n" >/dev/null 2>&1 || true
                fi
            done
        fi
        [ -s /tmp/vd-resolv.bak ] && [ ! -s /etc/resolv.conf ] && mv -f /tmp/vd-resolv.bak /etc/resolv.conf 2>/dev/null || rm -f /tmp/vd-resolv.bak
    elif [ "$1" = 1 ]; then
        if [ -n "${WIFI_MODULES:-}" ]; then
            wdir=${WIFI_KO_DIR:-/drivers/mx6sll-ntx/wifi}
            for n in $WIFI_MODULES; do
                if ! grep -q "^$n " /proc/modules 2>/dev/null && [ -f "$wdir/$n.ko" ]; then
                    insmod "$wdir/$n.ko" >/dev/null 2>&1 || true
                    usleep 250000
                fi
            done
            sleep 1
        fi
        # MTK：深睡/关 Wi-Fi 后 wlan0 不存在，先把芯片重新上电，否则后面 supplicant 必然起不来
        if [ ! -d "/sys/class/net/$dev" ] && [ -e /dev/wmtWifi ]; then
            wifi_interface_recover || true
            dev=$(kobo_wifi_if)
        fi
        ifconfig "$dev" up 2>/dev/null || true
        t "wifi: up iface=$([ -d /sys/class/net/$dev ] && echo yes || echo no) oper=$(cat /sys/class/net/$dev/operstate 2>/dev/null) mods=$(grep -iE 'wlan|mtk|mt76|gen4' /proc/modules 2>/dev/null | cut -d' ' -f1 | tr '\n' ' ')"
        if ! kobo_wpa_ensure >/dev/null 2>&1; then t "wifi: wpa_supplicant could not start"; fi
        command -v wpa_cli >/dev/null 2>&1 && wpa_cli -i "$dev" reconnect >/dev/null 2>&1 || true
        # Wait for the supplicant to associate before asking for a lease.
        # A sleepy AP can stay in SCANNING for a while: nudge it twice, but don't burn 40 seconds here
        # (this whole function runs on boot and wake; a long wait makes the UI feel dead).
        i=0
        while [ $i -lt 15 ]; do
            st=$(kobo_wpa -i "$dev" status 2>/dev/null | sed -n 's/^wpa_state=//p')
            case "$st" in COMPLETED|ASSOCIATED) break ;; esac
            if [ $i -eq 5 ] || [ $i -eq 10 ]; then
                wpa_cli -i "$dev" reassociate >/dev/null 2>&1 || true
            fi
            sleep 1; i=$((i + 1))
        done
        t "wifi: state=${st:-?} after ${i}s"
        if [ -x /sbin/dhcpcd ]; then
            /sbin/dhcpcd -t 15 "$dev" >/dev/null 2>&1 || true
        else
            udhcpc -S -i "$dev" -s /etc/udhcpc.d/default.script -b -q >/dev/null 2>&1 || true
        fi
        # Wait for the lease; retry once for a slow AP
        i=0
        while [ $i -lt 10 ]; do
            [ -n "$(kobo_wifi_ip)" ] && break
            sleep 1; i=$((i + 1))
        done
        if [ -z "$(kobo_wifi_ip)" ]; then
            wpa_cli -i "$dev" reassociate >/dev/null 2>&1 || true
            sleep 3
            if [ -x /sbin/dhcpcd ]; then
                /sbin/dhcpcd -k "$dev" >/dev/null 2>&1 || true
                /sbin/dhcpcd -t 15 "$dev" >/dev/null 2>&1 || true
            fi
            i=0
            while [ $i -lt 12 ]; do
                [ -n "$(kobo_wifi_ip)" ] && break
                sleep 1; i=$((i + 1))
            done
        fi
        t "wifi: ip=$(kobo_wifi_ip)" 
    fi
}

kobo_wpa_conf() {
    # Kobo 的 /etc 在只读 rootfs 上：wpa_cli save_config 写不进去，新输入的密码只在内存里，
    # supplicant 一重启（唤醒 / 射频循环 / 重启）就没了，表现为“连过一次，之后不记住也不自动重连”。
    # 改用 VeraDroid 自己可写的配置（/mnt/onboard 可写）；第一次运行时从系统/Nickel 的配置复制，保留已有网络。
    own=$VD/state/wpa_supplicant.conf
    if [ ! -s "$own" ]; then
        mkdir -p "$VD/state" 2>/dev/null || true
        for c in /etc/wpa_supplicant/wpa_supplicant.conf /etc/wpa_supplicant.conf /mnt/onboard/.kobo/wpa_supplicant.conf; do
            if [ -f "$c" ]; then
                cp -f "$c" "$own" 2>/dev/null || true
                [ -s "$own" ] && break
            fi
        done
        # 没有任何旧配置：建一个最小可写的配置，supplicant 才能 save_config
        [ -s "$own" ] || printf 'ctrl_interface=/var/run/wpa_supplicant\nupdate_config=1\n' > "$own" 2>/dev/null || true
    fi
    # save_config 需要 update_config=1；旧配置里没有就补上，否则新密码还是存不进去
    if [ -f "$own" ] && ! grep -q '^[[:space:]]*update_config=1' "$own" 2>/dev/null; then
        echo 'update_config=1' >> "$own" 2>/dev/null || true
    fi
    [ -f "$own" ] && { echo "$own"; return 0; }
    for c in /etc/wpa_supplicant/wpa_supplicant.conf /etc/wpa_supplicant.conf /mnt/onboard/.kobo/wpa_supplicant.conf; do
        [ -f "$c" ] && { echo "$c"; return 0; }
    done
    echo /etc/wpa_supplicant/wpa_supplicant.conf
}

kobo_wpa_ensure() {
    drv=${1:-nl80211}
    dev=$(kobo_wifi_if)
    sock=/var/run/wpa_supplicant/$dev
    # A socket left behind after a sleep/Wi-Fi-off cycle is not a live supplicant.
    # Check the process too, otherwise every later connect silently fails.
    if [ -S "$sock" ] && pidof wpa_supplicant >/dev/null 2>&1; then return 0; fi
    [ -S "$sock" ] && rm -f "$sock"
    conf=$(kobo_wpa_conf)
    t "wifi: ensure dev=$dev iface=$([ -d /sys/class/net/$dev ] && echo yes || echo no) oper=$(cat /sys/class/net/$dev/operstate 2>/dev/null) conf=$conf wpa=$(command -v wpa_supplicant)"
    [ -f "$conf" ] || { t "wifi: wpa config missing"; return 1; }
    command -v rfkill >/dev/null 2>&1 && rfkill unblock wifi 2>/dev/null || true
    mkdir -p /var/run/wpa_supplicant 2>/dev/null || true
    killall -q -TERM wpa_supplicant 2>/dev/null || true
    usleep 400000
    killall -q -KILL wpa_supplicant 2>/dev/null || true
    rm -f "$sock"
    _werr=$(wpa_supplicant -D "$drv" -s -i "$dev" -c "$conf" -C /var/run/wpa_supplicant -B 2>&1)
    _wrc=$?
    if [ "$_wrc" != 0 ]; then t "wifi: wpa start rc=$_wrc err=$_werr"; return 1; fi
    i=0
    while [ $i -lt 15 ]; do
        [ -S "$sock" ] && pidof wpa_supplicant >/dev/null 2>&1 && return 0
        usleep 200000; i=$((i + 1))
    done
    return 1
}

# 连不上时留一份现场：模块、固件消息、supplicant 状态都记到 logs/wifi-diag.txt
wifi_diag() {
    f="$VD/logs/wifi-diag.txt"
    mkdir -p "$VD/logs" 2>/dev/null || true
    [ -f "$f" ] && [ "$(wc -c < "$f" 2>/dev/null || echo 0)" -gt 262144 ] && mv -f "$f" "$f.1" 2>/dev/null || true
    dev=$(kobo_wifi_if)
    {
        echo "=== $(date '+%F %T') $* ==="
        echo "--- modules"; grep -E 'wlan_drv|wmt_|cfg80211|mtk' /proc/modules 2>/dev/null
        echo "--- module files"
        for d in /lib/modules/$(uname -r) /usr/lib/modules/$(uname -r) /drivers; do
            [ -d "$d" ] || continue
            find "$d" -maxdepth 8 \( -name 'wlan_drv_gen4m.ko*' -o -name 'wmt_chrdev_wifi.ko*' -o -name 'wmt_drv.ko*' \) 2>/dev/null | head -n 10
        done
        echo "--- dmesg (wifi/wmt)"
        dmesg 2>/dev/null | grep -i -E 'wlan|wifi|wmt|stp|conninfra|8723|cfg80211' | tail -n 60
        echo "--- scan"
        wpa_cli -i "$dev" scan >/dev/null 2>&1
        sleep 3
        kobo_wpa -i "$dev" scan_results 2>&1 | head -n 25
        echo "--- addr / route"
        ip -4 addr show dev "$dev" 2>&1 | head -n 5
        ip route 2>&1 | head -n 5
        echo "--- ping"
        gw=$(ip route 2>/dev/null | awk '$1 == "default" { for (i = 1; i < NF; i++) if ($i == "via") { print $(i + 1); exit } }')
        [ -n "$gw" ] && ping -c 1 -W 2 "$gw" >/dev/null 2>&1 && echo "gw $gw ok" || echo "gw ${gw:-?} unreachable"
        ping -c 1 -W 2 223.5.5.5 >/dev/null 2>&1 && echo "dns 223.5.5.5 ok" || echo "dns 223.5.5.5 unreachable"
        echo "--- scan bands"
        kobo_wpa -i "$dev" scan_results 2>/dev/null | awk 'NR > 1 { if ($2 < 3000) a++; else b++ } END { print "2.4G=" a+0 " 5G=" b+0 }'
        echo "--- reg"
        iw reg get 2>&1 | head -n 6
        echo "--- networks"
        wpa_cli -i "$dev" list_networks 2>&1 | head -n 15
        echo "--- supplicant"
        kobo_wpa -i "$dev" status 2>&1 | head -n 20
        echo "--- iface"
        ifconfig "$dev" 2>&1 | head -n 5
        echo
    } >> "$f" 2>/dev/null
}

# MTK 组合芯片的射频电源：/dev/wmtWifi 写 0 = 关，写 1 = 开（Android 的 wifi HAL 也是这么做的）。
# 这一步不动内核模块，可以反复用：唤醒后/连接失败时先试它。
wifi_wmt_off() {
    [ -e /dev/wmtWifi ] || return 1
    ( printf '0' > /dev/wmtWifi ) 2>/dev/null || return 1
    sleep 1
    return 0
}
# 唤醒后 wlan0 消失、只能重启才能恢复的根因（dmesg 实测）：
#   深睡 echo mem 时内核 wmt_core_suspend 自己 "Turning off WIFI / BT"，整颗 MTK 芯片断电，
#   但 wmt_chrdev_wifi 里的“已上电”标志没有清零。之后单写 1 会被当成“已经开着”直接忽略，
#   芯片也不会被重新拉起来，wlan0 就再也回不来。
# 修法照 Nickel（KOReader 的 enable-wifi.sh 有同样记录）：
#   1) 接口不在时先写 0，把 chrdev 的标志复位；
#   2) 用 wmt_dbg 的 LPBK 功能关/开一次，把整颗芯片重新上电并加载固件；
#   3) 最后写 1 打开 Wi-Fi 功能，驱动重新注册 wlan0。
wifi_wmt_chip_on() {
    [ -w /proc/driver/wmt_dbg ] || return 1
    ( echo 0xDB9DB9 > /proc/driver/wmt_dbg; echo "7 9 0" > /proc/driver/wmt_dbg ) 2>/dev/null
    sleep 1
    # 这一步会阻塞约 1.3 秒（芯片上电 + 回环测试）
    ( echo 0xDB9DB9 > /proc/driver/wmt_dbg; echo "7 9 1" > /proc/driver/wmt_dbg ) 2>/dev/null
    return 0
}
wifi_wmt_on() {
    [ -e /dev/wmtWifi ] || return 1
    _wdev=$(kobo_wifi_if)
    if [ ! -d "/sys/class/net/$_wdev" ]; then
        ( printf '0' > /dev/wmtWifi ) 2>/dev/null || true
        usleep 300000
    fi
    wifi_wmt_chip_on || true
    ( printf '1' > /dev/wmtWifi ) 2>/dev/null || return 1
    sleep 1
    return 0
}

# 以前每次恢复都 killall -KILL wmt_launcher。如果它是开机就跑的那个守护进程，杀掉后
# 芯片再也无法上电（固件下载要靠它），只能重启整机。现在只清掉多出来的副本，保留最早的一个。
wifi_wmt_launcher_dedupe() {
    _wl=$(pidof wmt_launcher 2>/dev/null | tr ' ' '\n' | grep . | sort -n)
    [ "$(printf '%s\n' "$_wl" | grep -c .)" -gt 1 ] || return 0
    for _wp in $(printf '%s\n' "$_wl" | sed 1d); do kill -KILL "$_wp" 2>/dev/null || true; done
    t "wifi: removed duplicate wmt_launcher (kept $(printf '%s\n' "$_wl" | head -n 1))"
}

# 射频/模块恢复只允许一个在跑：唤醒后的后台恢复和用户点 Wi-Fi 页经常同时触发，
# 两个 WMT off/on 叠在一起会把刚起来的 supplicant 又打断。
wifi_recover_lock() {
    [ "${WIFI_RECOVER_HELD:-0}" = 1 ] && return 0
    _i=0
    while ! mkdir "$W/wifi.recover.lock" 2>/dev/null; do
        _t0=$(cat "$W/wifi.recover.lock/t" 2>/dev/null)
        _now=$(date +%s)
        case "$_t0" in
            ''|*[!0-9]*) rm -rf "$W/wifi.recover.lock" 2>/dev/null ;;
            *) [ $((_now - _t0)) -gt 120 ] && { t "wifi: stale recover lock, cleared"; rm -rf "$W/wifi.recover.lock" 2>/dev/null; } ;;
        esac
        _i=$((_i + 1))
        [ "$_i" -gt 20 ] && return 1
        usleep 250000
    done
    date +%s > "$W/wifi.recover.lock/t" 2>/dev/null
    WIFI_RECOVER_HELD=1
    return 0
}
wifi_recover_unlock() { WIFI_RECOVER_HELD=0; rm -rf "$W/wifi.recover.lock" 2>/dev/null; }

# 只做射频断电/上电 + 重启 supplicant，不卸模块：能救「射频卡住/扫不到」的大多数情况。
wifi_radio_cycle() {
    dev=$(kobo_wifi_if)
    wifi_recover_lock || { t "wifi: radio cycle skipped (another recovery running)"; return 0; }
    t "wifi: radio cycle (WMT off/on, no module unload)"
    command -v wpa_cli >/dev/null 2>&1 && wpa_cli -i "$dev" terminate >/dev/null 2>&1 || true
    killall -q -TERM wpa_supplicant 2>/dev/null || true
    usleep 300000
    killall -q -KILL wpa_supplicant 2>/dev/null || true
    # 多个 wmt_launcher 会互相抢设备（dmesg: WMT_open wait_event_timeout -EIO）；
    # 只清掉多余的副本，绝不杀光（杀光后芯片无法再上电）。
    wifi_wmt_launcher_dedupe
    usleep 300000
    ifconfig "$dev" down 2>/dev/null || true
    rm -f "/var/run/wpa_supplicant/$dev"
    wifi_wmt_off
    sleep 1
    wifi_wmt_on
    ifconfig "$dev" up 2>/dev/null || true
    kobo_wpa_ensure >/dev/null 2>&1 || true
    command -v wpa_cli >/dev/null 2>&1 && wpa_cli -i "$dev" reconnect >/dev/null 2>&1 || true
    sleep 2
    t "wifi: radio cycle done iface=$([ -d /sys/class/net/$dev ] && echo yes || echo no)"
    wifi_recover_unlock
}

# 长时间休眠后 MTK 组合 Wi-Fi 有时整个卡住：supplicant 起得来，但扫不到 / 连不上、拿不到地址。
# 把接口彻底 down/up 一次、清掉旧 socket 再重启 supplicant，多数情况下能救回来。
wifi_hard_recover() {
    dev=$(kobo_wifi_if)
    wifi_recover_lock || { t "wifi: hard recover skipped (another recovery running)"; return 0; }
    t "wifi: hard recover on $dev"
    command -v wpa_cli >/dev/null 2>&1 && wpa_cli -i "$dev" terminate >/dev/null 2>&1 || true
    killall -q -TERM wpa_supplicant 2>/dev/null || true
    usleep 300000
    killall -q -KILL wpa_supplicant 2>/dev/null || true
    wifi_wmt_launcher_dedupe
    usleep 200000
    rm -f "/var/run/wpa_supplicant/$dev"
    ifconfig "$dev" down 2>/dev/null || true
    wifi_wmt_off
    wifi_wmt_on
    ifconfig "$dev" up 2>/dev/null || true
    sleep 1
    kobo_wpa_ensure >/dev/null 2>&1 || t "wifi: hard recover: supplicant restart failed"
    command -v wpa_cli >/dev/null 2>&1 && wpa_cli -i "$dev" reconnect >/dev/null 2>&1 || true
    # 唤醒后 nl80211 有时扫不到任何 AP（scan 一直超时），换 wext 再试一次
    sleep 2
    if ! wifi_scan_ok; then
        t "wifi: hard recover: no scan results, retrying supplicant with wext"
        kobo_wpa_ensure wext >/dev/null 2>&1 || t "wifi: hard recover: wext supplicant failed"
        command -v wpa_cli >/dev/null 2>&1 && wpa_cli -i "$dev" reconnect >/dev/null 2>&1 || true
    else
        t "wifi: hard recover: scan sees APs"
    fi
    wifi_recover_unlock
}

# 唤醒后这个 MTK 驱动经常只能扫到 5GHz：如果同名 -5G 网络已经保存过，就直接切过去
wifi_try_saved_5g() {
    dev=$(kobo_wifi_if)
    command -v wpa_cli >/dev/null 2>&1 || return 1
    cur=$(kobo_wifi_current)
    [ -n "$cur" ] || return 1
    case "$cur" in *-5G) return 1 ;; esac
    nid=$(wpa_cli -i "$dev" list_networks 2>/dev/null | awk -F'\t' -v s="$cur-5G" 'NR > 1 && $2 == s { print $1; exit }')
    [ -n "$nid" ] || return 1
    wpa_cli -i "$dev" scan >/dev/null 2>&1
    sleep 3
    kobo_wpa -i "$dev" scan_results 2>/dev/null | grep -q "	$cur-5G$" || return 1
    t "wifi: 2.4G not visible, switching to saved $cur-5G"
    wpa_cli -i "$dev" select_network "$nid" >/dev/null 2>&1
}

# 彻底重启 MTK 组合 Wi-Fi：按依赖顺序卸掉 4 个模块（含蓝牙那个，否则 wmt_drv 卸不掉），
# 再按依赖顺序装回来。中途任何一步失败就回滚（把已卸的装回去），不会把 wlan0 弄丢。
WIFI_KO_DIR_MTK=/drivers/mt8113t-ntx/mt66xx
wifi_stack_load_missing() {
    for m in wmt_drv wmt_chrdev_wifi wmt_cdev_bt wlan_drv_gen4m; do
        if ! grep -q "^$m " /proc/modules 2>/dev/null; then
            insmod "$WIFI_KO_DIR_MTK/$m.ko" 2>/dev/null || t "wifi: insmod $m failed"
        fi
        sleep 1
    done
}

wifi_stack_restart() {
    # !!! 危险：这台 MTK 机器上 rmmod 后 wlan0 不会再出现，系统会退回 Kobo（用户实测 2026-12-05）。
    # 不要在任何自动恢复路径里调用。保留函数只作调试参考；默认走 wifi_interface_recover /
    # wifi_radio_cycle（不卸模块）。
    # 只有在 wlan0 真的不见了（模块加载失败）时才走这里。
    # 关键顺序：先经 WMT 把射频断电（释放 consys 电源 GPIO），再卸模块；
    # 否则重装后会出现 "WMT turn on WIFI fail / pwr_on fail(-3)"，只能重启整机。
    dev=$(kobo_wifi_if)
    for m in wlan_drv_gen4m wmt_chrdev_wifi wmt_cdev_bt wmt_drv; do
        [ -f "$WIFI_KO_DIR_MTK/$m.ko" ] || { t "wifi restart: $m.ko missing"; return 1; }
    done
    t "wifi: full module restart (radio off first)"
    command -v wpa_cli >/dev/null 2>&1 && wpa_cli -i "$dev" terminate >/dev/null 2>&1 || true
    killall -q -TERM wpa_supplicant 2>/dev/null || true
    usleep 300000
    killall -q -KILL wpa_supplicant wmt_launcher 2>/dev/null || true
    ifconfig "$dev" down 2>/dev/null || true
    rm -f "/var/run/wpa_supplicant/$dev"
    if ! wifi_wmt_off; then
        t "wifi restart: no /dev/wmtWifi, trying module reload anyway"
    fi
    sleep 2
    for m in wlan_drv_gen4m wmt_chrdev_wifi wmt_cdev_bt wmt_drv; do
        rmmod "$m" 2>/dev/null || true
        if grep -q "^$m " /proc/modules 2>/dev/null; then
            t "wifi restart: cannot unload $m, falling back to radio cycle"
            wifi_wmt_on
            wifi_radio_cycle
            return 1
        fi
        sleep 1
    done
    wifi_stack_load_missing
    _i=0
    while [ ! -d "/sys/class/net/$dev" ] && [ "$_i" -lt 15 ]; do sleep 1; _i=$((_i + 1)); done
    if [ ! -d "/sys/class/net/$dev" ]; then
        t "wifi restart: $dev did not appear after ${_i}s; trying WMT power on anyway"
        wifi_wmt_on
        _i=0
        while [ ! -d "/sys/class/net/$dev" ] && [ "$_i" -lt 10 ]; do sleep 1; _i=$((_i + 1)); done
    fi
    if [ ! -d "/sys/class/net/$dev" ]; then
        t "wifi restart: $dev still missing (modules: $(grep -E 'wlan_drv|wmt_' /proc/modules | cut -d' ' -f1 | tr '\n' ' '))"
        return 1
    fi
    wifi_wmt_on
    ifconfig "$dev" up 2>/dev/null || true
    kobo_wpa_ensure >/dev/null 2>&1 || t "wifi restart: supplicant failed"
    command -v wpa_cli >/dev/null 2>&1 && wpa_cli -i "$dev" reconnect >/dev/null 2>&1 || true
    t "wifi restart: stack back up"
    return 0
}

# 接口整个不见了：只把 WMT 射频重新上电，等驱动把 wlan0 带回来。
# 绝不 rmmod/insmod：这台 MTK 机器上重载后 wlan0 不再出现，系统会退回 Kobo（用户实测）。
wifi_interface_recover() {
    dev=$(kobo_wifi_if)
    [ -d "/sys/class/net/$dev" ] && return 0
    [ -e /dev/wmtWifi ] || return 1
    _irh=${WIFI_RECOVER_HELD:-0}
    wifi_recover_lock || { t "wifi: interface recover skipped (another recovery running)"; return 1; }
    t "wifi: interface missing, WMT reset + chip power on (no module reload)"
    wifi_wmt_on || true
    _i=0
    while [ ! -d "/sys/class/net/$dev" ] && [ "$_i" -lt 15 ]; do sleep 1; _i=$((_i + 1)); done
    if [ ! -d "/sys/class/net/$dev" ]; then
        t "wifi: interface still missing, retrying WMT off/on"
        wifi_wmt_off || true
        wifi_wmt_on || true
        _i=0
        while [ ! -d "/sys/class/net/$dev" ] && [ "$_i" -lt 15 ]; do sleep 1; _i=$((_i + 1)); done
    fi
    [ "$_irh" = 1 ] || wifi_recover_unlock
    [ -d "/sys/class/net/$dev" ] && t "wifi: interface back after ${_i}s" || t "wifi: interface still missing"
    [ -d "/sys/class/net/$dev" ]
}

# “强恢复”= 干净的射频循环（清掉泄漏的 wmt_launcher，再 WMT off/on）+ 重启 supplicant。
# 不重载内核模块。名字保留是为了兼容其余调用点。
wifi_full_recover() {
    wifi_radio_cycle
}

# 扫一次：3 秒内有任何 AP（scan_results 的表头之外还有行）就算射频正常
wifi_scan_ok() {
    dev=$(kobo_wifi_if)
    command -v wpa_cli >/dev/null 2>&1 || return 1
    wpa_cli -i "$dev" scan >/dev/null 2>&1
    sleep 3
    n=$(kobo_wpa -i "$dev" scan_results 2>/dev/null | awk 'NR > 1 { c++ } END { print c + 0 }')
    [ "${n:-0}" -gt 0 ]
}

# wpa_cli 的混合转义（\xNN + 原样字符）还原成原始字节，用来显示当前网络名。
kobo_ssid_unescape() {
    printf '%s' "$1" | awk '
        BEGIN { for (i = 0; i < 256; i++) d[sprintf("%02x", i)] = i }
        {
            s = $0; out = ""
            while (length(s) > 0) {
                if (substr(s, 1, 2) == "\\x") {
                    h = tolower(substr(s, 3, 2))
                    if (h ~ /^[0-9a-f][0-9a-f]$/) { out = out sprintf("%c", d[h]); s = substr(s, 5); continue }
                }
                out = out substr(s, 1, 1); s = substr(s, 2)
            }
            printf "%s", out
        }'
}

kobo_wifi_current() {
    dev=$(kobo_wifi_if); cur=
    if [ -S "/var/run/wpa_supplicant/$dev" ] && command -v wpa_cli >/dev/null 2>&1; then
        _wst=$(kobo_wpa -i "$dev" status 2>/dev/null)
        # 断开时 supplicant 仍会留着上一个 ssid=：只有 COMPLETED 才算“当前网络”
        case "$_wst" in
            *"wpa_state=COMPLETED"*) ;;
            *) return 0 ;;
        esac
        cur=$(printf '%s\n' "$_wst" | sed -n 's/^ssid=//p' | head -n 1)
        case "$cur" in *'\x'*) cur=$(kobo_ssid_unescape "$cur") ;; esac
    fi
    if [ -z "$cur" ] && command -v iwconfig >/dev/null 2>&1; then
        cur=$(iwconfig "$dev" 2>/dev/null | sed -n 's/.*ESSID:"\([^"]*\)".*/\1/p' | head -n 1)
    fi
    [ -n "$cur" ] && printf '%s\n' "$cur"
}

kobo_wifi_saved() {
    dev=$(kobo_wifi_if); out=
    if [ -S "/var/run/wpa_supplicant/$dev" ] && command -v wpa_cli >/dev/null 2>&1; then
        out=$(kobo_wpa -i "$dev" list_networks 2>/dev/null | awk -F'\t' 'NR > 1 && $2 != "" { print $2 }' | head -n 50)
    fi
    if [ -z "$out" ]; then
        conf=$(kobo_wpa_conf)
        [ -r "$conf" ] && out=$(sed -n 's/^[[:space:]]*ssid="\([^"]*\)".*/\1/p' "$conf" 2>/dev/null | head -n 50)
    fi
    [ -n "$out" ] && printf '%s\n' "$out"
}

kobo_wifi_select() { # $1 = ssid
    dev=$(kobo_wifi_if)
    command -v wpa_cli >/dev/null 2>&1 || return 1
    kobo_wpa_ensure || return 1
    nid=$(kobo_wifi_find_network "$1")
    [ -n "$nid" ] || return 1
    kobo_wpa -i "$dev" set_network "$nid" priority 10 >/dev/null 2>&1 || true
    kobo_wpa -i "$dev" enable_network "$nid" >/dev/null 2>&1
    kobo_wpa -i "$dev" select_network "$nid" >/dev/null 2>&1
    kobo_wifi_enable_others "$dev" "$nid"
}

# select_network 会把其它已保存网络全部 disable（disabled=1），换到公司/家另一个网络时 supplicant 就再也
# 不会自己连它，表现是“回到家连不上、还要重新输密码”。连上选中的那个后，把其它保存的网络重新 enable。
kobo_wifi_enable_others() { # $1 = dev, $2 = 保持选中的 nid
    for _n in $(kobo_wpa -i "$1" list_networks 2>/dev/null | awk -F'\t' 'NR > 1 && $1 ~ /^[0-9]+$/ { print $1 }'); do
        [ "$_n" = "$2" ] || kobo_wpa -i "$1" enable_network "$_n" >/dev/null 2>&1 || true
    done
}

# ------------------------------------------------------------------ Wi-Fi：串行化 / 扫描 / 连接（宿主）

# 扫描和连接互斥：连点“附近 / 切换”时不会两个 wpa_cli 抢 supplicant（抢不到就 FAIL-BUSY / 空结果）。
WIFI_LOCK=${W:-/tmp/veradroid}/wifi.lock
wifi_lock() { # $1 = owner  $2 = 最多等几秒
    _i=0
    while ! mkdir "$WIFI_LOCK" 2>/dev/null; do
        _t0=$(cat "$WIFI_LOCK/t" 2>/dev/null)
        _now=$(date +%s)
        case "$_t0" in
            ''|*[!0-9]*) rm -rf "$WIFI_LOCK" 2>/dev/null ;;   # 半截锁
            *) [ $((_now - _t0)) -gt 150 ] && { t "wifi: stale lock ($1), cleared"; rm -rf "$WIFI_LOCK" 2>/dev/null; } ;;
        esac
        _i=$((_i + 1))
        [ "$_i" -gt $((${2:-10} * 4)) ] && return 1
        usleep 250000
    done
    date +%s > "$WIFI_LOCK/t" 2>/dev/null
    printf '%s\n' "$1" > "$WIFI_LOCK/owner" 2>/dev/null
    return 0
}
wifi_unlock() { rm -rf "$WIFI_LOCK" 2>/dev/null; }

# 唤醒后 wifi_resume 在后台修网络：等它把 supplicant 弄稳再扫，但最多等 8 秒。
# 它后半段还要等 DHCP / 自动连接，可能拖几十秒；扫描不需要等那些。
wifi_wait_resume() {
    _i=0
    while [ -f "$W/wifi.resuming" ] && [ "$_i" -lt 32 ]; do
        _ts=$(cat "$W/wifi.resuming" 2>/dev/null)
        case "$_ts" in
            ''|*[!0-9]*) : ;;
            *) [ $(($(date +%s) - _ts)) -gt 150 ] && { t "wifi: stale resume marker removed"; rm -f "$W/wifi.resuming"; break; } ;;
        esac
        usleep 250000; _i=$((_i + 1))
    done
}

# 十六进制 → 原始字节（SSID / 密码）。走八进制转义：busybox 的 printf 对 \xNN 支持不一致，
# 中文 SSID / ASCII 密码都可能被解成字面量，导致“附近没有这个网络”或密码错误。
wifi_hex2str() {
    _h=$1; _fmt=
    while [ -n "$_h" ]; do
        _b=${_h%"${_h#??}"}
        _h=${_h#??}
        _fmt="$_fmt\\$(printf '%03o' $((0x$_b)))"
    done
    [ -n "$_fmt" ] && printf "$_fmt"
}

# 把 wpa_cli 输出的 SSID 字段统一成小写十六进制。
# 这个字段是“混合”的：非 ASCII 输出成 \xNN，可打印字符保持原样（例如 \xe5\xa5\xbd...-2.4G），
# 所以不能简单去掉 \x 前缀，要逐字节转换。
kobo_ssid_hex() {
    printf '%s' "$1" | awk '
        BEGIN { for (i = 1; i < 128; i++) ord[sprintf("%c", i)] = i }
        {
            s = $0; out = ""
            while (length(s) > 0) {
                if (substr(s, 1, 2) == "\\x") {
                    h = tolower(substr(s, 3, 2))
                    if (h ~ /^[0-9a-f][0-9a-f]$/) { out = out h; s = substr(s, 5); continue }
                }
                c = substr(s, 1, 1); s = substr(s, 2)
                out = out sprintf("%02x", ord[c])
            }
            print out
        }'
}

# 接口 up + supplicant 就绪（socket 和进程都要在）
kobo_wifi_up() {
    dev=$(kobo_wifi_if)
    [ -d "/sys/class/net/$dev" ] || return 1
    ifconfig "$dev" up 2>/dev/null || true
    kobo_wpa_ensure >/dev/null 2>&1
}

# 触发一次扫描，等它真正扫完：
#  - supplicant 打 CTRL-EVENT-SCAN-RESULTS 就以它为准；
#  - 没打日志的固件，用“结果数量连续稳定 1.5 秒”判断。
# 不能“看到第一个 BSS 就返回”：扫描按信道推进，先出来的是 5G，2.4G 还没扫到。
kobo_wifi_scan_wait() { # $1 = 最多等几秒
    dev=$(kobo_wifi_if)
    command -v wpa_cli >/dev/null 2>&1 || return 1
    _lm=$(wc -l < /var/log/messages 2>/dev/null || echo 0)
    _k=0
    while [ "$_k" -lt 3 ]; do
        _o=$(kobo_wpa -i "$dev" scan 2>&1)
        case "$_o" in
            *FAIL-BUSY*) sleep 1; _k=$((_k + 1)); continue ;;
        esac
        break
    done
    _i=0; _lim=$((${1:-12} * 4)); _last=-1; _stable=0; _n=0
    while [ "$_i" -lt "$_lim" ]; do
        _n=$(kobo_wpa -i "$dev" scan_results 2>/dev/null | awk 'NR > 1 { c++ } END { print c + 0 }')
        # 事件每秒看一次（少起两个进程）；有结果就立刻返回
        if [ "$_i" -gt 0 ] && [ $((_i % 4)) -eq 0 ] && [ "${_n:-0}" -gt 0 ] \
            && tail -n +"$((_lm + 1))" /var/log/messages 2>/dev/null | grep -q 'CTRL-EVENT-SCAN-RESULTS'; then
            t "wifi: scan complete (event) $_n BSS"
            return 0
        fi
        if [ "${_n:-0}" -gt 0 ]; then
            if [ "$_n" = "$_last" ]; then _stable=$((_stable + 1)); else _last=$_n; _stable=0; fi
            # 至少扫 1.5 秒、结果稳定 1.5 秒就返回（以前是 5 秒 + 2.5 秒稳定，附近列表明显慢）
            if [ "$_stable" -ge 6 ] && [ "$_i" -ge 6 ]; then
                t "wifi: scan settled at $_n BSS after $((_i / 4))s"
                return 0
            fi
        fi
        usleep 250000; _i=$((_i + 1))
    done
    if [ "${_n:-0}" -gt 0 ]; then
        t "wifi: scan timeout with $_n BSS"
        return 0
    fi
    t "wifi: scan still empty after ${1:-12}s (wpa_state=$(kobo_wpa -i "$dev" status 2>/dev/null | sed -n 's/^wpa_state=//p'))"
    return 1
}

# ---------------------------------------------------------------- Wi-Fi 状态机
# supplicant 是否真的可用（socket + 进程 + 能 ping 通控制口）
wifi_supplicant_ok() {
    dev=$(kobo_wifi_if)
    [ -S "/var/run/wpa_supplicant/$dev" ] || return 1
    pidof wpa_supplicant >/dev/null 2>&1 || return 1
    kobo_wpa -i "$dev" ping 2>/dev/null | grep -q PONG
}

wifi_state_write() { # key=value...（内容没变就不写，避免界面无谓重绘）
    _new=$(printf '%s\n' "$@")
    [ -f "$X/ctl/wifi.state" ] && [ "$_new" = "$(cat "$X/ctl/wifi.state" 2>/dev/null)" ] && return 0
    _tp="$X/ctl/wifi.state.tmp.$$"
    printf '%s\n' "$@" > "$_tp" 2>/dev/null || return 0
    chmod 644 "$_tp" 2>/dev/null
    mv -f "$_tp" "$X/ctl/wifi.state" 2>/dev/null
}

# 自动连一个“当前可见的已保存网络”：优先信号最强的；都不可见就 reconnect 最后选中的
wifi_autoconnect() {
    dev=$(kobo_wifi_if)
    # 已关联并且有地址：不要因为网关 ping 一时不通就重新选网，否则会把正在用的连接打断
    if [ -n "$(kobo_wifi_ip)" ] && { [ -n "$(kobo_wifi_current)" ] || wifi_net_ok; }; then return 0; fi
    if ! kobo_wifi_scan_wait 8 >/dev/null 2>&1; then
        t "wifi: autoconnect: no APs, radio cycle then rescan"
        wifi_radio_cycle
        kobo_wifi_scan_wait 12 >/dev/null 2>&1 || return 3
    fi
    kobo_wpa -i "$dev" scan_results 2>/dev/null | awk -F'\t' 'NR > 1 && $5 != "" { print $5 "\t" $3 }' > "$W/wifi.scanmap" 2>/dev/null
    kobo_wpa -i "$dev" list_networks 2>/dev/null | tail -n +2 > "$W/wifi.saved" 2>/dev/null
    _pick=$(awk -F'\t' 'NR == FNR { sig[$1] = $2; next }
                        $2 != "" && ($2 in sig) { print sig[$2] "\t" $1 "\t" $2 }' \
            "$W/wifi.scanmap" "$W/wifi.saved" 2>/dev/null | sort -rn | head -n 1)
    if [ -n "$_pick" ]; then
        _sig=${_pick%%"$(printf '\t')"*}; _rest=${_pick#*"$(printf '\t')"}
        _nid=${_rest%%"$(printf '\t')"*}; _ssid=${_rest#*"$(printf '\t')"}
        t "wifi: autoconnect: selecting saved network (signal $_sig)"
        kobo_wpa -i "$dev" enable_network "$_nid" >/dev/null 2>&1 || true
        kobo_wpa -i "$dev" select_network "$_nid" >/dev/null 2>&1 || true
    else
        t "wifi: autoconnect: no saved network in range, reconnect"
        kobo_wpa -i "$dev" reconnect >/dev/null 2>&1 || true
    fi
    WIFI_LOG_MARK=$(wc -l < /var/log/messages 2>/dev/null || echo 0)
    r=$(kobo_wifi_wait_assoc 18)
    [ "$r" = completed ] || { t "wifi: autoconnect: assoc=$r"; return 1; }
    dh=$(kobo_wifi_dhcp)
    [ "$dh" = ok ] || { t "wifi: autoconnect: no ip"; return 1; }
    return 0
}

# 忽略一个已保存网络：删掉它的密码/配置（和系统设置里“忘记网络”一样）
wifi_forget() { # $1 = SSID 的十六进制
    hex=$1
    case "$hex" in ''|*[!0-9a-f]*) wifi_result ok=0 "error=bad name"; return 1 ;; esac
    dev=$(kobo_wifi_if)
    want=$(wifi_hex2str "$hex")
    kobo_wifi_up >/dev/null 2>&1 || true
    nid=$(kobo_wifi_find_network "$want")
    if [ -z "$nid" ]; then
        wifi_result ok=0 "error=notfound" "essid=$hex"
        return 1
    fi
    wpa_cli -i "$dev" remove_network "$nid" >/dev/null 2>&1
    wpa_cli -i "$dev" save_config >/dev/null 2>&1 || true
    t "wifi: forgot saved network (id $nid)"
    wifi_result ok=1 "essid=$hex"
    wifi_list; status_write   # status_write 会按当前真实连接重算 wifi.state，不能在这里硬写 offline
    return 0
}

# 统一入口：确保接口 + supplicant 可用，再自动连接；失败时写 wifi.state 供界面显示原因
wifi_prepare() {
    dev=$(kobo_wifi_if)
    if [ -f "$SYS/wifi.off" ]; then wifi_state_write state=off; return 2; fi
    if [ ! -d "/sys/class/net/$dev" ]; then
        t "wifi: prepare: $dev missing"
        wifi_state_write state=nodev
        return 1
    fi
    ifconfig "$dev" up 2>/dev/null || true
    command -v rfkill >/dev/null 2>&1 && rfkill unblock wifi 2>/dev/null || true
    if ! wifi_supplicant_ok; then
        t "wifi: prepare: supplicant down, starting"
        kobo_wpa_ensure >/dev/null 2>&1 || true
        i=0; while [ "$i" -lt 8 ] && ! wifi_supplicant_ok; do sleep 1; i=$((i + 1)); done
    fi
    if ! wifi_supplicant_ok; then
        t "wifi: prepare: supplicant still down, radio cycle"
        wifi_radio_cycle
        i=0; while [ "$i" -lt 8 ] && ! wifi_supplicant_ok; do sleep 1; i=$((i + 1)); done
    fi
    if ! wifi_supplicant_ok; then
        t "wifi: prepare: no supplicant after recovery"
        wifi_state_write state=nosupp
        return 1
    fi
    if [ -n "$(kobo_wifi_ip)" ] && wifi_net_ok; then
        wifi_state_write state=online ssid="$(kobo_wifi_current)" ip="$(kobo_wifi_ip)"
        return 0
    fi
    wifi_state_write state=connecting
    wifi_autoconnect
    rc=$?
    if [ "$rc" = 0 ]; then
        hostnet_write 2>/dev/null || true
        type dns_apply >/dev/null 2>&1 && dns_apply 2>/dev/null || true
        wifi_state_write state=online ssid="$(kobo_wifi_current)" ip="$(kobo_wifi_ip)"
        return 0
    fi
    if [ "$rc" = 3 ]; then wifi_state_write state=noap; else wifi_state_write state=offline; fi
    return 1
}

# 只保证接口 + supplicant 可用（给“附近网络”快扫用），不做自动连接。
# wifi_prepare 会先自动连一个已保存网络，扫描前可能要多花几十秒；打开 Wi-Fi 页时不能等它。
wifi_prepare_scan() {
    dev=$(kobo_wifi_if)
    if [ -f "$SYS/wifi.off" ]; then wifi_state_write state=off; return 2; fi
    if [ ! -d "/sys/class/net/$dev" ]; then
        t "wifi: prepare-scan: $dev missing"
        wifi_state_write state=nodev
        return 1
    fi
    ifconfig "$dev" up 2>/dev/null || true
    command -v rfkill >/dev/null 2>&1 && rfkill unblock wifi 2>/dev/null || true
    if ! wifi_supplicant_ok; then
        kobo_wpa_ensure >/dev/null 2>&1 || true
        i=0; while [ "$i" -lt 4 ] && ! wifi_supplicant_ok; do sleep 1; i=$((i + 1)); done
    fi
    if ! wifi_supplicant_ok; then
        t "wifi: prepare-scan: supplicant down, radio cycle"
        wifi_radio_cycle
        i=0; while [ "$i" -lt 6 ] && ! wifi_supplicant_ok; do sleep 1; i=$((i + 1)); done
    fi
    if ! wifi_supplicant_ok; then
        t "wifi: prepare-scan: still down, full stack reload"
        type wifi_full_recover >/dev/null 2>&1 && wifi_full_recover
        i=0; while [ "$i" -lt 8 ] && ! wifi_supplicant_ok; do sleep 1; i=$((i + 1)); done
    fi
    if ! wifi_supplicant_ok; then
        wifi_state_write state=nosupp
        return 1
    fi
    # 未连接时才把已保存网络全部 enable（换公司/家时自动连）；已经连着就不要动，避免重新选网把连接打断
    if [ -z "$(kobo_wifi_ip)" ]; then
        for _n in $(kobo_wpa -i "$dev" list_networks 2>/dev/null | awk -F'\t' 'NR > 1 && $1 ~ /^[0-9]+$/ { print $1 }'); do
            kobo_wpa -i "$dev" enable_network "$_n" >/dev/null 2>&1 || true
        done
    fi
    if [ -n "$(kobo_wifi_ip)" ] && wifi_net_ok; then
        wifi_state_write state=online ssid="$(kobo_wifi_current)" ip="$(kobo_wifi_ip)"
    else
        wifi_state_write state=connecting
    fi
    return 0
}

# Scan nearby Wi-Fi APs and print TAB-separated lines for WifiActivity:
#   saved(y|n) \t secured(y|n) \t bars(1..5) \t mgmt \t ssid
kobo_wifi_scan() {
    dev=$(kobo_wifi_if)
    saved=$(kobo_wifi_saved)
    wifi_wait_resume

    _wpa=0
    if command -v wpa_cli >/dev/null 2>&1 && [ -d "/sys/class/net/$dev" ]; then
        # supplicant 不可用先救一次（射频循环，不动模块），再扫
        if ! kobo_wifi_up; then
            t "wifi: scan: supplicant not ready, radio cycle then retry"
            type wifi_radio_cycle >/dev/null 2>&1 && wifi_radio_cycle
        fi
        if kobo_wifi_up; then
            if kobo_wifi_scan_wait 10; then
                _wpa=1
            elif [ -n "$(kobo_wifi_ip)" ]; then
                # 已经连着：不重启 supplicant（会断网），让驱动重新关联一次再扫
                # 已连接：扫描失败也别 reassociate（会短暂断开，慢的 AP 可能就回不来）
                t "wifi: scan: no results while connected, retry scan (keep connection)"
                kobo_wifi_scan_wait 8 && _wpa=1
            else
                t "wifi: scan: no results, hard recover + rescan"
                type wifi_hard_recover >/dev/null 2>&1 && wifi_hard_recover
                kobo_wifi_scan_wait 15 && _wpa=1
            fi
        else
            t "wifi: scan: still no supplicant (iface=$([ -d /sys/class/net/$dev ] && echo yes || echo no) socket=$([ -S /var/run/wpa_supplicant/$dev ] && echo yes || echo no) pid=$(pidof wpa_supplicant 2>/dev/null) oper=$(cat /sys/class/net/$dev/operstate 2>/dev/null))"
            # 射频循环也起不来 supplicant：长休眠后固件卡死，重载模块栈
            type wifi_full_recover >/dev/null 2>&1 && wifi_full_recover
            kobo_wifi_up && kobo_wifi_scan_wait 15 && _wpa=1
        fi
        # 还是 0 个 AP（不是“只扫到 5G”，而是什么都没有）：驱动/固件卡死了，重载模块栈再扫
        if [ "$_wpa" != 1 ] && [ -z "$(kobo_wifi_ip)" ]; then
            t "wifi: scan: still no BSS, full stack reload + rescan"
            type wifi_full_recover >/dev/null 2>&1 && wifi_full_recover
            kobo_wifi_scan_wait 15 && _wpa=1
        fi
    fi

    if [ "$_wpa" = 1 ]; then
        _has24=$(kobo_wpa -i "$dev" scan_results 2>/dev/null | awk -F'\t' 'NR > 1 && $2 + 0 > 0 && $2 + 0 < 2500 { f = 1 } END { print f + 0 }')
        if [ "$_has24" = 0 ] && [ -z "$(kobo_wifi_ip)" ]; then
            # 只扫到 5G：先把结果等全（再扫一轮）；不再直接 hard recover —— 重启 supplicant + 20 秒重扫
            # 是“附近网络非常慢”的主要来源。仍有 5G 结果就照常显示。
            t "wifi: scan has no 2.4G yet, rescan once (no hard recover)"
            kobo_wifi_scan_wait 8 || true
        fi
        res=$(kobo_wpa -i "$dev" scan_results 2>/dev/null | awk -F'\t' -v saved="$saved" '
            BEGIN {
                n = split(saved, sv, "\n")
                for (i = 1; i <= n; i++) if (sv[i] != "") is_saved[sv[i]] = 1
            }
            NR > 1 && NF >= 5 && $5 != "" {
                ssid = $5; sig = $3 + 0; flags = $4
                if (!(ssid in best) || sig > best[ssid]) { best[ssid] = sig; flg[ssid] = flags }
            }
            END {
                for (s in best) {
                    sig = best[s]
                    bars = (sig >= -55) ? 5 : (sig >= -65) ? 4 : (sig >= -75) ? 3 : (sig >= -85) ? 2 : 1
                    f = flg[s]
                    sec = (f ~ /WPA|WEP|RSN/) ? "y" : "n"
                    mgmt = (f ~ /WPA2/) ? "WPA2" : (f ~ /WPA/) ? "WPA" : (f ~ /WEP/) ? "WEP" : "NONE"
                    sv_f = (s in is_saved) ? "y" : "n"
                    printf "%s\t%s\t%d\t%s\t%s\n", sv_f, sec, bars, mgmt, s
                }
            }' | sort -t"$(printf '\t')" -k3,3nr)
        if [ -n "$res" ]; then printf '%s\n' "$res"; return 0; fi
    fi

    command -v iwlist >/dev/null 2>&1 || return 1
    iwlist "$dev" scan 2>/dev/null | awk -v saved="$saved" '
        BEGIN {
            n = split(saved, sv, "\n")
            for (i = 1; i <= n; i++) if (sv[i] != "") is_saved[sv[i]] = 1
        }
        function flush() {
            if (ssid != "") {
                if (!(ssid in best) || qual > best[ssid]) { best[ssid] = qual; bsec[ssid] = sec; bmgmt[ssid] = mgmt }
            }
            ssid = ""; qual = 0; sec = "n"; mgmt = "NONE"
        }
        /Cell [0-9]+ - Address:/ { flush(); next }
        /ESSID:"/ { s = $0; sub(/.*ESSID:"/, "", s); sub(/".*/, "", s); ssid = s; next }
        /Encryption key:on/ { sec = "y"; if (mgmt == "NONE") mgmt = "WEP"; next }
        /WPA2|IEEE 802\.11i/ { sec = "y"; mgmt = "WPA2"; next }
        /WPA Version/ { sec = "y"; if (mgmt != "WPA2") mgmt = "WPA"; next }
        /Quality=/ { q = $0; sub(/.*Quality=/, "", q); sub(/\/.*/, "", q); qual = q + 0; next }
        END {
            flush()
            for (s in best) {
                q = best[s]
                bars = (q >= 80) ? 5 : (q >= 60) ? 4 : (q >= 40) ? 3 : (q >= 20) ? 2 : 1
                sv_f = (s in is_saved) ? "y" : "n"
                printf "%s\t%s\t%d\t%s\t%s\n", sv_f, bsec[s], bars, bmgmt[s], s
            }
        }' | sort -t"$(printf '\t')" -k3,3nr
}

# 这个 SSID 现在在不在附近：先看现有扫描缓存，没有就再扫一次（最多 8 秒）。
# 主要用来避免对着一个已经不在范围的 5G 名字死等、然后误触发硬恢复/重载模块。
kobo_wifi_scan_has_ssid() { # $1 = ssid（原始字节）；输出 yes/no
    dev=$(kobo_wifi_if)
    _want=$(printf '%s' "$1" | hexdump -v -e '1/1 "%02x"')
    kobo_wpa -i "$dev" scan_results 2>/dev/null | tail -n +2 | cut -f5- | while IFS= read -r _s; do
        [ -n "$_s" ] || continue
        [ "$(kobo_ssid_hex "$_s")" = "$_want" ] && { echo yes; exit 0; }
    done
}

kobo_wifi_ssid_near() { # $1 = ssid（原始字节）
    [ "$(kobo_wifi_scan_has_ssid "$1")" = yes ] && return 0
    kobo_wifi_scan_wait 8 >/dev/null 2>&1 || true
    [ "$(kobo_wifi_scan_has_ssid "$1")" = yes ]
}

# 等关联：输出 completed / auth / timeout；返回 0 / 2 / 1
kobo_wifi_wait_assoc() { # $1 = 最多等几秒
    dev=$(kobo_wifi_if); _i=0; _st=
    while [ "$_i" -lt "${1:-20}" ]; do
        _st=$(kobo_wpa -i "$dev" status 2>/dev/null)
        case "$_st" in
            *"wpa_state=COMPLETED"*) echo completed; return 0 ;;
        esac
        sleep 1; _i=$((_i + 1))
    done
    if _msg=$(tail -n +"$((${WIFI_LOG_MARK:-0} + 1))" /var/log/messages 2>/dev/null | grep -i -m1 -E "pre-shared key|4-Way Handshake failed|wrong password|authentication with .* timed out") ; then
        t "wifi: assoc failed: $_msg" >&2
        echo auth; return 2
    fi
    t "wifi: assoc timeout (wpa_state=$(printf '%s' "$_st" | sed -n 's/^wpa_state=//p'))" >&2
    echo timeout; return 1
}

# 切网后必须重新拿地址：旧租约属于上一个网络，不清掉新网络永远没有 IP
kobo_wifi_dhcp() { # 输出 ok / noip
    dev=$(kobo_wifi_if)
    _old=$(kobo_wifi_ip)
    # 切网必须把上一个网络的租约/地址/路由彻底清掉再要地址。
    # 以前只 dhcpcd -k，旧 IP 没清干净时这里会立刻把旧地址当成新地址返回，
    # 界面显示“已连上”，但那个 IP 属于上一个网络，电脑当然打不开。
    if [ -x /sbin/dhcpcd ]; then /sbin/dhcpcd -k "$dev" >/dev/null 2>&1 || true; fi
    killall -q -TERM udhcpc 2>/dev/null || true
    usleep 300000
    ip addr flush dev "$dev" 2>/dev/null || ifconfig "$dev" 0.0.0.0 2>/dev/null || true
    ip route flush dev "$dev" 2>/dev/null || true
    usleep 200000
    if [ -x /sbin/dhcpcd ]; then
        # 不加 -w：dhcpcd 自己转后台，下面轮询地址。加 -w 时它偶尔会卡死好几分钟，把连接锁一直占着。
        /sbin/dhcpcd -t 15 "$dev" >/dev/null 2>&1 || true
    else
        udhcpc -S -i "$dev" -s /etc/udhcpc.d/default.script -b -q >/dev/null 2>&1 || true
    fi
    _i=0
    while [ "$_i" -lt 15 ]; do
        if [ -n "$(kobo_wifi_ip)" ]; then
            t "wifi: dhcp ip=$(kobo_wifi_ip) (old=${_old:-none})" >&2
            echo ok; return 0
        fi
        sleep 1; _i=$((_i + 1))
    done
    t "wifi: dhcp gave no address" >&2
    echo noip; return 1
}

# 在 list_networks 里按“解码后的 SSID”找网络 id：wpa_cli 会把中文 SSID 输出成 \xNN，直接比字符串会找不到
kobo_wifi_find_network() { # $1 = ssid（原始字节）
    dev=$(kobo_wifi_if)
    command -v wpa_cli >/dev/null 2>&1 || return 1
    _want=$(printf '%s' "$1" | hexdump -v -e '1/1 "%02x"')
    wpa_cli -i "$dev" list_networks 2>/dev/null | tail -n +2 | while IFS="$(printf '\t')" read -r nid ssid rest; do
        [ -n "$nid" ] || continue
        if [ "$(kobo_ssid_hex "$ssid")" = "$_want" ]; then echo "$nid"; return 0; fi
    done
}

wifi_route_ok() {
    # 默认路由必须真的走 wlan0：不然可能还挂着上一个网络/别的接口的旧路由
    dev=$(kobo_wifi_if)
    ip route 2>/dev/null | awk -v d="$dev" '$1 == "default" && $0 ~ ("dev " d) { f = 1 } END { exit !f }'
}

# Add & connect to a new Wi-Fi network (open if $2 empty, WPA-PSK if $2 non-empty).
kobo_wifi_connect_new() { # $1 = ssid  $2 = psk (optional)
    dev=$(kobo_wifi_if)
    command -v wpa_cli >/dev/null 2>&1 || return 1
    kobo_wpa_ensure || return 1
    nid=$(kobo_wifi_find_network "$1")
    if [ -z "$nid" ]; then
        nid=$(wpa_cli -i "$dev" add_network 2>/dev/null | tail -n 1 | tr -cd '0-9')
        [ -n "$nid" ] || return 1
    fi
    wpa_cli -i "$dev" set_network "$nid" ssid "\"$1\"" >/dev/null 2>&1 || return 1
    # 隐藏网络也要能连：扫描不到 SSID 时 supplicant 需要主动探测
    wpa_cli -i "$dev" set_network "$nid" scan_ssid 1 >/dev/null 2>&1 || true
    if [ -n "$2" ]; then
        # 显式设 key_mgmt：以前这个网络可能被当成开放网络存过，只改 psk 会连不上
        wpa_cli -i "$dev" set_network "$nid" key_mgmt WPA-PSK >/dev/null 2>&1 || return 1
        wpa_cli -i "$dev" set_network "$nid" psk "\"$2\"" >/dev/null 2>&1 || return 1
    else
        wpa_cli -i "$dev" set_network "$nid" key_mgmt NONE >/dev/null 2>&1 || return 1
        wpa_cli -i "$dev" set_network "$nid" psk "" >/dev/null 2>&1 || true
    fi
    kobo_wpa -i "$dev" set_network "$nid" priority 10 >/dev/null 2>&1 || true
    kobo_wpa -i "$dev" enable_network "$nid" >/dev/null 2>&1 || return 1
    kobo_wpa -i "$dev" select_network "$nid" >/dev/null 2>&1 || return 1
    # 其它已保存网络重新 enable：公司/家之间切换时能自己连上，不用重新输密码
    kobo_wifi_enable_others "$dev" "$nid"
    kobo_wpa -i "$dev" save_config >/dev/null 2>&1 || t "wifi: save_config failed (network kept in memory only)"
    return 0
}

# Timezone from /etc/localtime symlink (/etc/zoneinfo/Asia/Shanghai -> Asia/Shanghai)
kobo_tz() {
    lt=$(readlink /etc/localtime 2>/dev/null)
    case "$lt" in
        */zoneinfo/*) echo "${lt#*/zoneinfo/}" ;;
        *) echo "Asia/Shanghai" ;;
    esac
}
