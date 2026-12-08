# Per-app display profiles. host/pw6, host/k49 and host/legacy have identical copies (checked by tests/run-static.sh);
# model differences are only whether each settings.sh has those keys / whether the display bridge accepts those commands: unsupported keys are written but simply unused.
#
# Foreground signal: VeraHome's TaskStackListener (notified by the system on task stack changes; no polling, no dumpsys) sends the command "fg <package>";
#   when the launcher opens an app itself it sends one before startActivity (switched before the app draws its first frame). Launcher / settings = "fg home".
#   Same package sent again, or a different app with identical resulting parameters: do nothing (no SET, display bridge doesn't redraw).
# Files:
#   $VD/boot/appprofiles.conf  built-in recommendations (updated with releases, read-only): "<package>[*] KEY=v;KEY=v  # comment", trailing * = prefix match
#   $SYS/settings.apps         the user's own (next to settings.conf, untouched by upgrades): "<package> KEY=v;KEY=v"; "<package> -" = follow global for everything
#                              (for apps with a built-in recommendation, this is the line when the user picks "follow all"). A user line replaces the built-in line entirely.
#   $X/appprof                 merged table for the launcher (/dev/kfb/appprof in the container): "<package> b|u|ub <spec>" (b built-in, u user, ub user overriding built-in; empty spec = -)
#   $SYS/settings.app          parameters actually in effect for the current foreground app (read last by settings_load; formerly written by cmd.sh appdisp)
# Commands (cmd.sh):
#   fg <pkg>|home              foreground changed
#   appset <pkg>|<spec>        save the user's setting (empty spec = delete the line, back to built-in / global; "-" = follow all); "appset *|" clears everything
APPPROF_RE='^KFB_(CONTRAST|DITHER|FLASH|INVERT|LIGHTF|DARKEN|MODE|SETTLE|HOLD|SMOOTH|PACE|CLEAN|REAGL_MIN|SETTLE2|SCROLLDU|IMG|SCROLLDELAY|SCROLLSTYLE|GCN|NEWWIN|MONO|MAXDEFER|FLIPINPUT|ECLIPSE|DARKCRUSH|HEAVY_FLASH|IMG_DITHER|ANIM_MODE|ANIM_DIR|ANIM_STEPS|ANIM_MIN)=[0-9.]{1,6}$'

appprof_valid_pkg() { case "$1" in ''|*[!A-Za-z0-9._]*) return 1 ;; esac; [ ${#1} -le 200 ]; }

# Filter "K=v;K=v" into settings.app lines (only whitelisted keys with numeric values)
appprof_lines() { printf '%s\n' "$1" | tr ';' '\n' | grep -E "$APPPROF_RE"; }

# Merged table: a user line overrides the built-in line with the same name; built-in prefix lines (com.foo.*) are listed as is, the launcher does prefix matching itself
appprof_publish() {
    set --; for ap_f in "$VD/boot/appprofiles.conf" "$SYS/settings.apps"; do [ -f "$ap_f" ] && set -- "$@" "$ap_f"; done
    [ $# -gt 0 ] || set -- /dev/null
    awk 'FNR == 1 { src = (FILENAME ~ /settings\.apps$/) ? "u" : "b" }
         /^[ \t]*(#|$)/ { next }
         { sub(/[ \t]*#.*/, ""); p = $1; s = $2; if (s == "") s = "-"
           if (src == "u") { u[p] = s; if (!(p in seen)) { seen[p] = 1; ord[++n] = p } }
           else { b[p] = s; if (!(p in seen)) { seen[p] = 1; ord[++n] = p } } }
         END { for (i = 1; i <= n; i++) { p = ord[i]; if (p in u) print p, (p in b ? "ub" : "u"), u[p]; else print p, "b", b[p] } }' \
        "$@" 2>/dev/null > $X/appprof.tmp
    chmod 644 $X/appprof.tmp 2>/dev/null; mv -f $X/appprof.tmp $X/appprof
    # Knobs understood by the "App optimization" page (VeraHome): KEY|title|label=value,... (the page adds "Follow" itself; same key overrides the page's built-in item).
    # Each module writes its own $X/appknobs.d/<module>, merged here into $X/appknobs. The display bridge's is appknobs.d/epd
    # Labels are in the UI language (UI_LANG), read fresh from settings.conf because this also runs from cmd.sh (appset)
    UI_LANG=$(sed -n 's/^UI_LANG=//p' "$SYS/settings.conf" 2>/dev/null | tail -n 1)
    mkdir -p $X/appknobs.d
    printf '%s\n' \
        "KFB_SCROLLSTYLE|$(L 'Scrolling|Follow finger=1,Refresh when stopped=2' '滚动方式|跟手快刷=1,停下再刷=2')" \
        "KFB_SCROLLDELAY|$(L 'Refresh after scrolling|After 0.5 s=500,After 1 s=1000,After 1.5 s=1500,No touch scrolling=0' '滚动后补刷|0.5 秒后=500,1 秒后=1000,1.5 秒后=1500,不用触摸滚动=0')" \
        "KFB_FLIPINPUT|$(L 'Page-count full refresh counts manual page turns only|Yes=1000,No (screen changes count too)=0' '按页全刷只算手动翻页|是=1000,否（画面自己变也算）=0')" \
        "KFB_GCN|$(L 'Timed full refresh for UI ghosting|Off=0,Every 20 refreshes=20,Every 30 refreshes=30,Every 50 refreshes=50' '界面残影定时全刷|关=0,每 20 次刷新=20,每 30 次刷新=30,每 50 次刷新=50')" \
        "KFB_NEWWIN|$(L 'Full refresh on open|Off=0,On=1' '打开时整屏刷新|关=0,开=1')" \
        "KFB_ECLIPSE|$(L 'Native night waveform (Eclipse)|On=1,Off=0' '夜间原生波形（Eclipse）|开=1,关=0')" \
        "KFB_DARKCRUSH|$(L 'Crush dark backgrounds to black|Off=0,Light=24,Standard=36,Strong=48' '暗底压纯黑|关=0,轻=24,标准=36,强=48')" \
        "KFB_HEAVY_FLASH|$(L 'Auto-clear ghosting after large images|On=1,Off=0' '大图后自动清残影|开=1,关=0')" \
        "KFB_IMG_DITHER|$(L 'Smart dithering for illustrations|On=1,Off=0' '插图智能抖动|开=1,关=0')" \
        "KFB_MONO|$(L 'Crisp black and white in fast refresh|Off=0,On=128' '快刷黑白分明|关=0,开=128')" \
        "KFB_MAXDEFER|$(L 'Max frame wait|0.6 s=600,1.2 s=1200,No limit=0' '画面最长等待|0.6 秒=600,1.2 秒=1200,不限=0')" > $X/appknobs.d/epd.tmp 2>/dev/null \
        && mv -f $X/appknobs.d/epd.tmp $X/appknobs.d/epd
    cat $X/appknobs.d/* 2>/dev/null | grep -v '^[[:space:]]*$' > $X/appknobs.tmp; chmod 644 $X/appknobs.tmp 2>/dev/null; mv -f $X/appknobs.tmp $X/appknobs
    # Packages that need a display density change (built-in rules with DENSITY, may end in *): the launcher waits for the host to switch density before opening them (/dev/kfb/density.apps)
    awk '/^[ \t]*(#|$)/ { next } { sub(/[ \t]*#.*/, "") } $2 ~ /(^|;)DENSITY=/ { print $1 }' "$VD/boot/appprofiles.conf" > $X/density.apps.tmp 2>/dev/null
    chmod 644 $X/density.apps.tmp 2>/dev/null; mv -f $X/density.apps.tmp $X/density.apps
}

# The spec this package should use now (empty if none): user exact match > built-in exact match > built-in prefix match (longest prefix)
appprof_spec() {
    [ -s $X/appprof ] || appprof_publish
    awk -v p="$1" '
        $1 == p { s = $3; exit }
        $1 ~ /\*$/ { pre = substr($1, 1, length($1) - 1); if (index(p, pre) == 1 && length(pre) > best) { best = length(pre); s = $3 } }
        END { if (s != "-") print s }' $X/appprof 2>/dev/null
}

# Where this package's effective line comes from: b built-in / u, ub user / empty = none (prefix lines are all built-in)
appprof_src() {
    awk -v p="$1" '
        $1 == p { s = $2; exit }
        $1 ~ /\*$/ { pre = substr($1, 1, length($1) - 1); if (index(p, pre) == 1 && length(pre) > best) { best = length(pre); s = $2 } }
        END { print s }' $X/appprof 2>/dev/null
}

# Tell the launcher this fg has been handled (density already switched): when opening an app needing a density change, the launcher waits for this line before startActivity (AppProf.launching)
appprof_ack() { echo "$1" > $X/density.fg.tmp 2>/dev/null && chmod 644 $X/density.fg.tmp && mv -f $X/density.fg.tmp $X/density.fg; }

appprof_fg() {
    ap_pkg=$1
    [ "$ap_pkg" = com.veradroid.home ] && ap_pkg=home
    [ "$ap_pkg" = home ] || appprof_valid_pkg "$ap_pkg" || return 0
    # Same package: display parameters unchanged; still re-check density (returning to Kindle restores the default, so reopening the same app after thaw must switch back; no-op if unchanged)
    [ "$ap_pkg" = "$(cat $W/appprof.pkg 2>/dev/null)" ] && { appprof_density_fg "$ap_pkg"; appprof_ack "$ap_pkg"; return 0; }
    echo "$ap_pkg" > $W/appprof.pkg
    # Switch density first (the app must get the new configuration before drawing its first frame); independent of the display bridge parameters below, still checked even when "same as before"
    appprof_density_fg "$ap_pkg"
    appprof_ack "$ap_pkg"
    ap_spec=; [ "$ap_pkg" = home ] || ap_spec=$(appprof_spec "$ap_pkg")
    ap_new=$(appprof_lines "$ap_spec")
    # The user explicitly chose "no full refresh" globally (KFB_FLASH=0 in settings.conf): built-in recommendations must not turn page-count full refresh back on for them (0.96 user report: "black full-screen flashes after update").
    # Settings the user saved for this app themselves (u / ub) still apply.
    if [ -n "$ap_new" ] && grep -qx 'KFB_FLASH=0' "$SYS/settings.conf" 2>/dev/null && [ "$(appprof_src "$ap_pkg")" = b ]; then
        ap_new=$(printf '%s\n' "$ap_new" | grep -v '^KFB_FLASH=')
    fi
    ap_old=$(cat $SYS/settings.app 2>/dev/null)
    if [ "$ap_new" = "$ap_old" ]; then
        # Unchanged parameters still count as a window change: with KFB_NEWWIN=1 the new app's first screen still flashes once; the page-count switch (FLIPCOUNT) still changes between launcher and apps
        settings_load 2>/dev/null || true
        if [ "$ap_pkg" = home ]; then ap_msg="FLIPCOUNT 0
COLORBOOST ${KFB_COLORBOOST_HOME:-35}"; else ap_msg="FLIPCOUNT 1
COLORBOOST ${KFB_COLORBOOST:-0}"; fi
        if [ "${KFB_NEWWIN:-0}" = 1 ]; then
            ap_msg="$ap_msg
NEWWIN"
        fi
        if [ -p $X/epd.fifo ] && alive $W/epd.pid; then
            if type vd_timeout >/dev/null 2>&1; then vd_timeout 3 sh -c 'printf "%s\n" "$1" > "$2"' sh "$ap_msg" $X/epd.fifo
            else printf '%s\n' "$ap_msg" > $X/epd.fifo; fi
        fi
        t "app display $ap_pkg: same as before (${ap_spec:-global})"; return 0
    fi
    if [ -n "$ap_new" ]; then printf '%s\n' "$ap_new" > $SYS/settings.app.tmp && mv -f $SYS/settings.app.tmp $SYS/settings.app; else rm -f $SYS/settings.app; fi
    ap_newpkg=1; appprof_send; ap_newpkg=0
    t "app display $ap_pkg: ${ap_spec:-global}"
}

# Send settings.app (already written) to the display bridge
# Written to the FIFO in one go (one open, one batch of commands; previously each epd_send forked a process check, adding ~100 ms on app switches)
appprof_send() {
    settings_load 2>/dev/null || true
    [ -p $X/epd.fifo ] && alive $W/epd.pid || return 0
    ap_msg=$({ echo "SET $KFB_CONTRAST $KFB_DITHER $KFB_FLASH $KFB_INVERT $KFB_MODE $KFB_SETTLE ${KFB_LIGHTF:-0} ${KFB_DARKEN:-0}"
      echo "ANIM $KFB_ANIM_MODE $KFB_ANIM_DIR $KFB_ANIM_STEPS $KFB_ANIM_MIN"
      echo "HOLD ${KFB_HOLD:-70}"
      # Don't count pages while the launcher is in front (launcher paging / tab switching isn't book page turning; no need for page-count full refresh)
      [ -n "$ap_pkg" ] && { [ "$ap_pkg" = home ] && echo "FLIPCOUNT 0" || echo "FLIPCOUNT 1"; }
      # Color saturation: the launcher's large flat color areas need a bit more (configurable); regular apps / readers stay as is
      if [ "$ap_pkg" = home ]; then echo "COLORBOOST ${KFB_COLORBOOST_HOME:-35}"; else echo "COLORBOOST ${KFB_COLORBOOST:-0}"; fi
      # Foreground app changed (KFB_NEWWIN=1, per the new app's settings): flash the new app's first screen once
      [ "${KFB_NEWWIN:-0}" = 1 ] && [ "$ap_newpkg" = 1 ] && echo NEWWIN
      # The legacy display bridge has no PACE/CLEAN/REAGL/SETTLE2/SCROLLDU/IMG: its settings.sh doesn't define epd_send_smooth, so these aren't sent
      if type epd_send_smooth >/dev/null 2>&1; then
          echo "PACE ${KFB_PACE:-0}"; echo "CLEAN ${KFB_CLEAN:-0}"; echo "REAGL ${KFB_REAGL_MIN:-35}"
          echo "SETTLE2 ${KFB_SETTLE2:-40}"; echo "SCROLLDU ${KFB_SCROLLDU:-0}"; echo "IMG ${KFB_IMG:-0}"
          echo "SCROLLDELAY ${KFB_SCROLLDELAY:-500}"; echo "SCROLLSTYLE ${KFB_SCROLLSTYLE:-1}"; echo "GCN ${KFB_GCN:-0}"; echo "MONO ${KFB_MONO:-0}"; echo "MAXDEFER ${KFB_MAXDEFER:-1200}"; echo "FLIPINPUT ${KFB_FLIPINPUT:-1000}"
          echo "ECLIPSE ${KFB_ECLIPSE:-1}"; echo "DARKCRUSH ${KFB_DARKCRUSH:-36}"; echo "HEAVYFLASH ${KFB_HEAVY_FLASH:-1}"; echo "IMGDITHER ${KFB_IMG_DITHER:-1}"
      elif type epd_scroll_lines >/dev/null 2>&1; then
          epd_scroll_lines      # legacy: its display bridge also accepts these touch-scroll lines (SCROLLWFM a2 / du only it has)
      fi; })
    # If the display bridge exits between the check above and this write, opening the FIFO would wait forever for a reader: limit to 3 s like epd_send (vd_timeout, common.sh),
    # so the command listener (fg / appset) doesn't hang. Older hosts without vd_timeout still write directly.
    if type vd_timeout >/dev/null 2>&1; then vd_timeout 3 sh -c 'printf "%s\n" "$1" > "$2"' sh "$ap_msg" $X/epd.fifo
    else printf '%s\n' "$ap_msg" > $X/epd.fifo; fi
}

appprof_set() {
    ap_p=${1%%|*}; ap_s=${1#*|}; [ "$ap_s" = "$1" ] && ap_s=
    touch $SYS/settings.apps
    if [ "$ap_p" = '*' ]; then : > $SYS/settings.apps.tmp
    else
        appprof_valid_pkg "$ap_p" || return 0
        awk -v p="$ap_p" '$1 != p' $SYS/settings.apps > $SYS/settings.apps.tmp 2>/dev/null
        if [ "$ap_s" = - ]; then echo "$ap_p -" >> $SYS/settings.apps.tmp
        elif [ -n "$ap_s" ]; then
            ap_c=$(appprof_lines "$ap_s" | tr '\n' ';'); ap_c=${ap_c%;}
            echo "$ap_p ${ap_c:--}" >> $SYS/settings.apps.tmp
        fi
    fi
    mv -f $SYS/settings.apps.tmp $SYS/settings.apps
    appprof_publish
    # It's the app currently in front: apply right away (no need to wait for the next switch)
    ap_cur=$(cat $W/appprof.pkg 2>/dev/null); rm -f $W/appprof.pkg
    [ -n "$ap_cur" ] && appprof_fg "$ap_cur"
    t "app display saved: $ap_p ${ap_s:-(default)}"
}

# At startup: publish the merged table; settings.app left over from the last app isn't carried into the new session (the launcher is in front at boot)
appprof_init() { rm -f $SYS/settings.app $W/appprof.pkg; appprof_density_boot; appprof_publish; }

# ---- Display density: DENSITY=auto1080 | <number> in rules (only the built-in table appprofiles.conf; user settings can't store this key) ----
# Duokan (com.duokan.reader / com.duokan.einkreader) sets its reading page density itself to 320 x screen width / 1080 (PW6 1272 -> 376) while the system is 300:
# text is drawn at 376 but laid out at 300, so text on the right and bottom runs off screen. While it is in front, temporarily switch the system density to the same value (auto1080); restore the default when it leaves.
# Implementation: service call window in the container (IWindowManager, native binary, ~50 ms; wm density starts app_process, ~1 s)
#   12 = setForcedDisplayDensityForUser(display, density, user)   13 = clearForcedDisplayDensityForUser(display, user)
#   10 = getInitialDisplayDensity(display)                         6 = getInitialDisplaySize(display, out Point)
# The system stores the forced density in Settings.Secure display_density_forced (/data/system/users/0/settings_secure.xml), which survives reboot:
# before boot (appprof_density_boot, before the container starts) and after stop (stop.sh) it is wiped from the file -- a leftover 376 would change every other app.
# $W/density.cur = forced density currently in effect (empty / missing = default); only called when the value actually changes (at most one density change per foreground change).
APPPROF_DENSITY_SETTINGS="$SYS/data/system/users/0/settings_secure.xml"

# DENSITY value for this package in the built-in table (exact match > longest prefix), empty if none
appprof_density_rule() {
    awk -v p="$1" '/^[ \t]*(#|$)/ { next }
        { sub(/[ \t]*#.*/, ""); k = $1; d = ""; n = split($2, a, ";")
          for (i = 1; i <= n; i++) if (a[i] ~ /^DENSITY=/) d = substr(a[i], 9)
          if (k == p) { ex = d; hit = 1 }
          else if (k ~ /\*$/) { pre = substr(k, 1, length(k) - 1); if (index(p, pre) == 1 && length(pre) > best) { best = length(pre); pd = d } } }
        END { print (hit ? ex : pd) }' "$VD/boot/appprofiles.conf" 2>/dev/null
}

# service call reply "Result: Parcel(00000000 00000001 000004f8 000006a0 '....')" -> each word in decimal (without the leading exception code)
appprof_parcel_words() { sed -n 's/^Result: Parcel(\([0-9a-f ]*\).*/\1/p' | awk '{ for (i = 2; i <= NF; i++) print $i }' | while read -r w; do echo $((0x$w)); done; }
appprof_wm() { type vd_in >/dev/null 2>&1 || return 1; ad_in=$(vd_in) || return 1; vd_timeout 3 $ad_in /system/bin/service call window "$@" 2>/dev/null; }   # Android not running: do nothing

# Density this package needs (number); empty = default. auto1080 = 320 x screen width / 1080, truncated (screen width = Android's initial display width, computed once after boot)
appprof_density_want() {
    ad_r=; [ "$1" = home ] || ad_r=$(appprof_density_rule "$1")
    case "$ad_r" in
        auto1080)
            ad_w=$(cat $W/density.width 2>/dev/null)
            if [ -z "$ad_w" ]; then
                ad_w=$(appprof_wm 6 i32 0 | appprof_parcel_words | sed -n 2p)   # 1 = Point non-null, followed by x y
                case "$ad_w" in ''|*[!0-9]*) return 0 ;; esac
                [ "$ad_w" -ge 400 ] 2>/dev/null || return 0
                echo "$ad_w" > $W/density.width
            fi
            ad_n=$(( 320 * ad_w / 1080 )) ;;   # truncated: that's how Duokan computes it (on PW6 376 fits exactly; 377 leaves a 3-4 px black border on the right / bottom)
        ''|*[!0-9]*) return 0 ;;
        *) ad_n=$ad_r ;;
    esac
    [ "$ad_n" -ge 100 ] && [ "$ad_n" -le 640 ] 2>/dev/null || return 0
    # Same as the system's original density: no need to force
    ad_i=$(cat $W/density.initial 2>/dev/null)
    if [ -z "$ad_i" ]; then ad_i=$(appprof_wm 10 i32 0 | appprof_parcel_words | head -n 1); case "$ad_i" in ''|*[!0-9]*) ad_i= ;; *) echo "$ad_i" > $W/density.initial ;; esac; fi
    [ "$ad_n" = "$ad_i" ] && return 0
    echo "$ad_n"
}

# On a density change the foreground app (and its other pages in the background) must be recreated. When opening an app / returning from "Switch apps", the launcher sends fg first, waits for the host to switch density (density.fg),
# then calls startActivity / moveTaskToFront, so the app is built directly at the new density without an extra recreate; the display bridge's LAUNCH hides the solid-color starting window.
# The launcher (VeraHome HomeActivity) handles density changes itself without recreating (it used to recreate every time, showing a black background and a half-drawn, oversized frame).
# Set the forced density to $1 (empty = restore default); do nothing if unchanged
appprof_density_set() {
    ad_cur=$(cat $W/density.cur 2>/dev/null)
    [ "$1" = "$ad_cur" ] && return 0
    if [ -n "$1" ]; then appprof_wm 12 i32 0 i32 "$1" i32 0 | grep -q '^Result: Parcel(00000000 ' || { t "density: setting $1 failed"; return 1; }
    else appprof_wm 13 i32 0 i32 0 | grep -q '^Result: Parcel(00000000 ' || { t "density: reset failed"; rm -f $W/density.cur; return 1; }; fi
    if [ -n "$1" ]; then echo "$1" > $W/density.cur; else rm -f $W/density.cur; fi
    t "density: ${1:-default}${ad_cur:+ (was $ad_cur)}"
}

appprof_density_fg() { appprof_density_set "$(appprof_density_want "$1")"; }

# Return to Kindle (before freezing, the display bridge is already blocked by ctl/sleep): restore default. After thaw, the launcher sends fg when opening the app in ctl/app / going home, and density switches per that app.
appprof_density_reset() { [ -s $W/density.cur ] && appprof_density_set ""; return 0; }

# Wipe the forced density from the system settings file (while Android isn't running: before boot, after stop). Atomic replace, keeping owner / mode; AtomicFile's .bak is handled too
appprof_density_scrub() {
    rm -f $W/density.cur $W/density.width $W/density.initial
    for ad_f in "$APPPROF_DENSITY_SETTINGS" "$APPPROF_DENSITY_SETTINGS.bak"; do
        [ -f "$ad_f" ] && grep -q 'name="display_density_forced" value="[0-9]' "$ad_f" 2>/dev/null || continue
        # The owner (system 1000:1000) must be kept: system_server can't read a root-owned 600 file, and all Secure settings would be treated as empty.
        # Older models' busybox may lack stat: use ls -ln; if that fails too, write back in place (same inode, owner / mode unchanged)
        ad_o=$(stat -c '%u:%g' "$ad_f" 2>/dev/null) || ad_o=; ad_m=$(stat -c '%a' "$ad_f" 2>/dev/null) || ad_m=
        [ -n "$ad_o" ] || ad_o=$(ls -ln "$ad_f" 2>/dev/null | awk '$3 ~ /^[0-9]+$/ && $4 ~ /^[0-9]+$/ { print $3 ":" $4 }')
        if sed 's/\(name="display_density_forced" value="\)[0-9]*"/\1"/' "$ad_f" > "$ad_f.vdtmp" && [ -s "$ad_f.vdtmp" ] &&
           if [ -n "$ad_o" ]; then chown "$ad_o" "$ad_f.vdtmp" && chmod "${ad_m:-600}" "$ad_f.vdtmp" && mv -f "$ad_f.vdtmp" "$ad_f"
           else cat "$ad_f.vdtmp" > "$ad_f" && rm -f "$ad_f.vdtmp"; fi; then
            t "density: removed a saved forced density from ${ad_f##*/}"
        else rm -f "$ad_f.vdtmp"; t "density: could not clean ${ad_f##*/}"; fi
    done
    return 0
}
appprof_density_boot() { appprof_density_scrub; }
