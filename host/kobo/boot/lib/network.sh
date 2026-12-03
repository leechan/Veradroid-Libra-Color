# SPDX-License-Identifier: GPL-3.0-or-later
# Shared host networking for Kobo (HOSTNS=1 / VdHostNet).
# Android shares Kobo's wlan0 directly without net namespace or slirp4netns.

net_setup() {
    { for d in $ANDROID_DNS; do echo "nameserver $d"; done
      grep '^nameserver' "$(readlink -f /etc/resolv.conf 2>/dev/null || echo /etc/resolv.conf)" 2>/dev/null; } > "$W/resolv.conf"
}

wifi_dev() { for d in "${WIFI_IF:-wlan0}" wlan0 eth0; do [ -d "/sys/class/net/$d" ] && { echo "$d"; return 0; }; done; echo "${WIFI_IF:-wlan0}"; }

wifi_ps_state() {
    [ "${WIFI_PS_SUPPORTED:-1}" = 1 ] || { echo off; return 0; }
    d=$(wifi_dev)
    if [ -r "/proc/net/rtl8723ds/$d/ps_info" ]; then
        grep -q 'LPS mode: NO LPS' "/proc/net/rtl8723ds/$d/ps_info" 2>/dev/null && echo off || echo on
        return 0
    fi
    iwconfig "$d" 2>/dev/null | sed -n 's/.*Power Management:\(o[nf]*\).*/\1/p'
}

wifi_ps_set() {
    [ "${WIFI_PS_SUPPORTED:-1}" = 1 ] || return 0
    d=$(wifi_dev)
    if [ -r "/proc/net/rtl8723ds/$d/ps_info" ] && command -v iwpriv >/dev/null 2>&1; then
        case "$1" in
            off)
                echo 0 > /sys/module/8723ds/parameters/rtw_power_mgnt 2>/dev/null || true
                iwpriv "$d" pm_set "lps=0" >/dev/null 2>&1 || true
                iwpriv "$d" pm_set "ips=0" >/dev/null 2>&1 || true ;;
            lps)
                # Awake idle reading: keep LPS=2 (~70-80 mA savings) with IPS=0 so SSH/WebAdmin stay reachable
                echo 2 > /sys/module/8723ds/parameters/rtw_power_mgnt 2>/dev/null || true
                iwpriv "$d" pm_set "lps=2" >/dev/null 2>&1 || true
                iwpriv "$d" pm_set "ips=0" >/dev/null 2>&1 || true ;;
            *)
                echo 2 > /sys/module/8723ds/parameters/rtw_power_mgnt 2>/dev/null || true
                iwpriv "$d" pm_set "lps=2" >/dev/null 2>&1 || true
                iwpriv "$d" pm_set "ips=1" >/dev/null 2>&1 || true ;;
        esac
        return 0
    fi
    iwconfig "$d" power "$([ "$1" = off ] && echo off || echo on)" 2>/dev/null || true
}

wifi_ps_off() {
    [ -f "$W/wifi.ps" ] && return 0
    if [ "$(wifi_ps_state)" = on ]; then
        wifi_ps_set off
        touch "$W/wifi.ps"
        t "wifi: power saving off"
    fi
    return 0
}

wifi_ps_restore() {
    [ -f "$W/wifi.ps" ] && rm -f "$W/wifi.ps" && wifi_ps_set on && t "wifi: power saving restored"
    if [ ! -f "$W/sleeping" ] && [ -f "$W/net.rmem.state" ]; then
        read -r rm wm < "$W/net.rmem.state"
        [ -n "$rm" ] && echo "$rm" > /proc/sys/net/core/rmem_max 2>/dev/null || true
        [ -n "$wm" ] && echo "$wm" > /proc/sys/net/core/wmem_max 2>/dev/null || true
        rm -f "$W/net.rmem.state"
    fi
    return 0
}

wifi_ps_tick() {
    case "${WIFI_PS:-auto}" in
        on)  wifi_ps_restore; return 0 ;;
        off) [ -f "$W/sleeping" ] || [ -f "$W/saver_frozen" ] || wifi_ps_off; return 0 ;;
    esac
    [ -f "$W/sleeping" ] || [ -f "$W/saver_frozen" ] && return 0
    # Adaptive Wi-Fi power saving on RTL8723DS:
    # Keep LPS=0 during active interaction (<15s since last touch/key) or downloads (>64 KB/tick);
    # drop to LPS=2 (saves ~70-80 mA) during idle reading pauses (>=15s since last input).
    d=$(wifi_dev)
    rx=$(cat "/sys/class/net/$d/statistics/rx_bytes" 2>/dev/null || echo 0)
    prev=$(cat "$W/wifi.rx" 2>/dev/null || echo "$rx")
    echo "$rx" > "$W/wifi.rx"
    delta=$((rx - prev))
    now_s=$(date +%s 2>/dev/null || echo 0)
    last_s=$(stat -c %Y "$W/lastinput" 2>/dev/null || echo 0)
    idle_s=$((now_s - last_s))
    if [ -f "$W/fwd.id" ] || alive "$W/installing" || [ "$delta" -gt 65536 ] || { [ "$last_s" -gt 0 ] && [ "$idle_s" -lt 15 ]; }; then
        wifi_ps_off
    else
        [ -f "$W/wifi.ps" ] && rm -f "$W/wifi.ps" && wifi_ps_set lps && t "wifi: idle (${idle_s}s) -> LPS=2 (ips=0)"
    fi
    return 0
}

# After wake: if the interface has no address, restart the supplicant and DHCP.
# The MTK combo keeps the interface across suspend, but the supplicant/lease can be lost.
# 有地址并且网关能 ping 通（只看地址不够：唤醒后经常“连上但没有网”）
wifi_net_ok() {
    [ -n "$(kobo_wifi_ip)" ] || return 1
    gw=$(ip route 2>/dev/null | awk '$1 == "default" { for (i = 1; i < NF; i++) if ($i == "via") { print $(i + 1); exit } }')
    [ -n "$gw" ] || return 1
    ping -c 1 -W 2 "$gw" >/dev/null 2>&1 && return 0
    # 有的路由器不回 ICMP：网关在 ARP 表里解析到 MAC 也说明二层是通的
    awk -v g="$gw" '$1 == g && $4 != "00:00:00:00:00:00" { f = 1 } END { exit !f }' /proc/net/arp 2>/dev/null
}

wifi_resume() {
    # 标记“正在修网络”：扫描/连接会等它结束，避免在 supplicant 重启中途操作
    date +%s > "$W/wifi.resuming" 2>/dev/null
    wifi_resume_body
    _wr_rc=$?
    rm -f "$W/wifi.resuming" 2>/dev/null
    return $_wr_rc
}

wifi_resume_body() {
    [ "$(cat "$W/wifi.was" 2>/dev/null)" = 1 ] || return 0   # Wi-Fi was off before sleep: leave it off
    dev=$(kobo_wifi_if)
    if [ ! -d "/sys/class/net/$dev" ]; then
        t "wifi: interface missing after wake, safe module restart"
        type wifi_diag >/dev/null 2>&1 && wifi_diag "wake: no interface"
        type wifi_stack_restart >/dev/null 2>&1 && wifi_stack_restart
        [ -d "/sys/class/net/$dev" ] || { t "wifi: still no interface"; return 1; }
    fi
    st=$(cat "/sys/class/net/$dev/operstate" 2>/dev/null)
    ip=$(kobo_wifi_ip)
    wst=$(wpa_cli -i "$dev" status 2>/dev/null | sed -n 's/^wpa_state=//p')
    t "wifi: after wake iface=$dev oper=${st:-?} ip=${ip:-none} wpa=${wst:-none}"
    # 只有「有地址 + supplicant 已连上 + 网关能通」才算好的：唤醒后经常有地址但没有网
    if wifi_net_ok; then return 0; fi
    kobo_wifi_set 1
    hostnet_write 2>/dev/null || true
    type dns_apply >/dev/null 2>&1 && dns_apply 2>/dev/null || true
    i=0
    while [ $i -lt 8 ]; do
        [ -n "$(kobo_wifi_ip)" ] && break
        sleep 1; i=$((i + 1))
    done
    if [ -z "$(kobo_wifi_ip)" ]; then
        t "wifi: still no address after wake, hard recovery"
        type wifi_diag >/dev/null 2>&1 && wifi_diag "wake: no address"
        type wifi_hard_recover >/dev/null 2>&1 && wifi_hard_recover
        kobo_wifi_set 1
        hostnet_write 2>/dev/null || true
        type dns_apply >/dev/null 2>&1 && dns_apply 2>/dev/null || true
        i=0
        while [ $i -lt 10 ]; do
            [ -n "$(kobo_wifi_ip)" ] && break
            sleep 1; i=$((i + 1))
        done
    fi
    if ! wifi_net_ok; then
        # 这个驱动唤醒后经常只扫得到 5GHz：同名的 -5G 网络保存过就切过去
        type wifi_try_saved_5g >/dev/null 2>&1 && wifi_try_saved_5g
        i=0
        while [ $i -lt 10 ]; do
            wifi_net_ok && break
            sleep 1; i=$((i + 1))
        done
        hostnet_write 2>/dev/null || true
        type dns_apply >/dev/null 2>&1 && dns_apply 2>/dev/null || true
    fi
    if ! wifi_net_ok; then
        # 还没网：先选一个“当前可见的已保存网络”（不是死等上次那个）
        t "wifi: still no network after wake, autoconnect to a visible saved network"
        type wifi_autoconnect >/dev/null 2>&1 && wifi_autoconnect
        i=0
        while [ $i -lt 15 ]; do wifi_net_ok && break; sleep 1; i=$((i + 1)); done
        hostnet_write 2>/dev/null || true
        type dns_apply >/dev/null 2>&1 && dns_apply 2>/dev/null || true
    fi
    if ! wifi_net_ok; then
        t "wifi: still no network, radio cycle + autoconnect"
        type wifi_radio_cycle >/dev/null 2>&1 && wifi_radio_cycle
        type wifi_autoconnect >/dev/null 2>&1 && wifi_autoconnect
        hostnet_write 2>/dev/null || true
        type dns_apply >/dev/null 2>&1 && dns_apply 2>/dev/null || true
    fi
    t "wifi: resumed oper=$(cat /sys/class/net/$dev/operstate 2>/dev/null) ip=$(kobo_wifi_ip)"
}

hostnet_write() {
    dev=$(ip route 2>/dev/null | awk '$1 == "default" { for (i = 1; i < NF; i++) if ($i == "dev") { print $(i + 1); exit } }')
    gw=$(ip route 2>/dev/null | awk '$1 == "default" { for (i = 1; i < NF; i++) if ($i == "via") { print $(i + 1); exit } }')
    [ -n "$dev" ] || dev=${WIFI_IF:-wlan0}
    addr=$(ip -4 addr show dev "$dev" 2>/dev/null | awk '$1 == "inet" { print $2; exit }')
    if [ -z "$addr" ]; then
        ip4=$(kobo_wifi_ip)
        [ -n "$ip4" ] && addr="$ip4/24"
    fi
    {
        echo "iface=$dev"
        [ -n "$addr" ] && echo "addr=$addr"
        [ -n "$gw" ] && echo "gw=$gw"
        for d in $ANDROID_DNS; do echo "dns=$d"; done
        sed -n 's/^nameserver[[:space:]]*\([0-9]\{1,3\}\.[0-9]\{1,3\}\.[0-9]\{1,3\}\.[0-9]\{1,3\}\)[[:space:]]*$/dns=\1/p' "$(readlink -f /etc/resolv.conf 2>/dev/null || echo /etc/resolv.conf)" 2>/dev/null
    } > "$X/hostnet.tmp"
    if [ -f "$X/hostnet" ] && cmp -s "$X/hostnet.tmp" "$X/hostnet"; then
        rm -f "$X/hostnet.tmp"
        return 0
    fi
    chmod 644 "$X/hostnet.tmp"
    mv -f "$X/hostnet.tmp" "$X/hostnet"
    t "net: hostnet $(tr '\n' ' ' < "$X/hostnet")"
}

hostnet_fix_rules() {
    for v in -4 -6; do
        ip $v rule 2>/dev/null | grep -qE '^(1[0-9]{4}|2[0-9]{4}|3[01][0-9]{3}|32000):' || continue
        ip $v rule 2>/dev/null | grep -q '^32766:' || ip $v rule add pref 32766 lookup main 2>/dev/null || true
        ip $v rule 2>/dev/null | grep -q '^32767:' || ip $v rule add pref 32767 lookup default 2>/dev/null || true
        for p in $(ip $v rule 2>/dev/null | sed -n 's/^\([0-9]*\):.*/\1/p'); do
            [ "$p" -ge 10000 ] && [ "$p" -le 32000 ] && ip $v rule del pref "$p" 2>/dev/null || true
        done
    done
    return 0
}

# 进 Android 后把 Wi-Fi 拉起来：接口在、已有地址就直接用；接口没了才重载模块栈，
# 否则只做一次 kobo_wifi_set 1（supplicant + DHCP），不会动模块。
wifi_boot_ensure() {
    [ -f "$SYS/wifi.off" ] && return 0
    dev=$(kobo_wifi_if)
    if [ -d "/sys/class/net/$dev" ] && [ -n "$(kobo_wifi_ip)" ] && wifi_net_ok; then
        hostnet_write 2>/dev/null || true
        t "wifi: boot ensure: already online ($(kobo_wifi_ip))"
        return 0
    fi
    if [ ! -d "/sys/class/net/$dev" ]; then
        t "wifi: boot ensure: $dev missing, doing safe module restart (radio off first)"
        type wifi_stack_restart >/dev/null 2>&1 && wifi_stack_restart
    fi
    if [ ! -d "/sys/class/net/$dev" ]; then
        t "wifi: boot ensure: $dev still missing"
        return 1
    fi
    kobo_wifi_set 1
    if [ -z "$(kobo_wifi_ip)" ]; then
        t "wifi: boot ensure: no address, autoconnect"
        type wifi_autoconnect >/dev/null 2>&1 && wifi_autoconnect
    fi
    if [ -z "$(kobo_wifi_ip)" ]; then
        t "wifi: boot ensure: still no address, radio cycle + autoconnect"
        type wifi_radio_cycle >/dev/null 2>&1 && wifi_radio_cycle
        type wifi_autoconnect >/dev/null 2>&1 && wifi_autoconnect
    fi
    hostnet_write 2>/dev/null || true
    type dns_apply >/dev/null 2>&1 && dns_apply 2>/dev/null || true
    t "wifi: boot ensure done ip=$(kobo_wifi_ip)"
}

net_start() {
    hostnet_fix_rules
    hostnet_write
    # Default to awake power-saving LPS=2 (ips=0); adaptive wifi_ps_tick() boosts to LPS=0 on interaction/downloads.
    case "${WIFI_PS:-auto}" in
        off) wifi_ps_off ;;
        *)   wifi_ps_set lps ;;
    esac
    if [ ! -f "$W/net.rmem.state" ] && [ -w /proc/sys/net/core/rmem_max ]; then
        echo "$(cat /proc/sys/net/core/rmem_max 2>/dev/null) $(cat /proc/sys/net/core/wmem_max 2>/dev/null)" > "$W/net.rmem.state"
        echo 1048576 > /proc/sys/net/core/rmem_max 2>/dev/null || true
        echo 1048576 > /proc/sys/net/core/wmem_max 2>/dev/null || true
    fi
}
