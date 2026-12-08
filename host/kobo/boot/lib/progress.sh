# BEGIN vd_progress
# "Block"-style progress screen (shared by the installer, the boot splash and returning to Kindle; docs/progress-ui.md). The same code also lives in
# cloud/static/bootstrap.sh (between # BEGIN vd_progress ... # END vd_progress; both copies must match: tools/sync-progress.sh copies it from here).
# White background; title box with a double black frame + solid drop shadow at bottom right; white-on-black title bar; small English caps above the bold title; block progress bar (a row of cells, filled when done); bold numbers.
# Drawn with the FBInk CLI (-k rectangles, -t text with the Kindle's built-in TTF, -s partial refresh); with no usable FBInk (or its refresh rejected by the driver,
# e.g. a Scribe model FBInk does not know) fall back to eips, one text line at a time. Every e-ink refresh is visible: refresh only on change,
# only draw newly filled cells, text at most every 5 s (vp_progress throttling), and the full flashing refresh only once when the screen first appears.
# Status file for VeraHome (VP_STATUS, KEY=value, one per line, written to .tmp then mv) at most once per second.
# This file must also work under set -eu: every variable has a default, and no failing command makes it return non-zero.
# UI text in the UI language (L "English" "中文"); defined here too for scripts that do not source common.sh.
type L >/dev/null 2>&1 || L() { if [ "${UI_LANG:-en}" = zh ]; then printf '%s' "$2"; else printf '%s' "$1"; fi; }
VP_FB=; VP_MODE=none; VP_W=0; VP_H=0; VP_REF=0; VP_ON=; VP_STATUS=${VP_STATUS:-}
VP_TITLE="VeraDroid"; VP_CAPS="VERADROID"; VP_SUB=""; VP_FOOT=""; VP_STEPS=""; VP_CUR=""; VP_CUR_LABEL=""
VP_T0=$(date +%s); VP_ST0=$VP_T0; VP_LASTDRAW=0; VP_LASTST=0; VP_CELLS=-1; VP_PCT=-1; VP_L1=""; VP_L2=""; VP_DL1=""; VP_DL2=""; VP_KV=""
VP_N=20     # number of cells
vp_log() { :; }
vp_label() {
    case "$1" in
        net) L "Check network" "检查网络" ;; dl) L "Download package" "下载安装包" ;; copy) L "Read offline package" "读取离线包" ;; verify) L "Verify package" "校验安装包" ;;
        backup) L "Back up library" "备份书库" ;; disk) L "Create system disk" "建系统盘" ;; unpack) L "Unpack package" "解压安装包" ;; install) L "Install system" "安装系统" ;; boot) L "First boot" "首次开机" ;;
        kindle) L "Restore Kobo UI" "恢复 Kobo 界面" ;; android) L "Start Android" "启动 Android" ;; apps) L "Optimize apps" "优化应用" ;; *) echo "$1" ;;
    esac
}
vp_caps() {
    case "$1" in
        net) echo "NETWORK CHECK" ;; dl) echo "DOWNLOAD" ;; copy) echo "OFFLINE PACKAGE" ;; verify) echo "VERIFY" ;;
        backup) echo "BACKUP" ;; disk) echo "SYSTEM DISK" ;; unpack) echo "UNPACK" ;; install) echo "INSTALL" ;; boot) echo "FIRST BOOT" ;;
        kindle) echo "BACK TO KOBO" ;; android) echo "STARTING ANDROID" ;; apps) echo "OPTIMIZING APPS" ;; *) echo "" ;;
    esac
}
# state in the status file (VeraHome shows the step from it)
vp_state() {
    case "$1" in net) echo checking ;; dl|copy) echo downloading ;; verify) echo verifying ;; unpack) echo unpacking ;;
        backup|disk|install) echo installing ;; boot) echo booting ;; *) echo "$1" ;; esac
}
vp_now() { date +%s; }
vp_mmss() { s=${1:-0}; [ "$s" -ge 0 ] 2>/dev/null || s=0; if [ "$s" -ge 3600 ]; then printf '%d:%02d:%02d' $((s / 3600)) $((s % 3600 / 60)) $((s % 60)); else printf '%d:%02d' $((s / 60)) $((s % 60)); fi; }
vp_mb() { b=${1:-0}; printf '%d.%d' $((b / 1048576)) $(( (b % 1048576) * 10 / 1048576 )); }
vp_rate() { b=${1:-0}; if [ "$b" -ge 1048576 ]; then echo "$(vp_mb "$b") MB/s"; else echo "$((b / 1024)) KB/s"; fi; }

# ---- Fonts / FBInk ----
vp_font() { for f in "$@"; do [ -f "$f" ] && { echo "$f"; return 0; }; done; echo ""; }
VPF=/usr/local/Trolltech/QtEmbedded-4.6.2-arm/lib/fonts
VP_FZB=$(vp_font "${VD:-/mnt/onboard/.adds/${PKG_NAME:-Veradroid-Libra2}}/fonts/LXGWWenKai-Regular.ttf" /mnt/onboard/fonts/LXGWWenKai-Regular.ttf $VPF/KoboNickel-Bold.ttf $VPF/KoboNickel.ttf)
VP_FZR=$(vp_font "${VD:-/mnt/onboard/.adds/${PKG_NAME:-Veradroid-Libra2}}/fonts/LXGWWenKai-Regular.ttf" /mnt/onboard/fonts/LXGWWenKai-Regular.ttf $VPF/KoboNickel.ttf)
VP_FEN=$(vp_font $VPF/KoboNickel-Bold.ttf $VPF/Avenir-Bold.ttf)
[ -n "$VP_FEN" ] || VP_FEN=$VP_FZB
# Find an FBInk that runs
vp_fb_find() {
    for f in "$@" "${VD:-/mnt/onboard/.adds/${PKG_NAME:-Veradroid-Libra2}}/bin/fbink" /mnt/onboard/.adds/koreader/fbink /usr/bin/fbink /usr/local/bin/fbink; do
        [ -n "$f" ] && [ -x "$f" ] || continue
        e=$("$f" -e 2>/dev/null) || continue
        w=$(printf '%s' "$e" | tr ';' '\n' | sed -n 's/^viewWidth=//p' | head -n 1)
        h=$(printf '%s' "$e" | tr ';' '\n' | sed -n 's/^viewHeight=//p' | head -n 1)
        [ "${w:-0}" -gt 300 ] 2>/dev/null && [ "${h:-0}" -gt 300 ] 2>/dev/null || continue
        VP_FB=$f; VP_W=$w; VP_H=$h
        return 0
    done
    return 1
}
vp_sc() { echo $(( $1 * VP_W / 1272 )); }
vp_r() { "$VP_FB" -q -b -B "$5" -k "top=$2,left=$1,width=$3,height=$4" >/dev/null 2>&1 || true; }   # x y w h BLACK|WHITE
# x y w h px font fg bg center(0/1) text: clear the area with the background color, then draw the text (may be multi-line)
vp_t() {
    vp_r "$1" "$2" "$3" "$4" "$8"
    [ -n "${10:-}" ] && [ -n "$6" ] || return 0
    m=; [ "$9" = 1 ] && m=-m
    "$VP_FB" -q -b $m -C "$7" -B "$8" -O -t "regular=$6,px=$5,top=$2,bottom=$((VP_H - $2 - $4)),left=$1,right=$((VP_W - $1 - $3))" "${10}" >/dev/null 2>&1 || true
}
vp_ref() { # x y w h [waveform]: partial refresh (no flash)
    VP_REF=$((VP_REF + 1))
    "$VP_FB" -q -W "${5:-GL16}" -s "top=$2,left=$1,width=$3,height=$4" >/dev/null 2>&1 || true
}
# Double frame + drop shadow: x y w h (w/h include the shadow)
vp_frame() {
    sh_=$(vp_sc 9); st_=$(vp_sc 4); [ $st_ -ge 2 ] || st_=2; in_=$(vp_sc 11); is_=$(vp_sc 2); [ $is_ -ge 1 ] || is_=1
    vp_r $(($1 + sh_)) $(($2 + sh_)) $(($3 - sh_)) $(($4 - sh_)) BLACK
    vp_r "$1" "$2" $(($3 - sh_)) $(($4 - sh_)) BLACK
    vp_r $(($1 + st_)) $(($2 + st_)) $(($3 - sh_ - 2 * st_)) $(($4 - sh_ - 2 * st_)) WHITE
    if [ "${5:-0}" = 1 ]; then
        vp_r $(($1 + in_)) $(($2 + in_)) $(($3 - sh_ - 2 * in_)) $(($4 - sh_ - 2 * in_)) BLACK
        vp_r $(($1 + in_ + is_)) $(($2 + in_ + is_)) $(($3 - sh_ - 2 * in_ - 2 * is_)) $(($4 - sh_ - 2 * in_ - 2 * is_)) WHITE
    fi
}
# Layout (set for the 1272-wide PW6, others scale by width; all four screens have aspect ratios of 0.73-0.75, so vertical sizes also scale by width)
vp_geom() {
    G_M=$(vp_sc 64); G_BW=$((VP_W - 2 * G_M)); G_SH=$(vp_sc 9); G_ST=$(vp_sc 4); [ $G_ST -ge 2 ] || G_ST=2
    G_HY=$(vp_sc 100); G_HH=$(vp_sc 240)
    G_SY=$(vp_sc 380); G_SHH=$(vp_sc 610)
    G_LY=$(vp_sc 1030); G_RH=$(vp_sc 60)
    G_PAD=$(vp_sc 36)
    G_BARY=$((G_SY + $(vp_sc 232))); G_BARH=$(vp_sc 62)
    G_BX=$((G_M + G_PAD)); G_BARW=$((G_BW - G_SH - 2 * G_PAD))
    G_GAP=$(vp_sc 8); G_CW=$(( (G_BARW - G_GAP * (VP_N - 1)) / VP_N ))
    G_PCTX=$((G_M + G_BW - G_SH - G_PAD - $(vp_sc 240))); G_PCTY=$((G_SY + $(vp_sc 104))); G_PCTW=$(vp_sc 240); G_PCTH=$(vp_sc 112)
    G_I1Y=$((G_SY + $(vp_sc 318))); G_I1H=$(vp_sc 58)
    G_I2Y=$((G_SY + $(vp_sc 388))); G_I2H=$(vp_sc 190)
    G_IX=$G_BX; G_IW=$G_BARW
}
vp_cell() { # i filled(0/1)
    x=$((G_BX + $1 * (G_CW + G_GAP))); b=$(vp_sc 4); [ $b -ge 2 ] || b=2
    vp_r $x $G_BARY $G_CW $G_BARH BLACK
    [ "$2" = 1 ] || vp_r $((x + b)) $((G_BARY + b)) $((G_CW - 2 * b)) $((G_BARH - 2 * b)) WHITE
}
vp_bar_all() { i=0; while [ $i -lt $VP_N ]; do f=0; [ $i -lt "${1:-0}" ] && f=1; vp_cell $i $f; i=$((i + 1)); done; }
vp_idx() { i=1; for s in $VP_STEPS; do [ "$s" = "$1" ] && { echo $i; return; }; i=$((i + 1)); done; echo 0; }
vp_nsteps() { set -- $VP_STEPS; echo $#; }
# One row of the step list: id state (done / cur / todo)
vp_row() {
    i=$(vp_idx "$1"); y=$((G_LY + $(vp_sc 66) + (i - 1) * G_RH)); x=$((G_M + G_ST + $(vp_sc 6))); w=$((G_BW - G_SH - 2 * G_ST - $(vp_sc 12)))
    sq=$(vp_sc 30); sx=$((G_M + $(vp_sc 40))); sy=$((y + (G_RH - sq) / 2)); tx=$((G_M + $(vp_sc 96)))
    if [ "$2" = cur ]; then
        vp_r $x $((y + 2)) $w $((G_RH - 4)) BLACK
        vp_r $((sx + $(vp_sc 6))) $((sy + $(vp_sc 6))) $((sq - $(vp_sc 12))) $((sq - $(vp_sc 12))) WHITE
        vp_t $tx $((y + $(vp_sc 8))) $((w - tx + x - $(vp_sc 10))) $((G_RH - $(vp_sc 16))) $(vp_sc 34) "$VP_FZB" WHITE BLACK 0 "$(vp_label "$1")  ·  $(L "In progress" "正在进行")"
    else
        vp_r $x $((y + 2)) $w $((G_RH - 4)) WHITE
        vp_r $sx $sy $sq $sq BLACK
        b=$(vp_sc 4); [ $b -ge 2 ] || b=2
        [ "$2" = done ] || vp_r $((sx + b)) $((sy + b)) $((sq - 2 * b)) $((sq - 2 * b)) WHITE
        t="$(vp_label "$1")"; [ "$2" = done ] && t="$t  ·  $(L "Done" "完成")"
        f=$VP_FZR; [ "$2" = done ] && f=$VP_FZB
        vp_t $tx $((y + $(vp_sc 8))) $((w - tx + x - $(vp_sc 10))) $((G_RH - $(vp_sc 16))) $(vp_sc 32) "$f" BLACK WHITE 0 "$t"
    fi
}
vp_rows() { past=1; [ "$(vp_idx "$VP_CUR")" -gt 0 ] || past=; for s in $VP_STEPS; do if [ "$s" = "$VP_CUR" ]; then vp_row $s cur; past=; elif [ -n "$past" ]; then vp_row $s done; else vp_row $s todo; fi; done; }
# Step box (title bar + small English caps + step name + percentage + cells + two info text blocks)
vp_stepbox() {
    bx=$G_M; by=$G_SY; bw=$G_BW
    vp_r $((bx + G_ST)) $((by + G_ST)) $((bw - G_SH - 2 * G_ST)) $((G_SHH - G_SH - 2 * G_ST)) WHITE
    n=$(vp_nsteps); i=$(vp_idx "$VP_CUR")
    hd=$(L "Step $i of $n" "第 $i 步 / 共 $n 步"); [ "$i" = 0 ] && { hd=${VP_HEAD:-}; [ -n "$hd" ] || hd=$(L "Please wait" "请稍候"); }
    vp_t $((bx + G_ST)) $((by + G_ST)) $((bw - G_SH - 2 * G_ST)) $(vp_sc 62) $(vp_sc 32) "$VP_FZB" WHITE BLACK 1 "$hd"
    vp_t $G_BX $((by + $(vp_sc 92))) $(vp_sc 700) $(vp_sc 34) $(vp_sc 24) "$VP_FEN" BLACK WHITE 0 "$(vp_caps "$VP_CUR")"
    vp_t $G_BX $((by + $(vp_sc 126))) $((G_PCTX - G_BX)) $(vp_sc 90) $(vp_sc 66) "$VP_FZB" BLACK WHITE 0 "$VP_CUR_LABEL"
    VP_CELLS=-1; VP_PCT=-1; VP_DL1=; VP_DL2=
}
# Draw the full screen once (first appearance / step changed and the screen may have been painted over): one flashing refresh
vp_screen() {
    [ "$VP_MODE" = fb ] || return 0
    vp_geom
    vp_r 0 0 "$VP_W" "$VP_H" WHITE
    vp_frame $G_M $G_HY $G_BW $G_HH 1
    in_=$(vp_sc 34)
    vp_t $((G_M + in_)) $((G_HY + $(vp_sc 36))) $((G_BW - 2 * in_ - G_SH)) $(vp_sc 34) $(vp_sc 24) "$VP_FEN" BLACK WHITE 0 "$VP_CAPS"
    vp_t $((G_M + in_)) $((G_HY + $(vp_sc 72))) $((G_BW - 2 * in_ - G_SH)) $(vp_sc 84) $(vp_sc 60) "$VP_FZB" BLACK WHITE 0 "$VP_TITLE"
    vp_t $((G_M + in_)) $((G_HY + $(vp_sc 162))) $((G_BW - 2 * in_ - G_SH)) $(vp_sc 44) $(vp_sc 28) "$VP_FZR" BLACK WHITE 0 "$VP_SUB"
    vp_frame $G_M $G_SY $G_BW $G_SHH 0
    vp_stepbox
    if [ -n "$VP_STEPS" ]; then
        n=$(vp_nsteps); lh=$(( $(vp_sc 66) + n * G_RH + $(vp_sc 26) ))
        vp_frame $G_M $G_LY $G_BW $lh 0
        vp_t $((G_M + G_ST)) $((G_LY + G_ST)) $((G_BW - G_SH - 2 * G_ST)) $(vp_sc 56) $(vp_sc 28) "$VP_FZB" WHITE BLACK 1 "$(L "Steps" "步骤")"
        vp_rows
        fy=$((G_LY + lh + $(vp_sc 22)))
    else
        fy=$((G_SY + G_SHH + $(vp_sc 30)))
    fi
    [ -n "$VP_FOOT" ] && vp_t $G_M $fy $G_BW $(vp_sc 90) $(vp_sc 26) "$VP_FZR" BLACK WHITE 1 "$VP_FOOT"
    VP_REF=$((VP_REF + 1))
    if ! "$VP_FB" -q -f -s >/dev/null 2>&1; then
        # Refresh rejected by the driver (Scribe: FBInk does not know the device, the MTK driver ignores its refresh): fall back to eips
        VP_MODE=eips; vp_log "progress: fbink refresh rejected, eips fallback"; vp_eips_all; return 0
    fi
    VP_ON=1; VP_LASTDRAW=$(vp_now)
}
# ---- eips fallback: a few text lines (each padded with spaces to cover the previous text) ----
vp_eips() { command -v eips >/dev/null 2>&1 && { eips 1 "$1" "$(printf '%-46s' "$2")" >/dev/null 2>&1 || true; }; return 0; }
vp_ebar() { n=$(( ${1:-0} * 20 / 100 )); b=$(printf '%*s' $n '' | tr ' ' '#'); p=$(printf '%*s' $((20 - n)) '' | tr ' ' '-'); echo "[$b$p] ${1:-0}%"; }
vp_eips_all() {
    # eips only has ASCII glyphs (it cannot draw Chinese: "paint_char> character not available"), so everything here is English
    i=$(vp_idx "$VP_CUR"); n=$(vp_nsteps)
    vp_eips 2 "$VP_CAPS"
    vp_eips 4 "[$i/$n] $(vp_caps "$VP_CUR")"
    [ "$VP_PCT" -ge 0 ] 2>/dev/null && vp_eips 5 "$(vp_ebar $VP_PCT)" || vp_eips 5 ""
    vp_eips 6 "$(vp_ascii "$VP_L1")"
    if [ -n "${VP_EN2:-}" ]; then vp_eips 7 "$VP_EN2"; else vp_eips 7 "$(vp_ascii "$VP_L2" | cut -b 1-46)"; fi
    VP_LASTDRAW=$(vp_now)
}
vp_ascii() { printf '%s' "$1" | head -n 1 | sed 's/剩余/left/g; s/已用/elapsed/g; s/·/|/g; s/速度/speed/g; s/正常/ok/g; s/很慢/slow/g; s/一般要/usually/g; s/左右//g' | tr -cd ' -~' | sed 's/  */ /g'; }
vp_en_err() {
    case "$1" in
        11) echo "No Wi-Fi. Connect in Kobo settings, then tap install again." ;;
        12) echo "Wi-Fi is on but no internet (DNS failed). Network problem." ;;
        13) echo "Cannot reach the VeraDroid server (blocked/maintenance). Network problem; try another network or the offline package." ;;
        14) echo "Network too slow, download timed out. Tap install again to resume, or use the offline package." ;;
        15) echo "Download corrupted twice (checksum). Try another network." ;;
        21) echo "Not enough storage. Free some space and tap install again." ;;
        *) echo "Device-side error. Restart the Kobo and try again; log: ${PKG_NAME:-Veradroid-Libra2}/logs/install.log" ;;
    esac
}
# ---- Public API ----
# vp_begin title english-caps subtitle footer steps [fbink candidates...]: choose the drawing method (does not draw)
vp_begin() {
    VP_TITLE=$1; VP_CAPS=$2; VP_SUB=$3; VP_FOOT=$4; VP_STEPS=$5; shift 5
    VP_T0=$(vp_now)
    if vp_fb_find "$@" && [ -n "$VP_FZB" ]; then VP_MODE=fb
    elif command -v eips >/dev/null 2>&1; then VP_MODE=eips
    else VP_MODE=none; fi
    [ "${VP_FORCE_EIPS:-0}" = 1 ] && VP_MODE=eips
    return 0
}
# vp_show: make the screen appear (the installer does not draw while Android is in front; it calls this after stopping Android)
vp_show() {
    VP_ON=1
    case "$VP_MODE" in fb) vp_screen ;; eips) vp_eips_all ;; esac
    return 0
}
# A usable FBInk became available (unpacked from the package): upgrade from eips to the full block screen
vp_upgrade() {
    [ "$VP_MODE" = fb ] && return 0
    [ "${VP_FORCE_EIPS:-0}" = 1 ] && return 0
    vp_fb_find "$@" && [ -n "$VP_FZB" ] || return 0
    VP_MODE=fb; vp_log "progress: upgraded to fbink $VP_FB"
    [ -n "$VP_ON" ] && vp_screen
    return 0
}
# KEY=value file (one per line; newlines in values are written as the two characters \n and VeraHome converts them back), written to .tmp then mv
vp_kvw() {
    kf=$1; shift
    [ -n "$kf" ] && [ -d "$(dirname "$kf")" ] || return 0
    { for a in "$@"; do printf '%s\n' "$a" | awk 'NR > 1 { printf "\\n" } { printf "%s", $0 } END { print "" }'; done
      echo "time=$(date +%s)"; } > "$kf.tmp" 2>/dev/null && chmod 644 "$kf.tmp" 2>/dev/null && mv -f "$kf.tmp" "$kf" 2>/dev/null   # The launcher (a normal app uid) must be able to read it: the installer's umask may be 077
    return 0
}
vp_status() { # Write the status file (KEY=value...); VP_KV holds keys always included for this step
    [ -n "$VP_STATUS" ] || return 0
    vp_kvw "$VP_STATUS" "$@" $VP_KV "elapsed=$(( $(vp_now) - VP_T0 ))"
    VP_LASTST=$(vp_now); return 0
}
# vp_step id [line-1 text]: enter a new step. With the full screen up: redraw only the step box and the two list rows that changed
vp_step() {
    type vlog >/dev/null 2>&1 && vlog "step $1: up=$(cut -d' ' -f1 /proc/uptime 2>/dev/null) memavail=$(awk '/^MemAvailable:/{print int($2/1024)}' /proc/meminfo 2>/dev/null)MB boot=$(cut -c1-8 /proc/sys/kernel/random/boot_id 2>/dev/null)"
    prev=$VP_CUR; VP_CUR=$1; VP_CUR_LABEL=$(vp_label "$1"); VP_ST0=$(vp_now); VP_L1=${2:-}; VP_L2=${3:-}; VP_PCT=-1
    vp_status "state=$(vp_state "$1")" "step=$1" "label=$VP_CUR_LABEL" "index=$(vp_idx "$1")" "steps=$(echo $VP_STEPS | tr ' ' ',')"
    [ -n "$VP_ON" ] || return 0
    case "$VP_MODE" in
        fb)
            vp_stepbox
            [ -n "$VP_L1" ] && vp_t $G_IX $G_I1Y $G_IW $G_I1H $(vp_sc 36) "$VP_FZB" BLACK WHITE 0 "$VP_L1"
            [ -n "$VP_L2" ] && vp_t $G_IX $G_I2Y $G_IW $G_I2H $(vp_sc 30) "$VP_FZR" BLACK WHITE 0 "$VP_L2"
            VP_DL1=$VP_L1; VP_DL2=$VP_L2
            vp_ref $G_M $G_SY $G_BW $G_SHH GC16
            if [ -n "$VP_STEPS" ]; then
                # Redraw only the changed rows: from the previous step (now "done") to this one
                pi=$(vp_idx "$prev"); ci=$(vp_idx "$VP_CUR"); [ "$pi" -gt 0 ] || pi=1
                for s in $VP_STEPS; do
                    si=$(vp_idx "$s")
                    if [ "$si" -eq "$ci" ]; then vp_row $s cur
                    elif [ "$si" -ge "$pi" ] && [ "$si" -lt "$ci" ]; then vp_row $s done
                    elif [ "$si" -gt "$ci" ] && [ "$si" -le "$pi" ]; then vp_row $s todo
                    fi
                done
                n=$(vp_nsteps); vp_ref $G_M $G_LY $G_BW $(( $(vp_sc 66) + n * G_RH + $(vp_sc 26) )) GC16
            fi
            VP_LASTDRAW=$(vp_now) ;;
        eips) vp_eips_all ;;
    esac
    return 0
}
# vp_progress percent(-1 = unknown) line1 line2 [force]: draw when the cells changed; draw text changes only if 5 s (VP_MIN) passed since the last draw
vp_progress() {
    pct=${1:--1}; [ "$pct" -gt 100 ] 2>/dev/null && pct=100
    VP_L1=${2:-}; VP_L2=${3:-}; now=$(vp_now)
    [ $((now - VP_LASTST)) -ge 1 ] && vp_status "state=$(vp_state "$VP_CUR")" "step=$VP_CUR" "label=$VP_CUR_LABEL" "index=$(vp_idx "$VP_CUR")" \
        "steps=$(echo $VP_STEPS | tr ' ' ',')" "pct=$pct" "line1=$VP_L1" "line2=$VP_L2"
    [ -n "$VP_ON" ] || return 0
    cells=-1; [ "$pct" -ge 0 ] 2>/dev/null && cells=$((pct * VP_N / 100))
    textdue=; { [ "$VP_L1" != "$VP_DL1" ] || [ "$VP_L2" != "$VP_DL2" ] || [ "$pct" != "$VP_PCT" ]; } && [ $((now - VP_LASTDRAW)) -ge ${VP_MIN:-5} ] && textdue=1
    [ "${4:-}" = force ] && textdue=1
    [ "$cells" != "$VP_CELLS" ] || [ -n "$textdue" ] || return 0
    # While unpacking / installing (VP_CMIN): cells are also drawn at most this often, for fewer refreshes and less CPU
    [ -z "$textdue" ] && [ "${4:-}" != force ] && [ $((now - VP_LASTDRAW)) -lt ${VP_CMIN:-0} ] && return 0
    case "$VP_MODE" in
        fb)
            if [ "$cells" != "$VP_CELLS" ]; then
                if [ "$VP_CELLS" -lt 0 ] 2>/dev/null || [ "$cells" -lt "$VP_CELLS" ] 2>/dev/null; then vp_bar_all $((cells < 0 ? 0 : cells))
                else i=$VP_CELLS; while [ $i -lt $cells ]; do vp_cell $i 1; i=$((i + 1)); done; fi
            fi
            ptxt=; [ "$pct" -ge 0 ] 2>/dev/null && ptxt="$pct%"
            vp_t $G_PCTX $G_PCTY $G_PCTW $G_PCTH $(vp_sc 76) "$VP_FEN" BLACK WHITE 1 "$ptxt"
            vp_t $G_IX $G_I1Y $G_IW $G_I1H $(vp_sc 36) "$VP_FZB" BLACK WHITE 0 "$VP_L1"
            vp_t $G_IX $G_I2Y $G_IW $G_I2H $(vp_sc 30) "$VP_FZR" BLACK WHITE 0 "$VP_L2"
            vp_ref $G_M $G_PCTY $((G_BW - G_SH)) $((G_I2Y + G_I2H - G_PCTY)) GL16 ;;
        eips) vp_eips_all ;;
    esac
    VP_CELLS=$cells; VP_PCT=$pct; VP_DL1=$VP_L1; VP_DL2=$VP_L2; VP_LASTDRAW=$now
    return 0
}
vp_elapsed() { vp_mmss $(( $(vp_now) - ${1:-$VP_ST0} )); }
# vp_watch pid file total-bytes line2 [out]: while a background command runs, check once per second how far it has read (out = written) the file, as progress;
# if the position cannot be read, show only the elapsed time. Returns when the command ends (the caller gets its exit code with wait)
vp_watch() {
    wp=$1; wf=$2; wt=${3:-0}; wl2=${4:-}; wo=${5:-}; rp=; rfd=; tries=0
    while kill -0 "$wp" 2>/dev/null; do
        pos=
        if [ -n "$wo" ]; then pos=$( { wc -c < "$wf"; } 2>/dev/null | tr -d " ")
        else
            [ -n "$rp" ] && [ ! -e /proc/$rp/fdinfo/$rfd ] && rp=     # The process reading the file changed (tar's gzip child and the like): find it again
            if [ -z "$rp" ] && [ $tries -lt 60 ]; then
                tries=$((tries + 1))
                for d in /proc/[0-9]*; do
                    n_=${d#/proc/}; [ "$n_" -ge "$wp" ] 2>/dev/null || continue
                    for l in $d/fd/*; do [ "$(readlink "$l" 2>/dev/null)" = "$wf" ] && { rp=$n_; rfd=${l##*/}; break 2; }; done
                done
            fi
            [ -n "$rp" ] && pos=$(sed -n 's/^pos:[[:space:]]*//p' /proc/$rp/fdinfo/$rfd 2>/dev/null || true)
        fi
        pct=-1; l1="$(L "Elapsed" "已用") $(vp_elapsed)"
        if [ -n "$pos" ] && [ "$wt" -gt 0 ] 2>/dev/null; then
            pct=$((pos / 1024 * 100 / (wt / 1024 + 1))); [ $pct -gt 99 ] && pct=99
            l1="$(vp_mb "$pos") / $(vp_mb "$wt") MB · $(L "Elapsed" "已用") $(vp_elapsed)"
        fi
        vp_progress $pct "$l1" "$wl2"
        sleep 1
    done
    return 0
}
# Background "stopwatch" for a wait with unknown progress (framework cold start, first boot): refresh the elapsed time every 5 s, estimate cells from the expected time (up to 95%)
# vp_ticker_start expected-seconds line2 [line2 used once it runs over]; vp_ticker_stop
VP_TICK=
vp_ticker_start() {
    vp_ticker_stop
    ( exp=${1:-60}; [ "$exp" -gt 0 ] 2>/dev/null || exp=60
      while :; do
          e=$(( $(vp_now) - VP_ST0 )); p=$((e * 100 / exp)); [ $p -gt 95 ] && p=95
          l2=$2; [ -n "${3:-}" ] && [ $e -gt $((exp * 2)) ] && l2=$3
          vp_progress $p "$(L "Elapsed $(vp_mmss $e) · usually about $(vp_mmss $exp)" "已用 $(vp_mmss $e) · 一般要 $(vp_mmss $exp) 左右")" "$l2"
          sleep 5
      done ) </dev/null >/dev/null 2>&1 &
    VP_TICK=$!
}
vp_ticker_stop() { [ -n "$VP_TICK" ] && kill "$VP_TICK" 2>/dev/null; VP_TICK=; return 0; }
# Error screen: code + whose problem + what to do
vp_error() { # code title description (may be multi-line)
    VP_CUR_LABEL=$2
    vp_status "state=error" "step=$VP_CUR" "code=$1" "label=$2" "line2=$3"
    [ -n "$VP_ON" ] || [ "${VP_ERR_SHOW:-0}" = 1 ] || return 0
    VP_ON=1
    case "$VP_MODE" in
        fb)
            [ -n "${G_M:-}" ] || vp_geom
            VP_HEAD=$(L "Not completed · code $1" "没有完成 · 代码 $1"); c=$VP_CUR; VP_CUR=error
            vp_stepbox; VP_CUR=$c
            vp_t $G_IX $((G_SY + $(vp_sc 232))) $G_IW $((G_SHH - $(vp_sc 260))) $(vp_sc 32) "$VP_FZR" BLACK WHITE 0 "$3"
            vp_ref $G_M $G_SY $G_BW $G_SHH GC16 ;;
        eips) vp_eips 4 "FAILED, code $1"; vp_eips 5 ""; vp_eips 6 "$(vp_en_err "$1" | cut -c1-46)"; vp_eips 7 "$(vp_en_err "$1" | cut -c47-92)"; vp_eips 8 "$(vp_en_err "$1" | cut -c93-140)" ;;
    esac
    return 0
}
# END vd_progress
