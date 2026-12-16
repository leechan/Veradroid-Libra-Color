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
    _ip=$(kobo_wifi_ip)
    [ -n "$_ip" ] || return 1
    _gw=$(ip route 2>/dev/null | awk '$1 == "default" { for (i = 1; i < NF; i++) if ($i == "via") { print $(i + 1); exit } }')
    [ -n "$_gw" ] || return 1
    ping -c 1 -W 2 "$_gw" >/dev/null 2>&1 && return 0
    # 有的路由器不回 ICMP：网关在 ARP 表里解析到 MAC 也说明二层是通的。
    # DHCP 刚完成时 ARP 可能还没建好：等最多 2 秒，避免把刚拿到的可用连接
    # 当成“没网”然后反复断开重连（这本身会加重 netd / supplicant 的负担）。
    _i=0
    while [ "$_i" -lt 4 ]; do
        awk -v g="$_gw" '$1 == g && $4 != "00:00:00:00:00:00" { f = 1 } END { exit !f }' /proc/net/arp 2>/dev/null && return 0
        usleep 500000
        _i=$((_i + 1))
    done
    # 网关 ICMP/ARP 都不通时再试一次外网 TCP；有些网络只封 ICMP。
    if command -v nc >/dev/null 2>&1; then
        nc -w 2 223.5.5.5 53 </dev/null >/dev/null 2>&1 && return 0
    fi
    return 1
}

wifi_resume() {
    # 标记“正在修网络”：扫描/连接会等它结束，避免在 supplicant 重启中途操作
    date +%s > "$W/wifi.resuming" 2>/dev/null
    wifi_resume_body
    _wr_rc=$?
    rm -f "$W/wifi.resuming" 2>/dev/null
    return $_wr_rc
}

# MTK 唤醒/射频复位后，netd 的 netlink socket 会收到 EIO，随后 binder 线程
# 在 100% CPU 上空转，整个 Android（微信读书/多看）跟着 ANR。
# 等 Wi-Fi 已经拿到地址、接口不再变化后，让 netd 重新打开 socket；
# 只在深睡且这次真的动过射频（或接口曾经消失）时调用，正常唤醒不走。
netd_restart_after_wake() {
    type adb_sh >/dev/null 2>&1 || return 0
    # 快速 watchdog / 面板 WiFi / 唤醒可能同时走到这里：只允许一个在跑。
    if [ -f "$W/netd.restarting" ]; then
        _lt=$(stat -c %Y "$W/netd.restarting" 2>/dev/null || echo 0)
        [ $(( $(date +%s) - _lt )) -lt 30 ] && return 0
        rm -f "$W/netd.restarting" 2>/dev/null
    fi
    touch "$W/netd.restarting" 2>/dev/null || true
    t "netd: restarting after deep wake (fresh netlink socket)"
    ( adb_sh 'stop netd; sleep 2; p=$(pidof netd); [ -n "$p" ] && kill -9 $p; sleep 1; start netd' ) >/dev/null 2>&1 &
    _npid=$!
    ( sleep 10; kill -9 "$_npid" 2>/dev/null ) >/dev/null 2>&1 &
    _wpid=$!
    wait "$_npid" 2>/dev/null
    kill "$_wpid" 2>/dev/null
    sleep 3
    rm -f "$W/android.netid" "$W/netd.restarting" 2>/dev/null || true
}

wifi_resume_body() {
    [ "$(cat "$W/wifi.was" 2>/dev/null)" = 1 ] || { rm -f "$W/wifi.deep_resume" 2>/dev/null; return 0; }   # Wi-Fi was off before sleep: leave it off
    dev=$(kobo_wifi_if)
    _radio_reset=0
    if [ ! -d "/sys/class/net/$dev" ]; then
        t "wifi: interface missing after wake, WMT power on (no module reload)"
        type wifi_diag >/dev/null 2>&1 && wifi_diag "wake: no interface"
        type wifi_interface_recover >/dev/null 2>&1 && wifi_interface_recover
        [ -d "/sys/class/net/$dev" ] || { t "wifi: still no interface"; return 1; }
        _radio_reset=1
    fi
    st=$(cat "/sys/class/net/$dev/operstate" 2>/dev/null)
    ip=$(kobo_wifi_ip)
    wst=$(wpa_cli -i "$dev" status 2>/dev/null | sed -n 's/^wpa_state=//p')
    t "wifi: after wake iface=$dev oper=${st:-?} ip=${ip:-none} wpa=${wst:-none}"
    _deep=0
    _dage=0
    if [ -f "$W/wifi.deep_resume" ]; then
        _dts=$(cat "$W/wifi.deep_resume" 2>/dev/null)
        case "$_dts" in ''|*[!0-9]*) _dts=0 ;; esac
        [ "$_dts" -gt 0 ] && _dage=$(( $(date +%s) - _dts ))
        rm -f "$W/wifi.deep_resume" 2>/dev/null
        _deep=1
    fi
    # 深睡后先看 supplicant 的真实状态。freeze 醒来最常见的是：
    #   wpa_state=COMPLETED（关联还在）但 ip=none（DHCP 租约在冻结期间丢了）
    # 这时只需要续租。以前这里直接 radio cycle，会把还能用的关联打断，
    # 表现就是“唤醒后 WiFi 不自动重连”。
    if [ "$_deep" = 1 ] && [ "$wst" = COMPLETED ] && ! wifi_net_ok; then
        t "wifi: deep resume association alive but lease stale, renew DHCP (no radio reset)"
        _dh=
        type kobo_wifi_dhcp >/dev/null 2>&1 && _dh=$(kobo_wifi_dhcp)
        [ -n "$_dh" ] && t "wifi: deep resume dhcp=$_dh"
        hostnet_write 2>/dev/null || true
        type dns_apply >/dev/null 2>&1 && dns_apply 2>/dev/null || true
    fi
    # 只有「有地址 + supplicant 已连上 + 网关能通」才算好的：唤醒后经常有地址但没有网
    if wifi_net_ok; then
        [ "$_deep" = 1 ] && t "wifi: deep resume kept association ($(kobo_wifi_ip))"
        # 连接续上了也要刷新一次宿主/Android 的 DNS 并做一次联网自检：
        # 睡了一夜后 DHCP/租约可能续过，Android 里还留着旧解析器状态。
        hostnet_write 2>/dev/null || true
        type dns_apply >/dev/null 2>&1 && dns_apply 2>/dev/null || true
        type status_write >/dev/null 2>&1 && status_write
        # 不在干净唤醒时立刻跑 net_selfcheck：freeze 后 Android 还没稳，会误判并触发射频循环。
        return 0
    fi
    # 短 freeze 唤醒时 supplicant 常还停在 SCANNING/ASSOCIATING/ASSOCIATED，自己就能在 1–3 秒内
    # 恢复关联并续租；以前一看到非 COMPLETED 就立刻做 7 秒 WMT 射频循环，把本来能续上的连接打断，
    # 唤醒后 Wi-Fi 反而要十几秒才恢复。这里只在“睡着了 ≤2 分钟且 supplicant 仍活跃”时先推一下
    # reassociate、最多等 4 秒；拿到网就跳过射频循环。长休眠仍直接走下面的干净射频复位。
    if [ "$_deep" = 1 ] && [ "$_dage" -le 120 ] && [ -n "$wst" ] \
       && [ "$wst" != DISCONNECTED ] && [ "$wst" != INACTIVE ] \
       && [ "$wst" != INTERFACE_DISABLED ] && [ "$wst" != UNINITIALIZED ]; then
        _wi=0; _dhcp_try=0
        while [ "$_wi" -lt 4 ]; do
            _ws=$(kobo_wpa -i "$dev" status 2>/dev/null | sed -n 's/^wpa_state=//p')
            case "$_ws" in
                ASSOCIATED|COMPLETED)
                    if [ -z "$(kobo_wifi_ip)" ] && [ "$_dhcp_try" = 0 ]; then
                        _dhcp_try=1
                        if [ -x /sbin/dhcpcd ]; then /sbin/dhcpcd -t 4 "$dev" >/dev/null 2>&1 || true
                        else udhcpc -S -i "$dev" -b -q -t 2 >/dev/null 2>&1 || true; fi
                    fi ;;
                SCANNING|ASSOCIATING)
                    [ "$_wi" -eq 0 ] && wpa_cli -i "$dev" reassociate >/dev/null 2>&1 || true ;;
            esac
            [ -n "$(kobo_wifi_ip)" ] && break
            sleep 1; _wi=$((_wi + 1))
        done
        if [ -n "$(kobo_wifi_ip)" ] && wifi_net_ok; then
            t "wifi: deep resume association recovered in ${_wi}s (no radio reset)"
            hostnet_write 2>/dev/null || true
            type dns_apply >/dev/null 2>&1 && dns_apply 2>/dev/null || true
            type status_write >/dev/null 2>&1 && status_write
            return 0
        fi
        wst=$(kobo_wpa -i "$dev" status 2>/dev/null | sed -n 's/^wpa_state=//p')
        t "wifi: deep resume fast path no network after ${_wi}s (oper=$(cat /sys/class/net/$dev/operstate 2>/dev/null) ip=$(kobo_wifi_ip) wpa=${wst:-?})"
    fi
    # 深度休眠醒来且连接没续上：先做一次不卸模块的 WMT 射频循环，再碰 wlan0。
    # 半死的 MTK 固件直接 ifconfig up 会让 Android 的 netd 卡在 100% CPU，
    # 整个系统（微信读书/多看）跟着 ANR；先 off/on 一次能从源头避免。
    if [ "$_deep" = 1 ]; then
        t "wifi: deep resume lost association, clean radio reset before reconnect"
        type wifi_radio_cycle >/dev/null 2>&1 && wifi_radio_cycle
        _radio_reset=1
        # 射频循环后直接扫描并选一个可见的已保存网络；不要再先等
        # kobo_wifi_set 1 的关联/DHCP 超时（以前会多出 1-3 分钟）。
        if [ -z "$(kobo_wifi_ip)" ]; then
            t "wifi: deep resume: auto-connect after radio reset"
            type wifi_autoconnect >/dev/null 2>&1 && wifi_autoconnect
        fi
    fi
    if [ -z "$(kobo_wifi_ip)" ]; then
        kobo_wifi_set 1
        hostnet_write 2>/dev/null || true
        type dns_apply >/dev/null 2>&1 && dns_apply 2>/dev/null || true
        i=0
        while [ $i -lt 8 ]; do
            [ -n "$(kobo_wifi_ip)" ] && break
            sleep 1; i=$((i + 1))
        done
    fi
    # 不在这里重启 netd：netd 重启会让 system_server 的 NetworkPolicy/NetworkStats
    # 进入 “Bandwidth module disabled” 并 fatal。netd 空转由 bin/netd-patched 修。
    if [ -z "$(kobo_wifi_ip)" ]; then
        # 扫得到 AP = 射频正常，只是没选对网/没关联上：重启 supplicant 就够。
        # 一个 AP 都扫不到 = 长休眠后 MTK 固件卡死：直接重载模块栈，别在射频循环上耗时间。
        if wifi_scan_ok; then
            t "wifi: no address but scan sees APs, hard recovery"
            type wifi_diag >/dev/null 2>&1 && wifi_diag "wake: no address"
            type wifi_hard_recover >/dev/null 2>&1 && wifi_hard_recover
        else
            t "wifi: no address and scan sees no AP, full stack reload"
            type wifi_diag >/dev/null 2>&1 && wifi_diag "wake: no BSS"
            type wifi_full_recover >/dev/null 2>&1 && wifi_full_recover
        fi
        kobo_wifi_set 1
        hostnet_write 2>/dev/null || true
        type dns_apply >/dev/null 2>&1 && dns_apply 2>/dev/null || true
        i=0
        while [ $i -lt 12 ]; do
            [ -n "$(kobo_wifi_ip)" ] && break
            sleep 1; i=$((i + 1))
        done
    fi
    # 先分清是“没选对网”还是“驱动/固件卡死”：扫不到任何 AP 就是后者。
    # 这种情况下只重启 supplicant / 射频 off-on 都救不回来（实测休眠 9 小时后
    # 扫描一直 0 BSS，dmesg 里全是 WMT_open wait_event_timeout -EIO），必须重载模块栈。
    if ! wifi_net_ok; then
        if ! wifi_scan_ok; then
            t "wifi: wake scan sees no AP, full stack reload"
            type wifi_diag >/dev/null 2>&1 && wifi_diag "wake: no BSS after light recovery"
            type wifi_full_recover >/dev/null 2>&1 && wifi_full_recover
            kobo_wifi_set 1
            hostnet_write 2>/dev/null || true
            type dns_apply >/dev/null 2>&1 && dns_apply 2>/dev/null || true
            i=0
            while [ $i -lt 10 ]; do
                [ -n "$(kobo_wifi_ip)" ] && break
                sleep 1; i=$((i + 1))
            done
        fi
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
    type status_write >/dev/null 2>&1 && status_write
    ( net_selfcheck ) </dev/null >>"$LOG" 2>&1 &
    if ! wifi_net_ok; then
        ( wifi_autorecover_loop ) </dev/null >>"$LOG" 2>&1 &
    fi
}

hostnet_write() {
    dev=$(ip route 2>/dev/null | awk '$1 == "default" { for (i = 1; i < NF; i++) if ($i == "dev") { print $(i + 1); exit } }')
    gw=$(ip route 2>/dev/null | awk '$1 == "default" { for (i = 1; i < NF; i++) if ($i == "via") { print $(i + 1); exit } }')
    [ -n "$dev" ] || dev=${WIFI_IF:-wlan0}
    # 以默认路由的源地址为准（wlan0 上可能残留旧租约地址）
    ip4=$(kobo_wifi_ip)
    addr=
    [ -n "$ip4" ] && addr="$ip4/24"
    if [ -z "$addr" ]; then
        addr=$(ip -4 addr show dev "$dev" 2>/dev/null | awk '$1 == "inet" { print $2; exit }')
    fi
    {
        echo "iface=$dev"
        [ -n "$addr" ] && echo "addr=$addr"
        [ -n "$gw" ] && echo "gw=$gw"
        # 只写当前链路的 DNS（dns_apply 已按网关/同网段过滤）。不再把 /etc/resolv.conf
        # 里旧网络残留的 nameserver 写进来：上一个网络的 DNS 排在前面时，
        # 会出现“Wi-Fi 已连接、IP 能通，但所有域名都解析失败 = 没网”。
        for d in $ANDROID_DNS; do echo "dns=$d"; done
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

# 把 Android 侧的网络现场写进日志（每次开机一次；失败时再写一次）。
net_diag_android() {
    {
        echo "=== android net diag $(date '+%F %T') ==="
        adb_sh 'date' 2>&1
        adb_sh 'getprop net.dns1' 2>&1
        adb_sh 'getprop net.dns2' 2>&1
        adb_sh 'ip route' 2>&1
        adb_sh 'ip rule' 2>&1
        adb_sh 'dumpsys connectivity' 2>&1 | head -60
        adb_sh 'ping -c 1 -W 2 223.5.5.5' 2>&1
        adb_sh 'ping -c 1 -W 2 www.baidu.com' 2>&1
        echo "=== android net diag end ==="
    } >> "$LOG" 2>&1
}

# Android 侧 DNS 自检：宿主有 IP、网关也通，但应用打不开时，先重设 DNS；
# 还不行就安全地重连一次 Wi-Fi（不重载模块），并留下现场日志。
net_android_dns_bad() {
    _o=$(adb_sh 'ping -c 1 -W 2 www.baidu.com 2>&1' 2>/dev/null) || true
    case "$_o" in
        *"bad address"*|*"Unknown host"*|*"unknown host"*|*"unable to resolve"*) return 0 ;;
    esac
    return 1
}

net_android_ip_bad() {
    _o=$(adb_sh 'ping -c 1 -W 2 223.5.5.5 2>&1' 2>/dev/null) || true
    case "$_o" in
        *"100% packet loss"*|*"100% loss"*|*"unreachable"*|*"Network is down"*) return 0 ;;
    esac
    return 1
}

# 唤醒后仍然没网：不重载模块，后台每分钟做一次干净的射频循环 + 自动连接，最多 10 次。
# 全程无人值守；用户打开 Wi-Fi 页/连接时会和它串行，不会互相打断。
wifi_autorecover_loop() {
    [ -f "$W/wifi.autorecover" ] && return 0
    echo $$ > "$W/wifi.autorecover" 2>/dev/null || return 0
    _i=0
    while [ "$_i" -lt 6 ]; do
        sleep 60
        # 用户关了 Wi-Fi / 正在传书安装 / 又休眠了：不要打扰
        [ -f "$SYS/wifi.off" ] && break
        [ -f "$W/sleeping" ] && continue
        [ -f "$W/fwd.id" ] && continue
        alive "$W/installing" && continue
        wifi_net_ok && break
        t "wifi: auto retry $((_i + 1))/6 (clean radio cycle)"
        type wifi_radio_cycle >/dev/null 2>&1 && wifi_radio_cycle
        type wifi_autoconnect >/dev/null 2>&1 && wifi_autoconnect
        type hostnet_write >/dev/null 2>&1 && hostnet_write 2>/dev/null || true
        type dns_apply >/dev/null 2>&1 && dns_apply 2>/dev/null || true
        _i=$((_i + 1))
    done
    rm -f "$W/wifi.autorecover" 2>/dev/null
}

net_selfcheck() {
    [ -f "$SYS/wifi.off" ] && return 0
    [ -f "$W/sleeping" ] && return 0
    _lk="$W/net.selfcheck.lock"
    if ! mkdir "$_lk" 2>/dev/null; then
        _lt=$(stat -c %Y "$_lk" 2>/dev/null || echo 0)
        [ $(( $(date +%s) - _lt )) -gt 120 ] && rmdir "$_lk" 2>/dev/null && mkdir "$_lk" 2>/dev/null || return 0
    fi
    trap 'rmdir "$_lk" 2>/dev/null' 0
    if ! wifi_net_ok; then
        dev=$(kobo_wifi_if)
        _ip=$(kobo_wifi_ip)
        _oper=$(cat "/sys/class/net/$dev/operstate" 2>/dev/null)
        _wst=$(kobo_wpa -i "$dev" status 2>/dev/null | sed -n 's/^wpa_state=//p')
        _gw=$(ip route 2>/dev/null | awk '$1=="default" { for (i=1;i<NF;i++) if ($i=="via") { print $(i+1); exit } }')
        t "net: selfcheck: host gateway check failed (ip=${_ip:-none} oper=${_oper:-?} wpa=${_wst:-?} gw=${_gw:-none})"
        # 用户是在用（传书/安装/编译）时只记现场，不动当前连接
        if [ -f "$W/fwd.id" ] || alive "$W/installing" || [ -f "$W/compile.lock" ]; then return 0; fi
        # 轻度恢复（不做 WMT 射频复位，避免试探性循环）：续租或重关联，再刷新 hostnet/DNS
        if [ -n "$_ip" ] && [ "$_wst" = COMPLETED ]; then
            _dh=
            type kobo_wifi_dhcp >/dev/null 2>&1 && _dh=$(kobo_wifi_dhcp)
            [ -n "$_dh" ] && t "net: selfcheck: dhcp=$_dh"
        else
            kobo_wpa -i "$dev" reconnect >/dev/null 2>&1 || true
            kobo_wpa -i "$dev" reassociate >/dev/null 2>&1 || true
            sleep 2
            if [ -z "$(kobo_wifi_ip)" ]; then
                _dh=
                type kobo_wifi_dhcp >/dev/null 2>&1 && _dh=$(kobo_wifi_dhcp)
                [ -n "$_dh" ] && t "net: selfcheck: dhcp=$_dh"
            fi
        fi
        type hostnet_write >/dev/null 2>&1 && hostnet_write 2>/dev/null || true
        type dns_apply >/dev/null 2>&1 && dns_apply 2>/dev/null || true
        if wifi_net_ok; then
            t "net: selfcheck: network recovered (ip=$(kobo_wifi_ip) wpa=$(kobo_wpa -i "$dev" status 2>/dev/null | sed -n 's/^wpa_state=//p'))"
            type status_write >/dev/null 2>&1 && status_write
        else
            t "net: selfcheck: network still down (ip=$(kobo_wifi_ip) oper=$(cat /sys/class/net/$dev/operstate 2>/dev/null) wpa=$(kobo_wpa -i "$dev" status 2>/dev/null | sed -n 's/^wpa_state=//p'))"
        fi
        return 0
    fi
    type hostnet_fix_rules >/dev/null 2>&1 && hostnet_fix_rules 2>/dev/null || true
    _hostbad=0
    _pingbad=0
    ping -c 1 -W 2 223.5.5.5 >/dev/null 2>&1 || _pingbad=1
    _tcpbad=0
    if command -v nc >/dev/null 2>&1; then
        nc -w 3 223.5.5.5 53 </dev/null >/dev/null 2>&1 || _tcpbad=1
    fi
    # 只有 ICMP 和 TCP 都失败（或没有 nc 时 ICMP 失败）才认为链路有问题；
    # 有些网络封 ICMP 但 TCP 正常，不能因此断开重连。
    if [ "$_pingbad" = 1 ] && { [ "$_tcpbad" = 1 ] || ! command -v nc >/dev/null 2>&1; }; then
        t "net: host cannot reach 223.5.5.5 (icmp=$_pingbad tcp=$_tcpbad)"
        _hostbad=1
    fi
    if [ "$_hostbad" = 0 ] && ! net_android_ip_bad && ! net_android_dns_bad; then return 0; fi
    t "net: Android/network is not usable (hostbad=$_hostbad), reapplying"
    type dns_apply >/dev/null 2>&1 && ( dns_apply ) </dev/null >>"$LOG" 2>&1 || true
    # 不再 flushdefaultif：netd 的 resolver 命令在唤醒后可能死循环。
    sleep 2
    _pingbad=0; ping -c 1 -W 2 223.5.5.5 >/dev/null 2>&1 || _pingbad=1
    _tcpbad=0
    if command -v nc >/dev/null 2>&1; then nc -w 3 223.5.5.5 53 </dev/null >/dev/null 2>&1 || _tcpbad=1; fi
    if [ "$_pingbad" = 0 ] || { [ "$_tcpbad" = 0 ] && command -v nc >/dev/null 2>&1; }; then _hostbad=0; fi
    if [ "$_hostbad" = 0 ] && ! net_android_ip_bad && ! net_android_dns_bad; then t "net: fixed after DNS reapply"; return 0; fi
    # 传书 / 安装 / 编译中不要断网；只重设 DNS，等下一次唤醒再试
    if [ -f "$W/fwd.id" ] || alive "$W/installing" || [ -f "$W/compile.lock" ]; then
        t "net: DNS still failing but transfer/install busy, skip reconnect"
        return 0
    fi
    _now=$(date +%s); _last=$(cat "$W/net.selfcheck.ts" 2>/dev/null)
    case "$_last" in ''|*[!0-9]*) _last=0 ;; esac
    if [ $((_now - _last)) -lt 300 ]; then
        t "net: reconnect skipped (cooldown $((_now - _last))s)"
        return 0
    fi
    echo "$_now" > "$W/net.selfcheck.ts" 2>/dev/null || true
    # 不在 Android 醒着时自动做 WMT 射频循环：会触发 netd/EthernetNetworkFactory
    # 用户态死循环，严重时 system_server Watchdog 重启。
    t "net: network still unusable, skip automatic radio reset (stability)"
    sleep 2
    _pingbad=0; ping -c 1 -W 2 223.5.5.5 >/dev/null 2>&1 || _pingbad=1
    _tcpbad=0
    if command -v nc >/dev/null 2>&1; then nc -w 3 223.5.5.5 53 </dev/null >/dev/null 2>&1 || _tcpbad=1; fi
    _hostbad=0
    if [ "$_pingbad" = 1 ] && { [ "$_tcpbad" = 1 ] || ! command -v nc >/dev/null 2>&1; }; then _hostbad=1; fi
    if [ "$_hostbad" != 0 ] || net_android_ip_bad || net_android_dns_bad; then
        t "net: still unusable after reconnect"
        net_diag_android
    else
        t "net: fixed after reconnect"
    fi
}

# 醒着的时候每 120 秒做一次网络自检（以前只在唤醒后做 net_selfcheck）：静默掉网/丢 DNS 时
# 下载会一直卡到超时（微信读书 2026-12-16 17:17–17:21 真实日志：UnknownHost/SocketTimeout/
# No route to host 连续 2.5 分钟，开机后没人发现）。后台子 shell 跑，不阻塞看门狗。
net_watch_tick() {
    [ -f "$SYS/wifi.off" ] && return 0
    [ -f "$W/sleeping" ] || [ -f "$W/frozen" ] || [ -f "$W/saver_frozen" ] && return 0
    [ -d "/sys/class/net/$(kobo_wifi_if)" ] || return 0
    _nw=$(date +%s 2>/dev/null || echo 0)
    _nl=$(cat "$W/net.watch.ts" 2>/dev/null)
    case "$_nl" in ''|*[!0-9]*) _nl=0 ;; esac
    [ $((_nw - _nl)) -ge "${NET_WATCH_S:-120}" ] || return 0
    echo "$_nw" > "$W/net.watch.ts" 2>/dev/null || true
    ( net_selfcheck ) </dev/null >>"$LOG" 2>&1 &
    return 0
}

# 进 Android 后把 Wi-Fi 拉起来：接口在、已有地址就直接用；接口没了只做 WMT 上电，
# 否则只做一次 kobo_wifi_set 1（supplicant + DHCP），不会动模块。
wifi_boot_ensure() {
    [ -f "$SYS/wifi.off" ] && return 0
    dev=$(kobo_wifi_if)
    if [ -d "/sys/class/net/$dev" ] && [ -n "$(kobo_wifi_ip)" ] && wifi_net_ok; then
        hostnet_write 2>/dev/null || true
        type dns_apply >/dev/null 2>&1 && dns_apply 2>/dev/null || true
        t "wifi: boot ensure: already online ($(kobo_wifi_ip))"
        return 0
    fi
    if [ ! -d "/sys/class/net/$dev" ]; then
        # Kobo 系统里关掉 Wi-Fi 时 wlan0 本来就不存在。这里不能重载 MTK 模块：
        # 用户实测在“Wi-Fi 关闭”状态下重载会 insmod 失败并导致整机重启/闪退。
        # 保持关闭；用户从 Kobo 或 VeraDroid 打开 Wi-Fi 后再恢复。
        t "wifi: boot ensure: $dev missing (Kobo Wi-Fi off?), leaving it off"
        return 1
    fi
    kobo_wifi_set 1
    if ! wifi_net_ok; then
        t "wifi: boot ensure: no usable network, autoconnect"
        type wifi_autoconnect >/dev/null 2>&1 && wifi_autoconnect
    fi
    if ! wifi_net_ok; then
        t "wifi: boot ensure: still no usable network, radio cycle + autoconnect"
        type wifi_radio_cycle >/dev/null 2>&1 && wifi_radio_cycle
        type wifi_autoconnect >/dev/null 2>&1 && wifi_autoconnect
    fi
    hostnet_write 2>/dev/null || true
    type dns_apply >/dev/null 2>&1 && dns_apply 2>/dev/null || true
    t "wifi: boot ensure done ip=$(kobo_wifi_ip)"
    # 让传输页/面板立刻拿到这次租约的 IP（status 文件可能是重装前留下的旧地址）
    type status_write >/dev/null 2>&1 && status_write
    # Android 刚起来时 adb_sh / netd 还没稳，等 20 秒再自检
    ( sleep 20; net_selfcheck ) </dev/null >>"$LOG" 2>&1 &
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
    # 开机时网络可能已经在线：hostnet 里除了 iface/addr 也要有当前 DNS
    type dns_apply >/dev/null 2>&1 && dns_apply 2>/dev/null || true
}
