# SPDX-License-Identifier: GPL-3.0-or-later
# Boot splash: title + a random poem (English UI: a Shakespeare sonnet; Chinese UI: a Chinese poem or reading quote) + a progress bar at the bottom. Drawn directly with fbink (the display bridge is held off by ctl/sleep during boot, so it does not paint over it).
# Progress comes from Android's own boot events (boot_progress_* in logcat -b events), not a fake timer bar.
POEMS=$VD/boot/poems.txt
# English UI (the default): Shakespeare's sonnets; Chinese UI: the original Chinese poems and reading quotes.
POEMS_EN=$VD/boot/poems-en.txt

splash_pick() {
    POEMS=$VD/boot/poems.txt
    [ "${UI_LANG:-en}" = zh ] || { [ -f "$POEMS_EN" ] && POEMS=$POEMS_EN; }
    [ -f "$POEMS" ] || return 1
    n=$(grep -c . "$POEMS")
    [ "$n" -gt 0 ] || return 1
    local r
    r=$(awk -v count="$n" 'BEGIN { srand(); print int(rand() * count) + 1 }')
    case "$r" in ''|*[!0-9]*) return 1 ;; esac
    awk -v pick="$r" 'NF && ++line == pick { print; exit }' "$POEMS" > "$W/poem"
}

# Draw the full screen once (with one flashing refresh to fully cover the library screen)
splash_begin() {
    # Kindle UI is paused and the framebuffer is free by now. Probe here too:
    # the early common.sh probe can fail while awesome is still holding fb0.
    fbink_probe || return 0
    [ -n "$SPLASH_KEEP" ] || splash_pick
    touch $X/ctl/sleep 2>/dev/null     # Display bridge: do not draw Android frames during boot
    T="regular=$KFONT"
    # Positions and sizes are set for the PW6 (1696 high): smaller screens (PW3 1448, PW2 1024) scale by height, otherwise the top + bottom margins exceed the screen height,
    # FBInk refuses to draw text ("Opposing margins sum to greater than the viewport") and the splash shows only the progress bar
    SH=$($FBINK -e 2>/dev/null | tr ';' '\n' | sed -n 's/^viewHeight=//p' | head -n 1)
    [ "${SH:-0}" -gt 0 ] 2>/dev/null || SH=$(sed -n 's/.*U:\([0-9][0-9]*\)x\([0-9][0-9]*\)p.*/\1 \2/p' /sys/class/graphics/fb0/modes 2>/dev/null | awk '$2 >= $1 { print $2; exit }')
    [ "${SH:-0}" -gt 0 ] 2>/dev/null || SH=1696
    sc() { echo $(( $1 * SH / 1696 )); }
    # Text colors: configurable in boot/splash.conf. FBInk's -C only supports one color per text block;
    # per-character colors within a line are impossible (the CLI has no x offset, drawing char by char stacks everything in the center).
    SP_TITLE_COLOR='#007568'
    SP_SUB_COLOR='#8A5A2B'
    SP_POEM_COLOR='#6B4A78'
    [ -f "$VD/boot/splash.conf" ] && . "$VD/boot/splash.conf"
    hexok() { case "$1" in \#[0-9A-Fa-f][0-9A-Fa-f][0-9A-Fa-f][0-9A-Fa-f][0-9A-Fa-f][0-9A-Fa-f]) return 0 ;; esac; return 1; }
    # Draw text once: first in color with -C; on old fbink / rejected color fall back to the original black-and-white drawing (so text always appears)
    spl() {  # color px top bottom text
        if hexok "$1" && $FBINK -q -b -m -C "$1" -t $T,px=$(sc $2),top=$(sc $3),bottom=$(sc $4) "$5"; then
            return 0
        fi
        $FBINK -q -b -m -t $T,px=$(sc $2),top=$(sc $3),bottom=$(sc $4) "$5"
    }
    # Clear the screen in a separate call: if the color argument is rejected, the black-and-white fallback still draws text normally
    $FBINK -q -c -b
    # Title: prefer the per-character colored PNG (text mode cannot color per character). The bundled fbink is a MINIMAL build
    # without image decoding, so the bundled fbink-png (same FBInk with IMAGE enabled) draws the PNG at the title position;
    # if the tool or image is missing, fall back to single-color text.
    if [ -x "$VD/bin/fbink-png" ] && [ -f "$VD/boot/splash-title.png" ] \
            && "$VD/bin/fbink-png" 0 $(sc 330) "$VD/boot/splash-title.png" >/dev/null 2>&1; then
        :
    else
        spl "$SP_TITLE_COLOR" 96 330 1200 "LibraColor(Android)"
    fi
    spl "$SP_SUB_COLOR" 32 470 1100 "$(L "An Android reading environment on e-ink" "墨水屏上的 Android 阅读环境")"
    if [ -s $W/poem ]; then
        title=$(cut -d'|' -f1 $W/poem); poet=$(cut -d'|' -f2 $W/poem)
        tpx=36; case "$title" in *[A-Za-z]*) tpx=28 ;; esac
        spl "$SP_POEM_COLOR" $tpx 700 900 "$title · $poet"
        # English lines are longer: smaller text and line spacing so they fit the screen width
        px=52; step=96
        case "$(cut -d'|' -f3 $W/poem)" in *[A-Za-z]*) px=40; step=78 ;; esac
        # Draw the whole poem in one call (each fbink call reloads the font; drawing line by line is slow)
        # Up to 6 lines; a longer poem (a 14-line sonnet) shows its opening quatrain so it never stops mid-stanza
        maxf=8; [ "$(awk -F'|' '{ print NF; exit }' $W/poem)" -gt 8 ] && maxf=6
        body=""; i=3
        while line=$(cut -d'|' -f$i $W/poem) && [ -n "$line" ]; do
            body="${body:+$body
}$line"
            i=$((i + 1)); [ $i -gt $maxf ] && break
        done
        spl "$SP_POEM_COLOR" $px 800 500 "$body"
    fi
    # Bottom: block progress box (sp_box); with a too-old FBInk / no progress.sh fall back to the original full-width progress bar
    if type vp_frame >/dev/null 2>&1 && sp_geom; then sp_box ${2:-3}; else $FBINK -q -b -P ${2:-3} -y -5; fi
    $FBINK -q -f -s
}

# While Kindle services are stopped in the background (512 MB models also stop the library KPPMainApp), X repaints the desktop background white over the splash text
# (measured on the PW3 emulator: only the progress bar was left in the framebuffer). Redraw once they are stopped (same poem), only if boot has not finished.
splash_after_stop() {
    fbink_probe || return 0
    i=0; while [ ! -f $FWD/stopdone ] && [ $i -lt 60 ]; do sleep 1; i=$((i + 1)); done
    sleep 2
    [ -f $X/ctl/sleep ] || return 0
    SPLASH_KEEP=1 splash_begin "" "${PCT:-20}"
}

# Update only the bottom progress bar (it shows its own percentage, no need to write it again; partial refresh, fast)
splash_update() {   # $1 = percent  $2 = text
    fbink_probe || return 0
    if type vp_frame >/dev/null 2>&1 && sp_geom; then
        # If the framework was already stopped (Android restart), framework_stop does not call splash_begin: draw the full screen on the first update
        [ -f $W/splash.on ] || splash_begin "" "$1"
        sp_t=$2; [ -n "$sp_t" ] || sp_t=$(L "Starting Android" "正在启动 Android")
        sp_draw "$1" "$sp_t"
        return 0
    fi
    $FBINK -q -P $1 -y -5
}

# Boot complete: release the display bridge and do a full flashing refresh to show the Android home screen
splash_end() {
    rm -f $X/ctl/sleep $W/splash.on
    epd_send FULL
}

# ---- Block progress box at the bottom of the splash (same look as the installer: double frame + drop shadow, small English caps, bold text, a row of cells; progress.sh) ----
# State lives in $W/splash.* (splash_update is called from both veradroid.sh and the background boot_watch process).
# Refresh: only newly filled cells are drawn, text only when it changed; the whole box gets one partial refresh (GL16, no flash). Elapsed time advances at most every 5 s (splash_tick).
sp_geom() {
    type vp_fb_find >/dev/null 2>&1 || return 1
    [ "${VP_W:-0}" -gt 0 ] 2>/dev/null || vp_fb_find "$FBINK" || return 1
    SPM=$(vp_sc 64); SPW=$((VP_W - 2 * SPM)); SPH=$(vp_sc 400); SPY=$((VP_H - SPH - $(vp_sc 60)))
    G_SH=$(vp_sc 9); G_PAD=$(vp_sc 34); G_BX=$((SPM + G_PAD)); G_BARW=$((SPW - G_SH - 2 * G_PAD))
    G_BARY=$((SPY + $(vp_sc 168))); G_BARH=$(vp_sc 56); G_GAP=$(vp_sc 8); G_CW=$(( (G_BARW - G_GAP * (VP_N - 1)) / VP_N ))
    SPTX=$G_BX; SPTW=$((G_BARW - $(vp_sc 230))); SPPX=$((G_BX + G_BARW - $(vp_sc 220))); SPPW=$(vp_sc 220)
    SPI1=$((SPY + $(vp_sc 244))); SPI2=$((SPY + $(vp_sc 296)))
    return 0
}
sp_box() { # pct: draw the whole box (inside splash_begin, no refresh; the full screen is refreshed once at the end)
    sp_geom || return 0
    vp_frame $SPM $SPY $SPW $SPH 1
    vp_t $G_BX $((SPY + $(vp_sc 36))) $(vp_sc 600) $(vp_sc 32) $(vp_sc 22) "$VP_FEN" BLACK WHITE 0 "STARTING ANDROID"
    vp_bar_all 0
    date +%s > $W/splash.t0; echo 0 > $W/splash.cells; : > $W/splash.txt; touch $W/splash.on
    sp_draw "${1:-3}" "$(L "Preparing" "正在准备")" norefresh
}
sp_info() { # Line 1: elapsed time + which app is being optimized; line 2: what to do when it is slow
    e=$(( $(date +%s) - $(cat $W/splash.t0 2>/dev/null || date +%s) ))
    i1="$(L "Elapsed" "已用") $(vp_mmss $e)"
    if [ -f $X/ctl/compile.status ] && grep -q '^state=running' $X/ctl/compile.status 2>/dev/null; then
        cs_i=$(sed -n 's/^index=//p' $X/ctl/compile.status); cs_n=$(sed -n 's/^total=//p' $X/ctl/compile.status); cs_p=$(sed -n 's/^pkg=//p' $X/ctl/compile.status)
        i1="$i1 · $(L "Optimizing apps" "正在优化应用") ${cs_i:-?}/${cs_n:-?} · $cs_p"
    elif [ -s $W/splash.dexopt ]; then
        i1="$i1 · $(cat $W/splash.dexopt)"
    fi
    i2=$(L "First boot (after install / update) optimizes apps and is a bit slower" "第一次开机（刚装好 / 刚更新）要优化应用，会慢一些")
    # The package manager really is checking apps one by one (first boot after install / update; a real PW4 report showed 100+ s here, mistaken for a hang): say how long it takes
    [ -s $W/splash.dexopt ] && i2=$(L "First start after update: checking apps, about 2–3 min. Not frozen" "更新后首次启动正在检查应用，约 2–3 分钟，不是死机")
    [ $e -ge 180 ] && i2=$(L "Slower than usual: probably optimizing apps, please wait. If nothing changes for 10 min, hold the power button to restart the Kobo" "比平常慢：多半在优化应用，再等等；超过 10 分钟没动静就长按电源键重启 Kobo")
}
sp_draw() { # pct text [norefresh]
    sp_geom || return 0
    [ -f $W/splash.on ] || return 0
    pct=$1; [ "$pct" -gt 100 ] 2>/dev/null && pct=100
    old=$(cat $W/splash.cells 2>/dev/null || echo 0); cells=$((pct * VP_N / 100))
    if [ "$cells" -lt "$old" ] 2>/dev/null; then vp_bar_all $cells; else i=$old; while [ $i -lt $cells ]; do vp_cell $i 1; i=$((i + 1)); done; fi
    echo $cells > $W/splash.cells
    sp_info
    new="$pct|$2|$i1|$i2"
    if [ "$new" != "$(cat $W/splash.txt 2>/dev/null)" ]; then
        vp_t $SPTX $((SPY + $(vp_sc 72))) $SPTW $(vp_sc 80) $(vp_sc 54) "$VP_FZB" BLACK WHITE 0 "$2"
        vp_t $SPPX $((SPY + $(vp_sc 60))) $SPPW $(vp_sc 96) $(vp_sc 68) "$VP_FEN" BLACK WHITE 1 "$pct%"
        vp_t $SPTX $SPI1 $G_BARW $(vp_sc 48) $(vp_sc 30) "$VP_FZB" BLACK WHITE 0 "$i1"
        vp_t $SPTX $SPI2 $G_BARW $(vp_sc 70) $(vp_sc 26) "$VP_FZR" BLACK WHITE 0 "$i2"
        printf '%s' "$new" > $W/splash.txt
    fi
    date +%s > $W/splash.last
    [ "${3:-}" = norefresh ] || vp_ref $SPM $SPY $SPW $SPH GL16
    return 0
}
# Called on every boot_watch round: if more than 5 s since the last draw, redraw only the two "elapsed" lines (a small partial refresh)
splash_tick() {
    [ -f $W/splash.on ] && [ -n "$FBINK" ] || return 0
    [ $(( $(date +%s) - $(cat $W/splash.last 2>/dev/null || echo 0) )) -ge 5 ] || return 0
    sp_geom || return 0
    sp_info
    vp_t $SPTX $SPI1 $G_BARW $(vp_sc 48) $(vp_sc 30) "$VP_FZB" BLACK WHITE 0 "$i1"
    vp_t $SPTX $SPI2 $G_BARW $(vp_sc 70) $(vp_sc 26) "$VP_FZR" BLACK WHITE 0 "$i2"
    vp_ref $SPTX $SPI1 $G_BARW $((SPI2 + $(vp_sc 70) - SPI1)) GL16
    date +%s > $W/splash.last
    t_=$(cat $W/splash.txt 2>/dev/null); printf '%s' "${t_%|*|*}|$i1|$i2" > $W/splash.txt
}
