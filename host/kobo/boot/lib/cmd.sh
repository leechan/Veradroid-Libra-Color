# SPDX-License-Identifier: GPL-3.0-or-later
# Host command listener ($X/ctl/cmd) for VeraDroid on Kobo.

numeric() { case "$1" in ''|*[!0-9]*) return 1 ;; esac; }
[ -f "$VD/boot/lib/appprof.sh" ] && . "$VD/boot/lib/appprof.sh"

fwd_off() { rm -f "$W/fwd.id"; }
fwd_on() {
    upload_dir_fix 2>/dev/null || true
    # Shared host network (wlan0) has no firewall blocking LAN ports on Kobo
    echo "host:$1" > "$W/fwd.id"
    t "fwd: port $1 reachable directly on $(kobo_wifi_ip):$1 (hostnet)"
}

rotate_apply() {
    rnew=$(rot_deg); rold=$(cat "$W/rotate" 2>/dev/null)
    if [ -z "$rold" ]; then
        # 没有旋转记录（显示层刚重启过）：只要显示和输入都在跑，就按当前设置重新对齐，
        # 避免出现“屏幕转了、触摸/翻页键没转”这种画面和操作对不上的状态。
        if [ -f "$W/rotate.live" ] && alive "$W/input.pid" && alive "$W/epd.pid"; then
            gestures_write
            epd_send ROT "$rnew"
            echo "$rnew" > "$W/rotate"
            t "rotate -> $rnew (live, no previous state)"
        fi
        return 0
    fi
    [ "$rnew" = "$rold" ] && return 0
    if [ $((rnew % 180)) = $((rold % 180)) ] && [ -f "$W/rotate.live" ] && alive "$W/input.pid" && alive "$W/epd.pid"; then
        gestures_write
        epd_send ROT "$rnew"
        echo "$rnew" > "$W/rotate"
        t "rotate $rold -> $rnew (live)"
    else
        t "rotate $rold -> $rnew: restarting Android"
        do_restart
    fi
}

_subpid() {
    _sp=
    [ -r /proc/self/stat ] && read -r _sp _ < /proc/self/stat 2>/dev/null || true
    echo "${_sp:-$$}"
}

wifi_list() {
    # supplicant 挂掉时列表只剩配置文件；先把它拉起来（快，socket 在就直接返回）
    kobo_wifi_up >/dev/null 2>&1 || true
    _tp="$X/ctl/wifi.list.tmp.$(_subpid)"
    cur=$(kobo_wifi_current)
    cur_hex=
    [ -n "$cur" ] && cur_hex=$(printf '%s' "$cur" | od -An -v -tx1 | tr -d ' \n')
    kobo_wifi_saved | while IFS= read -r n; do
        n_hex=$(kobo_ssid_hex "$n")
        if [ -n "$cur_hex" ] && [ "$n_hex" = "$cur_hex" ]; then printf '*%s\n' "$n"; else printf ' %s\n' "$n"; fi
    done > "$_tp"
    chmod 644 "$_tp" 2>/dev/null
    mv -f "$_tp" "$X/ctl/wifi.list"
}

wifi_result() {
    _tp="$X/ctl/wifi.result.tmp.$(_subpid)"
    printf '%s\n' "$@" > "$_tp" && chmod 644 "$_tp" 2>/dev/null && mv -f "$_tp" "$X/ctl/wifi.result"
}

wifi_scan() {
    _tp="$X/ctl/wifi.scan.tmp.$(_subpid)"
    _mp="$X/ctl/wifi.scan.meta.tmp.$(_subpid)"
    if ! wifi_lock scan 40; then
        t "wifi: scan busy (connect in progress)"
        # 也让界面立刻知道：写一个空结果 + meta，别让它等到超时
        : > "$_tp"
        printf 'state=busy\ncount=0\ntime=%s\n' "$(date +%s)" > "$_mp"
        chmod 644 "$_tp" "$_mp" 2>/dev/null
        mv -f "$_mp" "$X/ctl/wifi.scan.meta"
        mv -f "$_tp" "$X/ctl/wifi.scan"
        return 1
    fi
    printf 'state=scanning\ncount=0\ntime=%s\n' "$(date +%s)" > "$_mp"
    chmod 644 "$_mp" 2>/dev/null
    mv -f "$_mp" "$X/ctl/wifi.scan.meta"
    if kobo_wifi_scan > "$_tp" 2>/dev/null; then _st=ok; else _st=noap; fi
    _n=$(awk 'NF { c++ } END { print c + 0 }' "$_tp" 2>/dev/null)
    if [ "${_n:-0}" -gt 0 ]; then _st=ok
    elif ! kobo_wifi_up >/dev/null 2>&1; then _st=nosupp
    fi
    t "wifi: scan result state=$_st count=${_n:-0}"
    printf 'state=%s\ncount=%s\ntime=%s\n' "$_st" "${_n:-0}" "$(date +%s)" > "$_mp"
    chmod 644 "$_tp" 2>/dev/null; chmod 644 "$_mp" 2>/dev/null
    mv -f "$_mp" "$X/ctl/wifi.scan.meta"
    mv -f "$_tp" "$X/ctl/wifi.scan"
    wifi_unlock
    return 0
}

wifi_connect_finish() { # $1 = essid hex, $2 = error（空 = 成功）
    if [ -z "$2" ]; then
        # 有 IP 不等于有网：网关都通不了时不能报“已连接”，否则界面显示连上、实际打不开
        if type wifi_net_ok >/dev/null 2>&1 && ! wifi_net_ok; then
            t "wifi: $1 has an address but the gateway is unreachable, renewing once"
            kobo_wifi_dhcp >/dev/null 2>&1 || true
        fi
        if type wifi_net_ok >/dev/null 2>&1 && ! wifi_net_ok; then
            t "wifi: connect done err=nogw (address $(kobo_wifi_ip), no gateway)"
            wifi_result ok=0 "error=nogw" "essid=$1"
            wifi_state_write state=offline "err=nogw"
            wifi_list; status_write; wifi_unlock
            return 0
        fi
        hostnet_write 2>/dev/null || true
        type dns_apply >/dev/null 2>&1 && dns_apply 2>/dev/null || true
        wifi_result ok=1 "essid=$1"
        wifi_state_write state=online ssid="$(kobo_wifi_current)" ip="$(kobo_wifi_ip)"
    else
        wifi_result ok=0 "error=$2" "essid=$1"
        wifi_state_write state=offline "err=$2"
    fi
    t "wifi: connect done err=${2:-ok} after $(( $(date +%s) - ${WIFI_CONNECT_T0:-$(date +%s)} ))s"
    wifi_list; status_write
    wifi_unlock
}

wifi_connect() {
    rm -f "$X/ctl/wifi.result" 2>/dev/null || true
    hex=$1
    case "$hex" in ''|*[!0-9a-f]*) wifi_result ok=0 "error=bad name"; return 1 ;; esac
    dev=$(kobo_wifi_if)
    if ! wifi_lock connect 45; then
        t "wifi: connect busy"
        wifi_result ok=0 "error=busy" "essid=$hex"
        return 1
    fi
    WIFI_CONNECT_T0=$(date +%s)
    want=$(wifi_hex2str "$hex")
    psk=
    if [ -f "$W/wifi.psk" ]; then
        read -r phn php < "$W/wifi.psk" 2>/dev/null || true
        rm -f "$W/wifi.psk"
        if [ "$phn" = "$hex" ] && [ -n "$php" ]; then
            psk=$(wifi_hex2str "$php")
        fi
    fi

    # 1) supplicant / 接口就绪（唤醒后经常是死的）
    if ! kobo_wifi_up; then
        if [ ! -d "/sys/class/net/$dev" ]; then
            t "wifi: $dev missing before connect, WMT power on"
            type wifi_interface_recover >/dev/null 2>&1 && wifi_interface_recover
        else
            t "wifi: supplicant not ready before connect, hard recover"
            type wifi_hard_recover >/dev/null 2>&1 && wifi_hard_recover
        fi
        if ! kobo_wifi_up; then
            # 接口在但 supplicant 起不来：先做一次射频循环（不动模块）再试
            t "wifi: supplicant not up, radio cycle then retry"
            type wifi_radio_cycle >/dev/null 2>&1 && wifi_radio_cycle
        fi
        if ! kobo_wifi_up; then
            type wifi_diag >/dev/null 2>&1 && wifi_diag "connect $want: no supplicant"
            wifi_connect_finish "$hex" nodev; return 1
        fi
    fi

    # 2) 先确认这个 SSID 真的在附近：不在就直接报 notfound，
    #    不去死等、更不重载模块栈（那样会把本来正常的 Wi-Fi 弄没）
    if ! kobo_wifi_ssid_near "$want"; then
        t "wifi: $want not in range, giving up early"
        wifi_connect_finish "$hex" notfound; return 0
    fi

    # 3) 选网 / 建网
    if [ -n "$psk" ]; then
        kobo_wifi_connect_new "$want" "$psk" || { wifi_connect_finish "$hex" create; return 0; }
    else
        kobo_wifi_select "$want" || kobo_wifi_connect_new "$want" "" || { wifi_connect_finish "$hex" create; return 0; }
    fi
    WIFI_LOG_MARK=$(wc -l 2>/dev/null < /var/log/messages || echo 0)
    r=$(kobo_wifi_wait_assoc 8)
    t "wifi: connect $want assoc=$r"

    if [ "$r" = auth ]; then wifi_connect_finish "$hex" auth; return 0; fi
    if [ "$r" != completed ]; then
        # 只在 SSID 仍然在附近时才做一次硬恢复（只重启 supplicant，不动模块）
        if ! kobo_wifi_ssid_near "$want"; then
            t "wifi: $want disappeared after assoc timeout"
            wifi_connect_finish "$hex" notfound; return 0
        fi
        type wifi_diag >/dev/null 2>&1 && wifi_diag "connect $want: assoc failed ($r)"
        type wifi_hard_recover >/dev/null 2>&1 && wifi_hard_recover
        if [ -n "$psk" ]; then kobo_wifi_connect_new "$want" "$psk" || kobo_wifi_select "$want" || true
        else kobo_wifi_select "$want" || kobo_wifi_connect_new "$want" "" || true
        fi
        WIFI_LOG_MARK=$(wc -l 2>/dev/null < /var/log/messages || echo 0)
        r=$(kobo_wifi_wait_assoc 6)
        t "wifi: connect $want retry assoc=$r"
    fi
    if [ "$r" = auth ]; then wifi_connect_finish "$hex" auth; return 0; fi
    if [ "$r" != completed ]; then
        # 最后一次安全恢复：干净的射频循环 + 重启 supplicant（不重载模块）
        t "wifi: connect $want: assoc still $r, clean radio cycle then last try"
        type wifi_diag >/dev/null 2>&1 && wifi_diag "connect $want: radio cycle (assoc=$r)"
        if type wifi_full_recover >/dev/null 2>&1 && wifi_full_recover; then
            if [ -n "$psk" ]; then kobo_wifi_connect_new "$want" "$psk" || kobo_wifi_select "$want" || true
            else kobo_wifi_select "$want" || kobo_wifi_connect_new "$want" "" || true
            fi
            WIFI_LOG_MARK=$(wc -l 2>/dev/null < /var/log/messages || echo 0)
            r=$(kobo_wifi_wait_assoc 10)
            t "wifi: connect $want final assoc=$r"
        fi
    fi
    if [ "$r" = auth ]; then wifi_connect_finish "$hex" auth; return 0; fi
    if [ "$r" != completed ]; then
        type wifi_diag >/dev/null 2>&1 && wifi_diag "connect $want: final (assoc=$r)"
        wifi_connect_finish "$hex" timeout; return 0
    fi

    # 3) 关联上了：重新拿地址（切网后旧租约必须释放，这一步以前完全没做）
    dh=$(kobo_wifi_dhcp)
    if [ "$dh" != ok ] || [ -z "$(kobo_wifi_ip)" ]; then
        # 再来一次：有的路由器第一次 DHCP 不回应
        /sbin/dhcpcd -k "$dev" >/dev/null 2>&1 || true
        sleep 1
        dh=$(kobo_wifi_dhcp)
    fi
    if [ "$dh" != ok ] || [ -z "$(kobo_wifi_ip)" ]; then
        type wifi_diag >/dev/null 2>&1 && wifi_diag "connect $want: no DHCP address"
        wifi_connect_finish "$hex" noip; return 0
    fi
    if ! wifi_route_ok; then
        # 只等 DHCP 客户端把路由装好，不再整轮重来（重来会再动一次 dhcpcd，曾经卡住好几分钟）
        _i=0; while [ "$_i" -lt 6 ] && ! wifi_route_ok; do sleep 1; _i=$((_i + 1)); done
    fi
    if ! wifi_route_ok; then
        type wifi_diag >/dev/null 2>&1 && wifi_diag "connect $want: no default route"
        wifi_connect_finish "$hex" noip; return 0
    fi
    wifi_connect_finish "$hex" ""
    return 0
}

opt_run() {
    r=$X/ctl/optimize.result
    b=$(awk '/^MemAvailable:/{print int($2/1024)}' /proc/meminfo)
    sync
    echo 1 > /proc/sys/vm/drop_caches 2>/dev/null || true
    [ -w /proc/sys/vm/compact_memory ] && echo 1 > /proc/sys/vm/compact_memory 2>/dev/null || true
    a=$(awk '/^MemAvailable:/{print int($2/1024)}' /proc/meminfo)
    zo=; zc=
    if [ -r /sys/block/zram0/mm_stat ]; then
        set -- $(cat /sys/block/zram0/mm_stat)
        zo=$(( ${1:-0} / 1048576 )); zc=$(( ${2:-0} / 1048576 ))
    fi
    cp=0; [ -s "$W/compile.queue" ] && cp=$(wc -l < "$W/compile.queue" | tr -d ' ')
    ck=0
    if [ "$cp" -gt 0 ] && kobo_is_charging && type compile_kick >/dev/null 2>&1; then compile_kick; ck=1; fi
    { echo "before=$b"; echo "after=$a"; echo "zram_orig_mb=$zo"; echo "zram_compr_mb=$zc"
      echo "compile_pending=$cp"; echo "compile_kicked=$ck"; } > "$r.tmp" && chmod 644 "$r.tmp" 2>/dev/null && mv -f "$r.tmp" "$r"
    t "optimize: MemAvailable $b -> $a MB, zram ${zo:-?}/${zc:-?} MB"
}

cmd_listen() {
    mkdir -p "$X/ctl"
    cmdfifo=$X/ctl/cmd
    i=0
    while [ ! -p "$cmdfifo" ] && [ $i -lt 20 ]; do
        rm -f "$cmdfifo"; mkfifo "$cmdfifo" 2>/dev/null || true; i=$((i + 1))
        [ -p "$cmdfifo" ] || usleep 100000
    done
    [ -p "$cmdfifo" ] || { t "cmd: cannot create $cmdfifo"; return 1; }
    chmod 666 "$cmdfifo"
    exec 3<>"$cmdfifo"
    while :; do
        read -r c a <&3 || { usleep 300000; continue; }
        case "$c" in
            stop|restart|reboot|poweroff|exit) t "cmd: $c ${a:-}" ;;
        esac
        case "$c" in
        exit)    do_exit ;;
        stop)    do_stop ;;
        restart) do_restart ;;
        reboot)  do_reboot ;;
        poweroff) do_poweroff ;;
        sleep)   [ -p "$W/power.fifo" ] && ( echo sleep > "$W/power.fifo" ) & ;;
        diag)    ( diag_save; touch "$X/ctl/diag.done"; chmod 644 "$X/ctl/diag.done" 2>/dev/null ) & ;;
        clear)   epd_send FULL ;;
        sfrepaint) ( _r=$(adb_sh 'service call SurfaceFlinger 1004' 2>&1 | tr '\n' ' ' | tail -c 140); t "cmd: sfrepaint (SurfaceFlinger 1004) ${_r}" ) </dev/null >>"$LOG" 2>&1 & ;;
        # HostService 被 LMK 杀掉/冻结时 ctl/act.* 没人消费：手势兜底用系统键/直接启动面板。
        home)    ( adb_sh 'input keyevent KEYCODE_HOME' ) </dev/null >>"$LOG" 2>&1 & ;;
        back)    ( adb_sh 'input keyevent KEYCODE_BACK' ) </dev/null >>"$LOG" 2>&1 & ;;
        panel)   ( adb_sh 'am start -n com.veradroid.home/.PanelActivity' ) </dev/null >>"$LOG" 2>&1 & ;;
        screenshot)
            mkdir -p "$SYS/data/media/0/Screenshots"
            sf="$SYS/data/media/0/Screenshots/screen-$(date +%Y%m%d-%H%M%S).png"
            epd_send SHOT "$sf" && t "screenshot saved: $sf" ;;
        fg)      type appprof_fg >/dev/null 2>&1 && appprof_fg "$a"
                 type bgnice_tick >/dev/null 2>&1 && ( sleep 2; bgnice_tick ) </dev/null >>"$LOG" 2>&1 & ;;
        appset)  type appprof_set >/dev/null 2>&1 && appprof_set "$a" ;;
        appdisp)
            if [ "$a" = home ] && type appprof_fg >/dev/null 2>&1; then appprof_fg home; continue; fi
            apkg=${a%%|*}; aspec=${a#*|}
            rm -f "$SYS/settings.app"
            if [ "$apkg" != home ] && [ -n "$aspec" ] && [ "$aspec" != "$a" ]; then
                printf '%s\n' "$aspec" | tr ';' '\n' | grep -E '^KFB_(CONTRAST|DITHER|FLASH|INVERT|LIGHTF|DARKEN|MODE|SETTLE|HOLD|SMOOTH|PACE|CLEAN|REAGL_MIN|SCROLLDU|IMG|SCROLLDELAY|SCROLLSTYLE|GCN|NEWWIN|MONO|MAXDEFER|FLIPINPUT|ECLIPSE|DARKCRUSH|HEAVY_FLASH|IMG_DITHER|ANIM_MODE|ANIM_DIR|ANIM_STEPS|ANIM_MIN)=[0-9.]{1,6}$' > "$SYS/settings.app.tmp"
                [ -s "$SYS/settings.app.tmp" ] && mv -f "$SYS/settings.app.tmp" "$SYS/settings.app" || rm -f "$SYS/settings.app.tmp"
            fi
            settings_load 2>/dev/null || true
            settings_publish
            epd_send SET "$KFB_CONTRAST" "$KFB_DITHER" "$KFB_FLASH" "$KFB_INVERT" "$KFB_MODE" "$KFB_SETTLE" "${KFB_LIGHTF:-0}" "${KFB_DARKEN:-0}"
            epd_send HOLD "${KFB_HOLD:-70}"
            epd_send_scroll
            echo "$apkg" > "$W/appprof.pkg" ;;
        status)  status_write ;;
        apply)   settings_apply ;;
        rotate)
            case "$a" in 0|90|180|270)
                touch "$SYS/settings.conf"
                grep -v "^KFB_ROTATE=" "$SYS/settings.conf" > "$SYS/settings.conf.tmp" 2>/dev/null || true
                echo "KFB_ROTATE=$a" >> "$SYS/settings.conf.tmp"; mv -f "$SYS/settings.conf.tmp" "$SYS/settings.conf"
                settings_load; settings_publish; rotate_apply ;;
            esac ;;
        autorot)
            case "$a" in 0|90|180|270)
                touch "$SYS/settings.conf"
                grep -v "^KFB_ROTATE=" "$SYS/settings.conf" > "$SYS/settings.conf.tmp" 2>/dev/null || true
                echo "KFB_ROTATE=$a" >> "$SYS/settings.conf.tmp"; mv -f "$SYS/settings.conf.tmp" "$SYS/settings.conf"
                echo "$a" > "$W/rotate"
                epd_send ROT "$a"
                settings_load; settings_publish; gestures_write ;;
            esac ;;
        invert)
            cur=$(sed -n 's/^KFB_INVERT=//p' "$X/settings" 2>/dev/null); [ "$cur" = 1 ] && n=0 || n=1
            echo "KFB_INVERT=$n" > "$X/ctl/settings.new"; settings_apply ;;
        light)   numeric "$a" && kobo_light_set "$a" && status_write ;;
        warmth)  numeric "$a" && kobo_warmth_set "$a" && status_write ;;
        sleeptime)
            if numeric "$a"; then
                touch "$SYS/settings.conf"
                grep -v "^SLEEP_TIMEOUT=" "$SYS/settings.conf" > "$SYS/settings.conf.tmp" 2>/dev/null || true
                echo "SLEEP_TIMEOUT=$a" >> "$SYS/settings.conf.tmp"; mv -f "$SYS/settings.conf.tmp" "$SYS/settings.conf"
                SLEEP_TIMEOUT=$a; status_write
                [ -p "$W/power.fifo" ] && ( echo reload > "$W/power.fifo" ) &
            fi ;;
        fwd)     numeric "$a" && fwd_on "$a" ;;
        fwdoff)  fwd_off ;;
        appdirs)
            case "$a" in ''|*[!A-Za-z0-9._]*) ;; *)
                mkdir -p "$SYS/data/media/0/WeRead" "$SYS/data/media/0/Download" "$SYS/data/media/0/Android/data/$a" 2>/dev/null
                chmod 777 "$SYS/data/media/0" "$SYS/data/media/0/WeRead" "$SYS/data/media/0/Download" "$SYS/data/media/0/Android/data/$a" 2>/dev/null ;;
            esac ;;
        uninstallapp)
            case "$a" in ''|*[!A-Za-z0-9._]*) ;; *)
                rm -f "$X/ctl/uninst.$a" "$X/ctl/uninst.$a.tmp" 2>/dev/null || true
                ( type compile_hold >/dev/null 2>&1 && compile_hold
                  r=$(adb_sh "cmd package uninstall --user 0 $a" 2>&1 | tr '\n' ' ')
                  type compile_release >/dev/null 2>&1 && compile_release
                  printf '%s\n' "$r" > "$X/ctl/uninst.$a.tmp" && chmod 644 "$X/ctl/uninst.$a.tmp" 2>/dev/null
                  mv -f "$X/ctl/uninst.$a.tmp" "$X/ctl/uninst.$a" ) & ;;
            esac ;;
        install)
            case "$a" in
              /data/local/tmp/*|/data/media/0/.upload/*|/data/data/com.veradroid.home/files/upload/*) ipath=$a ;;
              ''|*[!A-Za-z0-9._]*) ipath= ;;
              *) ipath=/data/media/0/.upload/$a ;;
            esac
            case "$ipath" in *[!A-Za-z0-9._/-]*|*..*) ipath= ;; esac
            if [ -n "$ipath" ]; then
                iname=${ipath##*/}
                rm -f "$X/ctl/inst.$iname" "$X/ctl/inst.$iname.tmp" 2>/dev/null || true
                ( upload_dir_fix 2>/dev/null; chmod 777 "$SYS/data/local/tmp" 2>/dev/null
                  type compile_hold >/dev/null 2>&1 && compile_hold
                  sz=$(stat -c%s "$SYS$ipath" 2>/dev/null)
                  read -r ipid _ < /proc/self/stat; alive "$W/installing" || echo "$ipid" > "$W/installing"
                  r=$(adb_sh "cmd package install -r -d -g -S $sz < $ipath" 2>&1 | tr '\n' ' ')
                  [ "$(cat "$W/installing" 2>/dev/null)" = "$ipid" ] && rm -f "$W/installing"
                  adb_sh 'cmd package set-home-activity com.veradroid.home/.HomeActivity' >/dev/null 2>&1 || true
                  printf '%s\n' "$r" > "$X/ctl/inst.$iname.tmp" && chmod 644 "$X/ctl/inst.$iname.tmp" 2>/dev/null
                  mv -f "$X/ctl/inst.$iname.tmp" "$X/ctl/inst.$iname"
                  type compile_release >/dev/null 2>&1 && compile_release
                  case "$r" in *Success*) type compile_watch >/dev/null 2>&1 && compile_watch ;; esac ) &
            fi ;;
        saver)   type saver_cmd >/dev/null 2>&1 && saver_cmd "$a" ;;
        storage)
            type st_cmd >/dev/null 2>&1 && case "$a" in
                info) ( st_cmd info ) & ;;
                "resize "*) sa=${a#resize }; st_num "$sa" && ( st_cmd resize "$sa" ) & ;;
                "auto on"|"auto off") st_cmd auto "${a#auto }" ;;
            esac ;;
        wa)      type wa_request >/dev/null 2>&1 && wa_request "$a" ;;
        compile) type compile_cmd >/dev/null 2>&1 && compile_cmd "$a" ;;
        wrmaint) ( wrmaint_cmd "$a" ) </dev/null >>"$LOG" 2>&1 & ;;
        optimize) ( opt_run ) & ;;
        poke)    touch "$W/lastinput" "$X/lasttouch" 2>/dev/null || true; chmod 644 "$X/lasttouch" 2>/dev/null || true ;;
        wifi)
            case "$a" in
                0|1) (
                       if [ "$a" = 0 ]; then
                           touch "$SYS/wifi.off" 2>/dev/null
                           kobo_wifi_set 0
                           status_write
                           exit 0
                       fi
                       rm -f "$SYS/wifi.off" 2>/dev/null
                       status_write
                       # 只做接口 up + supplicant + DHCP，再做一次自动选网；
                       # 不做 WMT 射频循环：它在 Android 醒着时会把 netd 卡死。
                       kobo_wifi_set 1
                       if ! wifi_net_ok; then
                           type wifi_autoconnect >/dev/null 2>&1 && wifi_autoconnect
                       fi
                       hostnet_write 2>/dev/null || true
                       dns_apply 2>/dev/null || true
                       status_write ) </dev/null >>"$LOG" 2>&1 & ;;
                *)   status_write ;;
            esac ;;
        wifilist) ( wifi_list ) & ;;
        wifiscan) ( wifi_scan ) & ;;
        wifiopen) ( wifi_prepare_scan; wifi_scan; [ -z "$(kobo_wifi_ip)" ] && wifi_autoconnect ) </dev/null >>"$LOG" 2>&1 & ;;
        wififorget) ( wifi_forget "$a" ) </dev/null >>"$LOG" 2>&1 & ;;
        wificonnect) ( wifi_connect "$a" ) & ;;
        dns)
            case "$a" in
                auto|aliyun|tencent|google)
                    touch "$SYS/settings.conf"
                    grep -v "^DNS_MODE=" "$SYS/settings.conf" > "$SYS/settings.conf.tmp" 2>/dev/null || true
                    echo "DNS_MODE=$a" >> "$SYS/settings.conf.tmp"; mv -f "$SYS/settings.conf.tmp" "$SYS/settings.conf"
                    settings_load; settings_publish; dns_apply ;;
            esac ;;
        esac
    done
}

wrmaint_status() {
    _ma=$(awk '/^MemAvailable:/{printf "%.1f MB", $2/1024}' /proc/meminfo 2>/dev/null)
    _zr=$(awk '{printf "%.1f MB", $1/1024/1024}' /sys/block/zram0/compr_data_size 2>/dev/null)
    _cf=$(awk '{printf "%d MHz", $1/1000}' /sys/devices/system/cpu/cpu0/cpufreq/scaling_max_freq 2>/dev/null)
    _odex=$(ls -lh "$SYS"/data/app/com.tencent.weread.eink-*/oat/arm/base.odex 2>/dev/null | awk 'NR==1{print $5}')
    _wr="$SYS/data/data/com.tencent.weread.eink"
    _wal_b=0
    for _wf in "$_wr"/databases/*-wal "$_wr"/databases/*/*-wal; do
        [ -f "$_wf" ] || continue
        _sz=$(wc -c < "$_wf" 2>/dev/null || echo 0)
        _wal_b=$((_wal_b + _sz))
    done
    _wal_kb=$((_wal_b / 1024))
    _log_mb=$(du -sm "$_wr/files/log" 2>/dev/null | awk '{print $1}')
    _zip_mb=$(du -sm "$_wr/cache/downloader" 2>/dev/null | awk '{print $1}')
    _lps=$(cat /proc/net/rtl8723ds/wlan0/lps_info 2>/dev/null | awk '/lps_mode/{print $NF; exit}')
    {
        echo "可用内存：${_ma:-?}（ZRAM 已压缩：${_zr:-0 MB}）"
        echo "当前 CPU 上限：${_cf:-?}（静止限频：${IDLE_CAP_MS:-10000}ms / $(( ${IDLE_CAP_KHZ:-792000} / 1000 ))MHz）"
        echo "微信读书热点包 (base.odex)：${_odex:-未编译}"
        echo "数据库 WAL：${_wal_kb} KB　|　日志：${_log_mb:-0} MB　|　下载包残留：${_zip_mb:-0} MB"
        echo "笔锋加黑档位：${KFB_FONT_GAMMA:-2}　|　插图智能抖动：${KFB_IMG_DITHER:-1}"
        echo "无操作自动息灯：${FL_TIMEOUT:-0} 秒　|　Wi-Fi LPS：${_lps:-auto}"
    } > "$X/wrmaint.txt.tmp" && mv -f "$X/wrmaint.txt.tmp" "$X/wrmaint.txt"
}

wrmaint_cmd() {
    case "$1" in
        wal)
            echo "正在清理微信读书日志/安装残包并压缩 SQLite WAL..." > "$X/wrmaint.txt"
            _wr="$SYS/data/data/com.tencent.weread.eink"
            rm -rf "$_wr/files/log"/* \
                   "$_wr/files/logs"/* \
                   "$_wr/files/BusReport"/* \
                   "$_wr/files"/wr.log.* \
                   "$_wr/cache/downloader"/*.zip 2>/dev/null || true
            _lua=/mnt/onboard/.adds/koreader/luajit
            _sql=
            for _cand in /mnt/onboard/.adds/koreader/libs/libsqlite3.so.0 /mnt/onboard/.adds/koreader/libs/libsqlite3.so /usr/lib/libsqlite3.so.0; do
                [ -f "$_cand" ] && { _sql=$_cand; break; }
            done
            if [ -x "$_lua" ] && [ -n "$_sql" ]; then
                for _f in "$_wr"/databases/WRAccount "$_wr"/databases/*/WRBook "$_wr"/databases/*/WRReader "$_wr"/databases/WRBook "$_wr"/databases/WRReader; do
                    [ -f "$_f" ] || continue
                    WR_DB="$_f" "$_lua" -e '
                        local ffi = require("ffi")
                        ffi.cdef[[int sqlite3_open(const char*, void**); int sqlite3_exec(void*, const char*, void*, void*, char**); int sqlite3_close(void*);]]
                        local sq = ffi.load("'"$_sql"'")
                        local p = ffi.new("void*[1]")
                        if sq.sqlite3_open(os.getenv("WR_DB"), p) == 0 then
                            sq.sqlite3_exec(p[0], "PRAGMA busy_timeout=1500; PRAGMA wal_checkpoint(TRUNCATE); PRAGMA optimize;", nil, nil, nil)
                            sq.sqlite3_close(p[0])
                        end
                    ' 2>/dev/null || true
                done
            fi
            wrmaint_status
            echo "✔ 日志/残包清理与数据库 WAL 压缩已完成" >> "$X/wrmaint.txt"
            [ -p "$X/epd.fifo" ] && echo "BADGE 1200 t clear DONE|微信读书维护完成" > "$X/epd.fifo" 2>/dev/null || true
            ;;
        profile)
            echo "正在采集热点并刷新微信读书 speed-profile 编译（后台执行约 1–2 分钟）..." > "$X/wrmaint.txt"
            if [ -f "$VD/boot/weread-speed-profile.sh" ]; then
                sh "$VD/boot/weread-speed-profile.sh" >>"$LOG" 2>&1 || true
            elif [ -f "$VD/tools/weread-speed-profile.sh" ]; then
                sh "$VD/tools/weread-speed-profile.sh" >>"$LOG" 2>&1 || true
            elif type weread_profile_refresh >/dev/null 2>&1; then
                weread_profile_refresh >>"$LOG" 2>&1 || true
            fi
            wrmaint_status
            echo "✔ 微信读书热点加速编译已刷新" >> "$X/wrmaint.txt"
            [ -p "$X/epd.fifo" ] && echo "BADGE 1200 t clear DONE|热点编译刷新完成" > "$X/epd.fifo" 2>/dev/null || true
            ;;
        *)
            wrmaint_status
            ;;
    esac
}
