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
    UI_LANG=en          # UI language for host messages: en (default) or zh; set from VeraHome Settings → Language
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
        1) KFB_PACE=1; KFB_HOLD=0;  KFB_CLEAN=500; KFB_REAGL_MIN=85; KFB_MODE=0 ;;                 # Smoothness first: fast refresh (DU) right away, follow the panel, then a grey cleanup pass once it stops
        2) KFB_PACE=1; KFB_HOLD=70; KFB_CLEAN=0;   KFB_REAGL_MIN=35; KFB_MODE=0 ;;                 # Balanced: button highlight and full page merged into one refresh; over 35% change goes straight to REAGL
        3) KFB_PACE=1; KFB_HOLD=70; KFB_CLEAN=0;   KFB_REAGL_MIN=35; KFB_MODE=3; KFB_SETTLE=120 ;; # Quality first: driver picks the waveform (full-page REAGL / grey GC16), collision-safe merging of intermediate frames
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
        G_BACK_REVEAL=0      # Bottom-edge swipe up acts at once, no "Back" button first (overrides old settings.conf too)
        case "$IDLE_CAP_KHZ" in ''|*[!0-9]*) IDLE_CAP_KHZ=1500000 ;; *) [ "$IDLE_CAP_KHZ" -lt 1500000 ] && IDLE_CAP_KHZ=1500000 ;; esac
    fi
    [ -f "$VD/settings.test" ] && . "$VD/settings.test"
    # Bottom-edge swipe up: go back on the first swipe, no intermediate "Back" button (no model / old settings.conf may turn it back on)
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

# 1.0.0's "handedness" option wrote PAGE_KEYS_SWAP=0; the Libra Colour model default is 1
# (gpio-keys 193 = up key = previous page, 194 = down key = next page). Fix it once here, then respect the user's own setting.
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
    lang_changed=0
    while IFS='=' read -r k v; do
        case "$k" in
            KFB_CONTRAST|KFB_DITHER|KFB_FLASH|KFB_INVERT|KFB_LIGHTF|KFB_DARKEN|KFB_MODE|KFB_SETTLE|KFB_HOLD|KFB_ANIM_MODE|KFB_ANIM_DIR|KFB_ANIM_STEPS|KFB_ANIM_MIN|KFB_IMG|KFB_SMOOTH|KFB_REAGL_MIN|KFB_SCROLLDU|KFB_GCN|KFB_NEWWIN|KFB_ECLIPSE|KFB_DARKCRUSH|KFB_HEAVY_FLASH|KFB_IMG_DITHER|KFB_SKIA_OPT|KFB_FONT_GAMMA|IDLE_CAP_MS|IDLE_CAP_KHZ|FL_TIMEOUT|KFB_GESTURES|KFB_ROTATE|KFB_AUTO_ROTATE|PAGE_KEYS_SWAP|KEY_NEXT_LONG|KEY_PREV_LONG|KEY_LONG_MS|RETURN_MODE|LOWMEM|DNS_MODE|G_TL|G_TR|G_BL|G_BR|G_EDGE_BACK|G_EDGE_PANEL|G_EDGE_LIGHT|G_EDGE_LIGHT_SWAP|G_EDGE_THIRDS|G_EB_L|G_EB_M|G_EB_R|G_EB_HOLD|G_EB_HOLD_MS|G_BACK_REVEAL|G_BACK_REVEAL_MS|G_TWO_TAP|G_TWO_LONG|G_TWO_BACK|G_TWO_SLIDE|G_EDGE_SENS|G_TWO_TAP_ACT|G_TWO_LONG_ACT|STORAGE_AUTO|USB_ASK|WIFI_PS|APP_COMPILE|TIME_12_24|GESTURE_HINT|BOOST_MS|BOOST_KHZ|KFB_SCROLLDELAY|KFB_SCROLLSTYLE|KFB_SCROLLWFM|FAST_DRAG|SLEEP_TIMEOUT|UI_LANG)
                case "$v" in ''|*[!0-9A-Za-z._,+-]*) continue ;; esac
                grep -v "^$k=" "$SYS/settings.conf" > "$sfile.conf" 2>/dev/null || true
                [ "$v" = default ] || echo "$k=$v" >> "$sfile.conf"
                mv -f "$sfile.conf" "$SYS/settings.conf"
                [ "$k" = DNS_MODE ] && dns_changed=1
                [ "$k" = TIME_12_24 ] && tf_changed=1
                [ "$k" = UI_LANG ] && lang_changed=1 ;;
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
    # Language switched in VeraHome: re-publish host-generated labels (app optimisation knobs) in the new language
    [ "$lang_changed" = 1 ] && type appprof_publish >/dev/null 2>&1 && ( appprof_publish ) </dev/null >>"$LOG" 2>&1 &
    rotate_apply
    status_write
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
    # Keep a copy in logs/: plug in USB to check whether the bottom-edge swipe is "go back directly" or "show button first"
    mkdir -p "$VD/logs" 2>/dev/null || true
    cp -f "$W/gestures" "$VD/logs/gestures.txt" 2>/dev/null || true
}

# netId of Android's current default network (network{NNN} of NetworkAgentInfo in dumpsys).
# Used to be hard-coded 100; after a Wi-Fi reconnect the network id can change and DNS went to a network that no longer exists.
android_netid() {
    # dumpsys is not cheap: cache the result for 2 minutes instead of running it on every dns_apply
    _c="$W/android.netid"
    _now=$(date +%s)
    _mt=$(stat -c %Y "$_c" 2>/dev/null || echo 0)
    if [ -f "$_c" ] && [ $((_now - _mt)) -lt 120 ]; then cat "$_c"; return 0; fi
    _id=
    type adb_sh >/dev/null 2>&1 && _id=$(adb_sh 'dumpsys connectivity' 2>/dev/null         | sed -n 's/.*network{\([0-9][0-9]*\)}.*/\1/p' | head -n 1)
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
            # auto: prefer the DNS from DHCP / the router. Company and campus networks often block external DNS like 223.5.5.5;
            # hard-coding it gives "connected, IP reachable, but no web page / app can resolve = no internet". External DNS is only a fallback.
            _res=$(readlink -f /etc/resolv.conf 2>/dev/null || echo /etc/resolv.conf)
            _pfx=
            case "$_ip" in *.*.*.*) _pfx=${_ip%.*}. ;; esac
            _ddns=$(awk '/^nameserver/{print $2}' "$_res" /var/run/dhcpcd/resolv.conf /var/lib/dhcpcd/resolv.conf 2>/dev/null \
                    | grep -E '^[0-9]{1,3}(\.[0-9]{1,3}){3}$' \
                    | awk -v gw="$_gw" -v pfx="$_pfx" '
                        function priv(d) { return d ~ /^10\./ || d ~ /^192\.168\./ || d ~ /^172\.(1[6-9]|2[0-9]|3[01])\./ }
                        function onlink(d) { return (gw != "" && d == gw) || (pfx != "" && index(d, pfx) == 1) }
                        { if (priv($0) && !onlink($0)) next; if (!seen[$0]++) print }
                      ' | head -n 4 | tr '\n' ' ')
            # If filtering leaves nothing (e.g. resolv.conf only has the old network's private DNS), use external DNS;
            # never pick the filtered-out old DNS back up, or it is "connected but names don't resolve" again.
            if [ -n "$_ddns" ]; then ANDROID_DNS="$_ddns 223.5.5.5"; else ANDROID_DNS="223.5.5.5 223.6.6.6"; fi
            t "dns: auto -> $ANDROID_DNS (ip=${_ip:-?} gw=${_gw:-?})"
            set -- $ANDROID_DNS; d1=$1; d2=${2:-$1} ;;
    esac
    hostnet_write 2>/dev/null || true
    # No address / default route: do not touch netd. Android has no usable default network yet;
    # repeated setnetdns / flushdefaultif then pins netd's binder threads at 100% CPU
    # and the whole system (WeRead, Duokan) ANRs with it. Push DNS only once Wi-Fi really has a lease.
    if [ -z "$_ip" ] || [ -z "$_gw" ]; then
        t "dns: no default network yet (ip=${_ip:-?} gw=${_gw:-?}), skip netd"
        return 0
    fi
    # auto: DNS comes from DHCP / ConnectivityService / VdHostNet; no extra ndc resolver run.
    if [ "$DNS_MODE" = auto ]; then
        t "dns: auto: resolver left to DHCP/Android"
        return 0
    fi
    pid=$(cat "$W/pid" 2>/dev/null)
    if [ -n "$pid" ] && kill -0 "$pid" 2>/dev/null && type vd_in >/dev/null 2>&1; then
        P=$pid
        _nid=$(android_netid)
        case "$_nid" in ''|*[!0-9]*) _nid= ;; esac
        # Only write the default network that really exists. We used to also always write 100: after a Wi-Fi reconnect the
        # network id is long past 100; writing DNS to a non-existent network is pointless and makes netd slow / stuck.
        if [ -n "$_nid" ]; then
            _ids=$_nid
        elif [ "$DNS_MODE" != auto ]; then
            _ids=100      # Old default network id; fallback only when DNS is set manually
        else
            _ids=
            t "dns: auto: no netid yet, keep DHCP DNS"
        fi
        for _id in $_ids; do
            # ndc chroots into Android: can hang a long time when the container is busy; cap at 4 s so it doesn't drag down connection wrap-up
            if type vd_timeout >/dev/null 2>&1; then
                vd_timeout 4 $(vd_in) /system/bin/sh -c "export ANDROID_DATA=/data ANDROID_ROOT=/system PATH=/system/bin; ndc resolver setnetdns $_id '' $d1 $d2" >/dev/null 2>&1 || true
            else
                $(vd_in) /system/bin/sh -c "export ANDROID_DATA=/data ANDROID_ROOT=/system PATH=/system/bin; ndc resolver setnetdns $_id '' $d1 $d2" >/dev/null 2>&1 || true
            fi
        done
        # No more flushdefaultif: without a default network it makes netd's resolver loop.
    fi
}
