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
# Has an address and the gateway answers ping (an address alone is not enough: after wake-up it is often "connected but no internet")
wifi_net_ok() {
    _ip=$(kobo_wifi_ip)
    [ -n "$_ip" ] || return 1
    _gw=$(ip route 2>/dev/null | awk '$1 == "default" { for (i = 1; i < NF; i++) if ($i == "via") { print $(i + 1); exit } }')
    [ -n "$_gw" ] || return 1
    ping -c 1 -W 2 "$_gw" >/dev/null 2>&1 && return 0
    # Some routers don't answer ICMP: the gateway resolving to a MAC in the ARP table also shows layer 2 works.
    # Right after DHCP the ARP entry may not exist yet: wait up to 2 s, so a freshly working connection
    # is not taken for "no internet" and then disconnected / reconnected over and over (which itself loads netd / supplicant more).
    _i=0
    while [ "$_i" -lt 4 ]; do
        awk -v g="$_gw" '$1 == g && $4 != "00:00:00:00:00:00" { f = 1 } END { exit !f }' /proc/net/arp 2>/dev/null && return 0
        usleep 500000
        _i=$((_i + 1))
    done
    # If both gateway ICMP and ARP fail, try one external TCP connection; some networks only block ICMP.
    if command -v nc >/dev/null 2>&1; then
        nc -w 2 223.5.5.5 53 </dev/null >/dev/null 2>&1 && return 0
    fi
    return 1
}

wifi_resume() {
    # Mark "network repair in progress": scan / connect wait for it to finish, so nothing runs in the middle of a supplicant restart
    date +%s > "$W/wifi.resuming" 2>/dev/null
    wifi_resume_body
    _wr_rc=$?
    rm -f "$W/wifi.resuming" 2>/dev/null
    return $_wr_rc
}

# After an MTK wake-up / radio reset, netd's netlink socket gets EIO, then its binder threads
# spin at 100% CPU and all of Android (WeRead / Duokan) ANRs with it.
# Once Wi-Fi has an address and the interface stops changing, have netd reopen the socket;
# only called after deep sleep when the radio was really touched this time (or the interface had disappeared), not on a normal wake.
netd_restart_after_wake() {
    type adb_sh >/dev/null 2>&1 || return 0
    # The fast watchdog / panel Wi-Fi / wake-up may all get here at once: only one may run.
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
        if [ ! -d "/sys/class/net/$dev" ]; then
            # Don't give up here: in the background, retry a radio cycle + auto-connect every minute
            t "wifi: still no interface, retrying in background"
            ( wifi_autorecover_loop ) </dev/null >>"$LOG" 2>&1 &
            return 1
        fi
        _radio_reset=1
    fi
    st=$(cat "/sys/class/net/$dev/operstate" 2>/dev/null)
    ip=$(kobo_wifi_ip)
    wst=$(wpa_cli -i "$dev" status 2>/dev/null | sed -n 's/^wpa_state=//p')
    t "wifi: after wake iface=$dev oper=${st:-?} ip=${ip:-none} wpa=${wst:-none}"
    _deep=0
    if [ -f "$W/wifi.deep_resume" ]; then
        rm -f "$W/wifi.deep_resume" 2>/dev/null
        _deep=1
    fi
    # After deep sleep, first look at supplicant's real state. The most common case after freeze is:
    #   wpa_state=COMPLETED (association still there) but ip=none (DHCP lease lost while frozen)
    # Then only a lease renewal is needed. This used to go straight to a radio cycle, breaking an association that still worked,
    # which showed up as "Wi-Fi doesn't reconnect after wake-up".
    if [ "$_deep" = 1 ] && [ "$wst" = COMPLETED ] && ! wifi_net_ok; then
        t "wifi: deep resume association alive but lease stale, renew DHCP (no radio reset)"
        _dh=
        type kobo_wifi_dhcp >/dev/null 2>&1 && _dh=$(kobo_wifi_dhcp)
        [ -n "$_dh" ] && t "wifi: deep resume dhcp=$_dh"
        hostnet_write 2>/dev/null || true
        type dns_apply >/dev/null 2>&1 && dns_apply 2>/dev/null || true
    fi
    # Only "address + supplicant connected + gateway reachable" counts as good: after wake-up there is often an address but no internet
    if wifi_net_ok; then
        [ "$_deep" = 1 ] && t "wifi: deep resume kept association ($(kobo_wifi_ip))"
        # Even when the connection survived, refresh host / Android DNS once and run a connectivity self-check:
        # after a night asleep DHCP / the lease may have been renewed while Android still holds stale resolver state.
        hostnet_write 2>/dev/null || true
        type dns_apply >/dev/null 2>&1 && dns_apply 2>/dev/null || true
        type status_write >/dev/null 2>&1 && status_write
        # Don't run net_selfcheck right away on a clean wake: Android is not settled yet after freeze, misjudges and triggers a radio cycle.
        return 0
    fi
    # Woke from deep sleep and the connection did not survive: first do a WMT radio cycle without unloading modules, then touch wlan0.
    # Doing ifconfig up straight on half-dead MTK firmware leaves Android's netd stuck at 100% CPU
    # and the whole system (WeRead / Duokan) ANRs with it; one off/on first avoids that at the source.
    if [ "$_deep" = 1 ]; then
        # Wi-Fi was properly turned off before sleep and wifi_interface_recover just re-powered the chip:
        # don't do another radio cycle (5+ s extra, and another disconnect).
        if [ "$_radio_reset" = 1 ]; then
            t "wifi: deep resume after clean power-off, chip already re-powered"
            kobo_wifi_set 1
        else
            t "wifi: deep resume lost association, clean radio reset before reconnect"
            type wifi_radio_cycle >/dev/null 2>&1 && wifi_radio_cycle
            _radio_reset=1
        fi
        # After the radio cycle, scan and select a visible saved network right away; don't first wait out
        # the association / DHCP timeouts of kobo_wifi_set 1 (that used to add 1-3 minutes).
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
    # Don't restart netd here: a netd restart puts system_server's NetworkPolicy/NetworkStats
    # into "Bandwidth module disabled" and fatal. netd spinning is fixed by bin/netd-patched.
    if [ -z "$(kobo_wifi_ip)" ]; then
        # AP visible in scan = radio is fine, just the wrong network / not associated: restarting supplicant is enough.
        # Not a single AP in scan = MTK firmware hung after a long sleep: reload the module stack directly, don't waste time on radio cycles.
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
    # First tell "wrong network selected" from "driver / firmware hung": no AP in scan at all means the latter.
    # In that case restarting supplicant / radio off-on cannot recover it (measured: after 9 hours asleep
    # scans stayed at 0 BSS, dmesg full of WMT_open wait_event_timeout -EIO); the module stack must be reloaded.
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
        # After wake-up this driver often only sees 5 GHz: if a same-name -5G network is saved, switch to it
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
        # Still no internet: first select a "currently visible saved network" (instead of waiting for the last one)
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
    # Go by the default route's source address (wlan0 may still carry an old lease's address)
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
        # Only write the current link's DNS (dns_apply already filtered by gateway / subnet). No longer copy in
        # leftover nameservers of an old network from /etc/resolv.conf: with the previous network's DNS first,
        # you get "Wi-Fi connected, IP reachable, but every name fails to resolve = no internet".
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

# Write Android's network state to the log (once per boot; once more on failure).
net_diag_android() {
    {
        echo "=== android net diag $(date '+%F %T') ==="
        adb_sh 'date' 2>&1
        adb_sh 'getprop net.dns1' 2>&1
        adb_sh 'getprop net.dns2' 2>&1
        adb_sh 'ip route' 2>&1
        adb_sh 'ip rule' 2>&1
        adb_sh 'dumpsys connectivity' 2>&1 | head -n 60
        adb_sh 'ping -c 1 -W 2 223.5.5.5' 2>&1
        adb_sh 'ping -c 1 -W 2 www.baidu.com' 2>&1
        echo "=== android net diag end ==="
    } >> "$LOG" 2>&1
}

# Android DNS self-check: host has an IP and the gateway is reachable but apps can't load: reset DNS first;
# if that doesn't help, safely reconnect Wi-Fi once (no module reload) and leave a state log.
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

# Still no internet after wake-up: without reloading modules, do a clean radio cycle + auto-connect in the background every minute, at most 10 times.
# Fully unattended; when the user opens the Wi-Fi page / connects, it serialises with them, neither interrupts the other.
wifi_autorecover_loop() {
    [ -f "$W/wifi.autorecover" ] && return 0
    echo $$ > "$W/wifi.autorecover" 2>/dev/null || return 0
    _i=0
    while [ "$_i" -lt 6 ]; do
        sleep 60
        # User turned Wi-Fi off / transfer or install in progress / asleep again: don't interfere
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
        t "net: selfcheck: host gateway check failed (ip=$(kobo_wifi_ip) gw=$(ip route 2>/dev/null | awk '$1=="default" { for (i=1;i<NF;i++) if ($i=="via") { print $(i+1); exit } }'))"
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
    # Only when both ICMP and TCP fail (or ICMP fails without nc) is the link considered broken;
    # some networks block ICMP but TCP works, which must not cause a disconnect / reconnect.
    if [ "$_pingbad" = 1 ] && { [ "$_tcpbad" = 1 ] || ! command -v nc >/dev/null 2>&1; }; then
        t "net: host cannot reach 223.5.5.5 (icmp=$_pingbad tcp=$_tcpbad)"
        _hostbad=1
    fi
    if [ "$_hostbad" = 0 ] && ! net_android_ip_bad && ! net_android_dns_bad; then return 0; fi
    t "net: Android/network is not usable (hostbad=$_hostbad), reapplying"
    type dns_apply >/dev/null 2>&1 && ( dns_apply ) </dev/null >>"$LOG" 2>&1 || true
    # No more flushdefaultif: netd's resolver command can loop forever after wake-up.
    sleep 2
    _pingbad=0; ping -c 1 -W 2 223.5.5.5 >/dev/null 2>&1 || _pingbad=1
    _tcpbad=0
    if command -v nc >/dev/null 2>&1; then nc -w 3 223.5.5.5 53 </dev/null >/dev/null 2>&1 || _tcpbad=1; fi
    if [ "$_pingbad" = 0 ] || { [ "$_tcpbad" = 0 ] && command -v nc >/dev/null 2>&1; }; then _hostbad=0; fi
    if [ "$_hostbad" = 0 ] && ! net_android_ip_bad && ! net_android_dns_bad; then t "net: fixed after DNS reapply"; return 0; fi
    # Don't drop the network during transfer / install / compile; only reset DNS, retry at the next wake-up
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
    # Don't do WMT radio cycles automatically while Android is awake: it triggers a netd/EthernetNetworkFactory
    # user-space infinite loop, in bad cases a system_server Watchdog restart.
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

# Bring Wi-Fi up after entering Android: if the interface exists and has an address, use it; if the interface is gone, only WMT power-on;
# otherwise just one kobo_wifi_set 1 (supplicant + DHCP), modules untouched.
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
        # With Wi-Fi off in the Kobo system, wlan0 simply doesn't exist. Don't reload the MTK modules here:
        # a user found that reloading while "Wi-Fi off" makes insmod fail and reboots / crashes the whole device.
        # Stay off; recover once the user turns Wi-Fi on from Kobo or VeraDroid.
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
    # Give the Transfer page / panel this lease's IP right away (the status file may hold an old address from before the reinstall)
    type status_write >/dev/null 2>&1 && status_write
    # Android has just started, adb_sh / netd are not settled yet: wait 20 s before the self-check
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
    # At boot the network may already be online: hostnet needs the current DNS besides iface/addr
    type dns_apply >/dev/null 2>&1 && dns_apply 2>/dev/null || true
}
