# SPDX-License-Identifier: GPL-3.0-or-later
# Settings management for VeraDroid on Kobo.

settings_defaults() {
    RETURN_MODE=off
    ZRAM_MB=256
    SLIM=1
    LOWMEM=auto
    KINDLE_UI=keep
    SYSTEM_APP=home
    ANDROID_DNS="223.5.5.5 223.6.6.6"
    KFB_CONTRAST=1.3
    KFB_DITHER=0
    KFB_FLASH=6
    KFB_INVERT=0
    KFB_LIGHTF=0
    KFB_DARKEN=0
    KFB_SETTLE=50
    KFB_MODE=0
    KFB_HOLD=70
    KFB_ANIM_MODE=1
    KFB_ANIM_DIR=2
    KFB_ANIM_STEPS=8
    KFB_ANIM_MIN=45
    KFB_ROTATE=0
    KFB_AUTO_ROTATE=0
    PAGE_KEYS_SWAP=0
    G_TL=none; G_TR=none; G_BL=kindle; G_BR=none
    BOOST_MS=150
    BOOST_KHZ=0
    KFB_SCROLLDELAY=500
    KFB_SCROLLSTYLE=1
    KFB_SCROLLWFM=a2
    KFB_COLORBOOST=0; KFB_COLORBOOST_HOME=0
    FAST_DRAG=1
    KFB_EPD_NICE=-8
    BG_NICE=10
    INPUT_RT=5
    KFB_GESTURES=1
    KFB_EDGE_BACK=1
    G_EDGE_BACK=1
    G_EDGE_HOME=1
    G_EDGE_PANEL=1
    G_EDGE_LIGHT=1
    G_EDGE_LIGHT_SWAP=0
    G_TWO_TAP=1
    G_TWO_LONG=0
    G_TWO_BACK=1
    G_TWO_SLIDE=1
    G_EDGE_SENS=1
    G_EDGE_THIRDS=1
    G_BACK_REVEAL=1; G_BACK_REVEAL_MS=4000
    G_EB_L=appopt; G_EB_M=home; G_EB_R=back
    G_EB_HOLD=switch; G_EB_HOLD_MS=500
    UPDATE_BACKUP=off
    DNS_MODE=auto
    G_WINDOW=60
    G_TWO_TAP_ACT=clear
    G_TWO_LONG_ACT=invert
    SAVER_EXIT_H=0
    SLEEP_TIMEOUT=600
    STORAGE_AUTO=1
    KFB_HWC=1
    KFB_HZ=20
    KFB_DIM=off
    KFB_IMG=0
    KFB_SMOOTH=0
    KFB_PACE=1
    KFB_CLEAN=0
    KFB_REAGL_MIN=35
    KFB_SCROLLDU=0
    KFB_GCN=0
    KFB_NEWWIN=0
    KFB_ECLIPSE=1
    KFB_DARKCRUSH=36
    KFB_HEAVY_FLASH=1
    KFB_IMG_DITHER=1
    KFB_SKIA_OPT=1
    KFB_FONT_GAMMA=2
    IDLE_CAP_MS=10000
    IDLE_CAP_KHZ=792000
    FL_TIMEOUT=0
    KEY_NEXT_LONG=clear
    KEY_PREV_LONG=back
    KEY_LONG_MS=500
    USB_ASK=0
    WIFI_PS=auto
    APP_COMPILE=auto
    COMPILE_RUNNING=auto
    TIME_12_24=auto
    GESTURE_HINT=all
    SYSTEM_FONT=
    # Hardware-profile defaults (overridden by models/<MODEL_ID>.conf)
    MODEL_ID=libra2
    MODEL_NAME="Kobo"
    MODEL_CODE=N418
    PKG_NAME=Veradroid-Libra2
    PRODUCT_ID=veradroid-kobo-libra2
    KERNEL_SERIES=4.1
    BINDER_DEVNAME=binder
    BINDER_KO=binder_linux.ko
    MADVISE_KO=kobo_madvise.ko
    BUILTIN_ASHMEM=0
    BUILTIN_ZRAM=0
    BUILTIN_FUSE=0
    FORCE_KOBO_SDCARD=0
    FB_MTK=0
    FB_COLOR=0
    FB_DEPTH_LOCK=0
    TOUCH_FLIP_X=0
    TOUCH_FLIP_Y=0
    TOUCH_EDGE_TOP_PX=0
    POWER_KEY_DEV=
    WIFI_IF=wlan0
    WIFI_MODULES=
    WIFI_PS_SUPPORTED=1
    WIFI_PS_DEFAULT=auto
    BATTERY_NODES="mc13892_bat battery"
    CHARGER_NODES="acpwr usbpwr"
    FL_COLD=mxc_msp430.0
    FL_WARM=lm3630a_led
    FL_MAX=100
    SUSPEND_VEE_WAIT=1
    SUSPEND_STATES="mem"
    SUSPEND_TRUST_WAKE=0
    SUSPEND_IRQ_NAMES="Power Hall PageUp PageDown"
    SLEEP_WIFI_OFF=1
    RTC_WAKEUP_PATHS=
    IO_SCHEDULER=deadline
    CPUFREQ_HISPEED_LOAD=75
    CPUFREQ_TARGET_LOADS=
    CPUFREQ_IO_IS_BUSY=1
    CPUFREQ_MIN_SAMPLE_MS=20000
    CPUFREQ_ABOVE_HISPEED_MS=20000
    ANDROID_LOW_RAM=true
    ZRAM_MAX_MB=256
}

lowmem_ram() { _mt=$(awk '/^MemTotal:/{print $2}' /proc/meminfo); [ -n "$_mt" ] && [ "$_mt" -lt 700000 ]; }
lowmem() {
    case "${LOWMEM:-auto}" in on|1) return 0 ;; off|0) return 1 ;; esac
    lowmem_ram
}
kindle_ui_mode() { echo keep; }
model_sub() { kobo_model; }

smooth_apply() {
    case "$KFB_SMOOTH" in
        1) KFB_PACE=1; KFB_HOLD=0;  KFB_CLEAN=500; KFB_REAGL_MIN=85; KFB_MODE=0 ;;                 # 流畅优先：马上快刷（DU），跟着面板走，停下来再补一遍灰度
        2) KFB_PACE=1; KFB_HOLD=70; KFB_CLEAN=0;   KFB_REAGL_MIN=35; KFB_MODE=0 ;;                 # 均衡：按钮高亮和整页合成一次刷新；变化超过 35% 直接用 REAGL
        3) KFB_PACE=1; KFB_HOLD=70; KFB_CLEAN=0;   KFB_REAGL_MIN=35; KFB_MODE=3; KFB_SETTLE=120 ;; # 画质优先：驱动自动选波形（整页 REAGL / 灰度 GC16），防碰撞合并中间帧
        *) KFB_SMOOTH=0 ;;
    esac
}

settings_load() {
    settings_defaults
    MODEL_SUB=$(model_sub)
    case "$MODEL_SUB" in libracolour|libra2) ;; *) MODEL_SUB=libra2 ;; esac
    MODEL_ID=$MODEL_SUB
    # Older releases only shipped libra2.conf; fall back so a partially
    # upgraded install never boots with empty hardware settings.
    if [ -f "$VD/models/$MODEL_SUB.conf" ]; then
        . "$VD/models/$MODEL_SUB.conf"
    elif [ -f "$VD/models/libra2.conf" ]; then
        t "settings: no $MODEL_SUB.conf in $VD/models, falling back to libra2 (wrong package for this device?)"
        . "$VD/models/libra2.conf"
        MODEL_ID=libra2
    else
        t "settings: no model profile found in $VD/models (expected $MODEL_SUB.conf)"
    fi
    MODEL_SUB=$MODEL_ID
    MODEL_NAME=${MODEL_NAME:-$(kobo_model_name)}
    MODEL_CODE=${MODEL_CODE:-$(kobo_model_code)}
    PKG_NAME=${PKG_NAME:-Veradroid-${MODEL_ID}}
    kobo_light_init
    [ -f "$SYS/settings.conf" ] && . "$SYS/settings.conf"
    # Libra Colour: keep the CPU boosted through the ~200 ms color animation
    # and do not clamp the idle ceiling below 1.5 GHz.
    if [ "$MODEL_ID" = libracolour ]; then
        case "$BOOST_MS" in ''|*[!0-9]*) BOOST_MS=400 ;; *) [ "$BOOST_MS" -lt 400 ] && BOOST_MS=400 ;; esac
        G_BACK_REVEAL=0      # 底边上滑直接执行，不再先弹“返回”按钮（旧 settings.conf 也盖掉）
        case "$IDLE_CAP_KHZ" in ''|*[!0-9]*) IDLE_CAP_KHZ=1500000 ;; *) [ "$IDLE_CAP_KHZ" -lt 1500000 ] && IDLE_CAP_KHZ=1500000 ;; esac
    fi
    [ -f "$VD/settings.test" ] && . "$VD/settings.test"
    # 底边上滑：第一下直接返回，不要中间的“返回”按钮（任何机型 / 旧 settings.conf 都不能改回来）
    G_BACK_REVEAL=0
    G_BACK_REVEAL_MS=4000
    for k in KFB_CONTRAST KFB_DITHER KFB_FLASH KFB_INVERT KFB_LIGHTF KFB_DARKEN KFB_MODE KFB_SETTLE KFB_HOLD KFB_SMOOTH KFB_PACE KFB_CLEAN KFB_REAGL_MIN KFB_SCROLLDU KFB_IMG KFB_ANIM_MODE KFB_ANIM_DIR KFB_ANIM_STEPS KFB_ANIM_MIN KFB_GCN KFB_NEWWIN KFB_ECLIPSE KFB_DARKCRUSH KFB_HEAVY_FLASH KFB_IMG_DITHER; do
        eval "GLOB_$k=\$$k"
    done
    smooth_apply
    if [ -f "$SYS/settings.app" ]; then
        _glob_sm=$KFB_SMOOTH
        . "$SYS/settings.app"
        # Only re-apply smooth preset if the per-app profile explicitly overrode KFB_SMOOTH
        if grep -q '^KFB_SMOOTH=' "$SYS/settings.app" 2>/dev/null && [ "$KFB_SMOOTH" != "$_glob_sm" ]; then
            smooth_apply
            . "$SYS/settings.app"
        fi
    fi
    # Always exit cleanly so /mnt/onboard can unmount for USB mass storage.
    RETURN_MODE=off
}

settings_publish() {
    { for k in KFB_CONTRAST KFB_DITHER KFB_FLASH KFB_INVERT KFB_LIGHTF KFB_DARKEN KFB_MODE KFB_SETTLE KFB_HOLD KFB_ANIM_MODE KFB_ANIM_DIR KFB_ANIM_STEPS KFB_ANIM_MIN KFB_IMG KFB_SMOOTH KFB_REAGL_MIN KFB_SCROLLDU KFB_GCN KFB_NEWWIN KFB_ECLIPSE KFB_DARKCRUSH KFB_HEAVY_FLASH KFB_IMG_DITHER KFB_SKIA_OPT KFB_FONT_GAMMA IDLE_CAP_MS IDLE_CAP_KHZ FL_TIMEOUT KFB_GESTURES KFB_ROTATE KFB_AUTO_ROTATE PAGE_KEYS_SWAP KEY_NEXT_LONG KEY_PREV_LONG KEY_LONG_MS RETURN_MODE LOWMEM KINDLE_UI DNS_MODE G_TL G_TR G_BL G_BR G_EDGE_BACK G_EDGE_PANEL G_EDGE_LIGHT G_EDGE_LIGHT_SWAP G_EDGE_THIRDS G_EB_L G_EB_M G_EB_R G_EB_HOLD G_EB_HOLD_MS G_BACK_REVEAL G_BACK_REVEAL_MS G_TWO_TAP G_TWO_LONG G_TWO_BACK G_TWO_SLIDE G_EDGE_SENS G_TWO_TAP_ACT G_TWO_LONG_ACT STORAGE_AUTO USB_ASK WIFI_PS APP_COMPILE TIME_12_24 GESTURE_HINT BOOST_MS BOOST_KHZ KFB_SCROLLDELAY KFB_SCROLLSTYLE KFB_SCROLLWFM FAST_DRAG; do
          eval "echo $k=\${GLOB_$k:-\$$k}"
      done; } > "$X/settings.tmp" \
        && printf 'SYSTEM_FONT=%s\nSYSTEM_FONT_LIVE=%s\n' "$SYSTEM_FONT" "$(cat "$W/sysfont/android" 2>/dev/null)" >> "$X/settings.tmp" \
        && mv -f "$X/settings.tmp" "$X/settings"
    return 0
}

# 1.0.0 的「使用手」选项曾把 PAGE_KEYS_SWAP 写成 0；Libra Colour 的机型默认是 1
#（gpio-keys 193=上键=上一页，194=下键=下一页）。这里一次性修回，之后尊重用户自己的设置。
settings_fix_keyswap_default() {
    [ "$MODEL_ID" = libracolour ] || return 0
    [ -f "$SYS/keyswap-default-fix.done" ] && return 0
    if grep -qx 'PAGE_KEYS_SWAP=0' "$SYS/settings.conf" 2>/dev/null \
       && grep -Eqx 'KFB_ROTATE=(0|180)' "$SYS/settings.conf" 2>/dev/null; then
        t "settings: restoring PAGE_KEYS_SWAP=1 (hand preset wrote 0 by mistake)"
        grep -v '^PAGE_KEYS_SWAP=' "$SYS/settings.conf" > "$SYS/settings.conf.tmp" 2>/dev/null || true
        echo 'PAGE_KEYS_SWAP=1' >> "$SYS/settings.conf.tmp"
        mv -f "$SYS/settings.conf.tmp" "$SYS/settings.conf"
        settings_load
    fi
    touch "$SYS/keyswap-default-fix.done" 2>/dev/null || true
}

settings_apply() {
    sfile=$W/settings.apply.$$.$(cut -d' ' -f1 /proc/uptime | tr -d .)
    mv -f "$X/ctl/settings.new" "$sfile" 2>/dev/null || return 0
    touch "$SYS/settings.conf"
    dns_changed=0
    tf_changed=0
    st_changed=0
    while IFS='=' read -r k v; do
        case "$k" in
            KFB_CONTRAST|KFB_DITHER|KFB_FLASH|KFB_INVERT|KFB_LIGHTF|KFB_DARKEN|KFB_MODE|KFB_SETTLE|KFB_HOLD|KFB_ANIM_MODE|KFB_ANIM_DIR|KFB_ANIM_STEPS|KFB_ANIM_MIN|KFB_IMG|KFB_SMOOTH|KFB_REAGL_MIN|KFB_SCROLLDU|KFB_GCN|KFB_NEWWIN|KFB_ECLIPSE|KFB_DARKCRUSH|KFB_HEAVY_FLASH|KFB_IMG_DITHER|KFB_SKIA_OPT|KFB_FONT_GAMMA|IDLE_CAP_MS|IDLE_CAP_KHZ|FL_TIMEOUT|KFB_GESTURES|KFB_ROTATE|KFB_AUTO_ROTATE|PAGE_KEYS_SWAP|KEY_NEXT_LONG|KEY_PREV_LONG|KEY_LONG_MS|RETURN_MODE|LOWMEM|DNS_MODE|G_TL|G_TR|G_BL|G_BR|G_EDGE_BACK|G_EDGE_PANEL|G_EDGE_LIGHT|G_EDGE_LIGHT_SWAP|G_EDGE_THIRDS|G_EB_L|G_EB_M|G_EB_R|G_EB_HOLD|G_EB_HOLD_MS|G_BACK_REVEAL|G_BACK_REVEAL_MS|G_TWO_TAP|G_TWO_LONG|G_TWO_BACK|G_TWO_SLIDE|G_EDGE_SENS|G_TWO_TAP_ACT|G_TWO_LONG_ACT|STORAGE_AUTO|USB_ASK|WIFI_PS|APP_COMPILE|TIME_12_24|GESTURE_HINT|BOOST_MS|BOOST_KHZ|KFB_SCROLLDELAY|KFB_SCROLLSTYLE|KFB_SCROLLWFM|FAST_DRAG|SLEEP_TIMEOUT)
                case "$v" in ''|*[!0-9A-Za-z._,+-]*) continue ;; esac
                grep -v "^$k=" "$SYS/settings.conf" > "$sfile.conf" 2>/dev/null || true
                [ "$v" = default ] || echo "$k=$v" >> "$sfile.conf"
                mv -f "$sfile.conf" "$SYS/settings.conf"
                [ "$k" = DNS_MODE ] && dns_changed=1
                [ "$k" = TIME_12_24 ] && tf_changed=1
                [ "$k" = SLEEP_TIMEOUT ] && st_changed=1 ;;
            SYSTEM_FONT)
                case "$v" in
                    ''|default|none) v= ;;
                    *[\'\"\$\`\\]*) v=bad ;;
                    *) sysfont_host "$v" >/dev/null 2>&1 || v=bad ;;
                esac
                if [ "$v" != bad ]; then
                    grep -v '^SYSTEM_FONT=' "$SYS/settings.conf" > "$sfile.conf" 2>/dev/null || true
                    [ -n "$v" ] && printf "SYSTEM_FONT='%s'\n" "$v" >> "$sfile.conf"
                    mv -f "$sfile.conf" "$SYS/settings.conf"
                fi ;;
        esac
    done < "$sfile"
    rm -f "$sfile" "$sfile.conf"
    settings_load
    settings_publish
    epd_send ANIM "$KFB_ANIM_MODE" "$KFB_ANIM_DIR" "$KFB_ANIM_STEPS" "$KFB_ANIM_MIN"
    epd_send SET "$KFB_CONTRAST" "$KFB_DITHER" "$KFB_FLASH" "$KFB_INVERT" "$KFB_MODE" "$KFB_SETTLE" "${KFB_LIGHTF:-0}" "${KFB_DARKEN:-0}"
    epd_send HOLD "${KFB_HOLD:-70}"
    [ -n "${KFB_REAGL_MIN:-}" ] && epd_send REAGL "$KFB_REAGL_MIN"
    epd_send_scroll
    if [ "$KFB_GESTURES" = 0 ]; then touch "$W/nogestures"; else rm -f "$W/nogestures"; fi
    skia_opt_sync
    gestures_write
    [ "$dns_changed" = 1 ] && ( dns_apply ) </dev/null >>"$LOG" 2>&1 &
    [ "$tf_changed" = 1 ] && type time_format_apply >/dev/null 2>&1 && ( time_format_apply ) </dev/null >>"$LOG" 2>&1 &
    rotate_apply
    status_write
    [ "$st_changed" = 1 ] && [ -p "$W/power.fifo" ] && ( echo reload > "$W/power.fifo" ) &
}

epd_send_smooth() {
    epd_send PACE "${KFB_PACE:-0}"
    epd_send CLEAN "${KFB_CLEAN:-0}"
    epd_send REAGL "${KFB_REAGL_MIN:-35}"
    epd_send SCROLLDU "${KFB_SCROLLDU:-0}"
    epd_send IMG "${KFB_IMG:-0}"
    epd_send SCROLLDELAY "${KFB_SCROLLDELAY:-500}"
    epd_send SCROLLSTYLE "${KFB_SCROLLSTYLE:-1}"
    epd_send SCROLLWFM "${KFB_SCROLLWFM:-a2}"
    epd_send GCN "${KFB_GCN:-0}"
    epd_send MONO "${KFB_MONO:-0}"
    epd_send MAXDEFER "${KFB_MAXDEFER:-1200}"
    epd_send FLIPINPUT "${KFB_FLIPINPUT:-1000}"
    epd_send ECLIPSE "${KFB_ECLIPSE:-1}"
    epd_send DARKCRUSH "${KFB_DARKCRUSH:-36}"
    epd_send HEAVYFLASH "${KFB_HEAVY_FLASH:-1}"
    epd_send IMGDITHER "${KFB_IMG_DITHER:-1}"
}

epd_send_scroll() { epd_send_smooth; }

skia_opt_sync() {
    mkdir -p "$SYS/data/local/tmp" 2>/dev/null || true
    chmod 755 "$SYS/data/local/tmp" 2>/dev/null || true
    if [ "${KFB_SKIA_OPT:-1}" = 0 ]; then
        rm -f "$SYS/data/local/tmp/kobo-skia-all" 2>/dev/null || true
    else
        echo 1 > "$SYS/data/local/tmp/kobo-skia-all" 2>/dev/null || true
        chmod 644 "$SYS/data/local/tmp/kobo-skia-all" 2>/dev/null || true
    fi
    fg_val="${KFB_FONT_GAMMA:-2}"
    case "$fg_val" in 0|1|2|3) ;; *) fg_val=2 ;; esac
    echo "$fg_val" > "$SYS/data/local/tmp/kobo-font-gamma" 2>/dev/null || true
    chmod 644 "$SYS/data/local/tmp/kobo-font-gamma" 2>/dev/null || true
}

gestures_write() {
    gc=
    for c in tl:G_TL tr:G_TR bl:G_BL br:G_BR; do
        eval "a=\$${c#*:}"
        case "$a" in ''|none) ;; *) gc="${gc:+$gc,}${c%%:*}" ;; esac
    done
    {
        for k in G_EDGE_BACK G_EDGE_HOME G_EDGE_PANEL G_EDGE_LIGHT G_EDGE_LIGHT_SWAP G_EDGE_THIRDS G_EB_L G_EB_M G_EB_R G_EB_HOLD G_EB_HOLD_MS G_BACK_REVEAL G_BACK_REVEAL_MS G_TWO_TAP G_TWO_LONG G_TWO_BACK G_TWO_SLIDE G_EDGE_SENS BOOST_MS BOOST_KHZ FAST_DRAG; do
            eval "echo $k=\$$k"
        done
        echo "G_CORNERS=${gc:-none}"
        echo "AUTO_ROTATE=${KFB_AUTO_ROTATE:-0}"
        echo "KEY_SWAP=${PAGE_KEYS_SWAP:-0}"
        echo "KEY_NEXT_LONG=${KEY_NEXT_LONG:-clear}"
        echo "KEY_PREV_LONG=${KEY_PREV_LONG:-back}"
        echo "KEY_LONG_MS=${KEY_LONG_MS:-500}"
        echo "IDLE_CAP_MS=${IDLE_CAP_MS:-10000}"
        echo "IDLE_CAP_KHZ=${IDLE_CAP_KHZ:-792000}"
        echo "FL_TIMEOUT=${FL_TIMEOUT:-0}"
        echo "ROTATE=$(rot_deg)"
    } > "$W/gestures.tmp" && mv -f "$W/gestures.tmp" "$W/gestures"
    # 留一份在 logs/ 里：插 USB 就能确认底边上滑到底是“直接返回”还是“先弹按钮”
    mkdir -p "$VD/logs" 2>/dev/null || true
    cp -f "$W/gestures" "$VD/logs/gestures.txt" 2>/dev/null || true
    # 通知 veradroid-input 立即重载 gconf（例如刚开启自动旋转但尚未再次触摸屏幕）
    _ipid=$(cat "$W/input.pid" 2>/dev/null)
    [ -p "$W/inject" ] && [ -n "$_ipid" ] && kill -0 "$_ipid" 2>/dev/null && echo reload 1<>"$W/inject" 2>/dev/null || true
}

# Android 当前默认网络的 netId（dumpsys 里 NetworkAgentInfo 的 network{NNN}）。
# 以前硬编码 100；Wi-Fi 重连后网络 id 可能变了，DNS 就下发到了不存在的网络上。
android_netid() {
    # dumpsys 不便宜：结果缓存 2 分钟，避免每次 dns_apply 都跑一遍
    _c="$W/android.netid"
    _now=$(date +%s)
    _mt=$(stat -c %Y "$_c" 2>/dev/null || echo 0)
    if [ -f "$_c" ] && [ $((_now - _mt)) -lt 120 ]; then cat "$_c"; return 0; fi
    _id=
    type adb_sh >/dev/null 2>&1 && _id=$(adb_sh 'dumpsys connectivity' 2>/dev/null         | sed -n 's/.*network{\([0-9][0-9]*\)}.*/\1/p' | head -1)
    case "$_id" in ''|*[!0-9]*) _id= ;; esac
    [ -n "$_id" ] && { echo "$_id" > "$_c" 2>/dev/null || true; echo "$_id"; }
}

dns_apply() {
    _ip=$(kobo_wifi_ip 2>/dev/null)
    _gw=$(ip route 2>/dev/null | awk '$1 == "default" { for (i = 1; i < NF; i++) if ($i == "via") { print $(i + 1); exit } }')
    case "$DNS_MODE" in
        aliyun)  ANDROID_DNS="223.5.5.5 223.6.6.6"; d1=223.5.5.5; d2=223.6.6.6 ;;
        tencent) ANDROID_DNS="119.29.29.29 182.254.116.116"; d1=119.29.29.29; d2=182.254.116.116 ;;
        google)  ANDROID_DNS="8.8.8.8 8.8.4.4"; d1=8.8.8.8; d2=8.8.4.4 ;;
        *)
            # auto：优先用 DHCP / 路由器给的 DNS。公司、校园网经常屏蔽 223.5.5.5 这类外部 DNS，
            # 硬写它就会出现“已连接、IP 能通，但网页/应用全都解析不了 = 没有网”。外部 DNS 只做兜底。
            _res=$(readlink -f /etc/resolv.conf 2>/dev/null || echo /etc/resolv.conf)
            _pfx=
            case "$_ip" in *.*.*.*) _pfx=${_ip%.*}. ;; esac
            _ddns=$(awk '/^nameserver/{print $2}' "$_res" /var/run/dhcpcd/resolv.conf /var/lib/dhcpcd/resolv.conf 2>/dev/null \
                    | grep -E '^[0-9]{1,3}(\.[0-9]{1,3}){3}$' \
                    | awk -v gw="$_gw" -v pfx="$_pfx" '
                        function priv(d) { return d ~ /^10\./ || d ~ /^192\.168\./ || d ~ /^172\.(1[6-9]|2[0-9]|3[01])\./ }
                        function onlink(d) { return (gw != "" && d == gw) || (pfx != "" && index(d, pfx) == 1) }
                        { if (priv($0) && !onlink($0)) next; if (!seen[$0]++) print }
                      ' | head -4 | tr '\n' ' ')
            # 过滤后为空（例如 resolv.conf 里只有旧网络的私网 DNS）就用外部 DNS，
            # 不能把过滤掉的旧 DNS 再捡回来，否则还是会“连接成功但域名解析不了”。
            if [ -n "$_ddns" ]; then ANDROID_DNS="$_ddns 223.5.5.5"; else ANDROID_DNS="223.5.5.5 223.6.6.6"; fi
            t "dns: auto -> $ANDROID_DNS (ip=${_ip:-?} gw=${_gw:-?})"
            set -- $ANDROID_DNS; d1=$1; d2=${2:-$1} ;;
    esac
    hostnet_write 2>/dev/null || true
    # 没有地址 / 默认路由时不要碰 netd：Android 还没有可用的默认网络，
    # 这时反复 setnetdns / flushdefaultif 会把 netd 的 binder 线程卡在 100% CPU，
    # 整个系统（微信读书、多看）跟着 ANR。等 WiFi 真正拿到租约后再下发。
    if [ -z "$_ip" ] || [ -z "$_gw" ]; then
        t "dns: no default network yet (ip=${_ip:-?} gw=${_gw:-?}), skip netd"
        return 0
    fi
    # auto：DNS 由 DHCP / ConnectivityService / VdHostNet 下发，不再额外跑 ndc resolver。
    if [ "$DNS_MODE" = auto ]; then
        t "dns: auto: resolver left to DHCP/Android"
        return 0
    fi
    pid=$(cat "$W/pid" 2>/dev/null)
    if [ -n "$pid" ] && kill -0 "$pid" 2>/dev/null && type vd_in >/dev/null 2>&1; then
        P=$pid
        _nid=$(android_netid)
        case "$_nid" in ''|*[!0-9]*) _nid= ;; esac
        # 只写真实存在的默认网络。以前固定再写一遍 100：Wi-Fi 重连后网络 id
        # 早就不是 100，往一个不存在的网络写 DNS 没有意义，反而会让 netd 变慢/卡住。
        if [ -n "$_nid" ]; then
            _ids=$_nid
        elif [ "$DNS_MODE" != auto ]; then
            _ids=100      # 旧版本默认网络 id；只有手动指定 DNS 时才兜底
        else
            _ids=
            t "dns: auto: no netid yet, keep DHCP DNS"
        fi
        for _id in $_ids; do
            # ndc 走 chroot 进 Android：容器忙时可能卡很久，限 4 秒，别把连接收尾一起拖住
            if type vd_timeout >/dev/null 2>&1; then
                vd_timeout 4 $(vd_in) /system/bin/sh -c "export ANDROID_DATA=/data ANDROID_ROOT=/system PATH=/system/bin; ndc resolver setnetdns $_id '' $d1 $d2" >/dev/null 2>&1 || true
            else
                $(vd_in) /system/bin/sh -c "export ANDROID_DATA=/data ANDROID_ROOT=/system PATH=/system/bin; ndc resolver setnetdns $_id '' $d1 $d2" >/dev/null 2>&1 || true
            fi
        done
        # 不再 flushdefaultif：没有默认网络时它会让 netd 的 resolver 循环。
    fi
}
