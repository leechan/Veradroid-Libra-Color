# Screensaver picker (VeraHome's ScreensaverActivity, docs/host-settings.md section 10).
# The choice is a small file in Android storage (written by the launcher, read by the host each time the screensaver starts):
#   $SYS/data/media/0/Screensaver/.vd-saver   (/sdcard/Screensaver/.vd-saver in Android)
#     mode=kindle   use the Kindle's built-in screensaver images (default)
#     mode=rotate   rotate through all user images (veradroid/screensaver/ and Android's Screensaver/)
#     mode=one      use one image: file=sd/<name> (Android's Screensaver/) or file=vd/<name> (the Kindle's veradroid/screensaver/)
# No file = the old behaviour (rotate user images if any, otherwise the Kindle's own), unchanged for existing users.
SAVER_SEL=$SYS/data/media/0/Screensaver/.vd-saver

# Bundled default screensaver images: kept in host/kobo/screensaver/ for releases, copied by build-release to $VD/screensaver/default-*.
# They are listed as normal images on the screensaver settings page (one can be picked alone); mode=default picks randomly from this set.
# The fallback (no other usable image) uses the same set, so only the default-* prefix counts; images imported by the user are not included.
saver_default_list() {
    for f in "$VD"/screensaver/default-*; do
        [ -f "$f" ] && [ ! -L "$f" ] || continue
        case "${f##*.}" in
            png|PNG|jpg|JPG|jpeg|JPEG|bmp|BMP|gif|GIF|webp|WEBP) echo "$f" ;;
        esac
    done
}
# Read the choice: sets smode (kindle / rotate / one / empty = old behaviour) and sone (host path of the single image)
saver_choice() {
    smode=; sone=
    [ -f "$SAVER_SEL" ] && [ ! -L "$SAVER_SEL" ] || return 0
    smode=$(sed -n 's/^mode=\([a-z]*\)$/\1/p' "$SAVER_SEL" | tail -n 1)
    case "$smode" in default|kindle|rotate|one|wall) ;; *) smode= ; return 0 ;; esac
    [ "$smode" = one ] || return 0
    sf=$(sed -n 's/^file=\(.*\)$/\1/p' "$SAVER_SEL" | tail -n 1)
    sname=${sf#*/}
    case "$sname" in ''|*/*|.*) smode=rotate; return 0 ;; esac          # File names only, no paths (reject .. and the like)
    case "$sf" in
        sd/*) sone="$SYS/data/media/0/Screensaver/$sname" ;;
        vd/*) sone="$VD/screensaver/$sname" ;;
    esac
    [ -n "$sone" ] && [ -f "$sone" ] && [ ! -L "$sone" ] || { sone=; smode=rotate; }   # That image was deleted: fall back to rotate
    return 0
}
# Show the launcher the images in veradroid/screensaver/ (Android cannot see the Kindle's veradroid folder): copy them temporarily to $X/saver/ (tmpfs, /dev/kfb/saver/ in Android),
# plus one of the Kindle's built-in screensaver images as the "Kindle built-in" preview. saver done removes them when the page closes. At most 8 MB each, 60 images.
saver_cmd() {
    case "$1" in
    list)
        # The launcher writes .vd-cache / the choice file into this dir; root may have created it 0755 (conversion then fails with EACCES)
        mkdir -p "$SYS/data/media/0/Screensaver" 2>/dev/null
        chmod 777 "$SYS/data/media/0/Screensaver" 2>/dev/null
        rm -rf $X/saver; mkdir -p $X/saver.tmp || return 0
        n=0
        for f in "$VD"/screensaver/*.[pP][nN][gG] "$VD"/screensaver/*.[jJ][pP][gG] "$VD"/screensaver/*.[jJ][pP][eE][gG] \
                 "$VD"/screensaver/*.[bB][mM][pP] "$VD"/screensaver/*.[gG][iI][fF] "$VD"/screensaver/*.[wW][eE][bB][pP]; do
            [ -f "$f" ] && [ ! -L "$f" ] || continue
            case "$f" in */default.png|*/default.PNG) continue ;; esac
            [ "$(wc -c < "$f")" -le 33554432 ] || continue
            cp "$f" $X/saver.tmp/ 2>/dev/null && n=$((n + 1))
            [ $n -ge 60 ] && break
        done
        for d in /mnt/onboard/.kobo/screensaver /mnt/onboard/.adds/koreader/screensaver; do
            [ -d "$d" ] || continue
            for f in "$d"/*.[pP][nN][gG] "$d"/*.[jJ][pP][gG] "$d"/*.[jJ][pP][eE][gG] "$d"/*.[bB][mM][pP] "$d"/*.[gG][iI][fF]; do
                [ -f "$f" ] && [ ! -L "$f" ] && { cp "$f" "$X/saver.tmp/.kindle-preview.png"; break 2; }
            done
        done
        # Built-in default screensaver: thumbnail for the launcher (the first bundled image)
        dflt=$(saver_default_list | head -n 1)
        [ -n "$dflt" ] && cp "$dflt" "$X/saver.tmp/.default-preview.png" 2>/dev/null || true
        if [ -x "$FBINK" ]; then
            eval "$("$FBINK" -e 2>/dev/null)" 2>/dev/null || true
            [ -n "${viewWidth:-}" ] && [ -n "${viewHeight:-}" ] && echo "$viewWidth $viewHeight" > "$X/saver.tmp/.panel"
        fi
        chmod 755 "$X/saver.tmp"; chmod 644 "$X/saver.tmp"/* "$X/saver.tmp/.kindle-preview.png" "$X/saver.tmp/.default-preview.png" "$X/saver.tmp/.panel" 2>/dev/null
        # The launcher writes the reason here when conversion fails (SaverImage.convert); log it for troubleshooting
        if [ -f "$X/ctl/saver-error" ]; then
            t "screensaver: convert failed: $(cat "$X/ctl/saver-error" 2>/dev/null)"
            rm -f "$X/ctl/saver-error" 2>/dev/null
        fi
        mv "$X/saver.tmp" "$X/saver"; : > "$X/ctl/saver.listed"
        t "screensaver: exported $n image(s) from screensaver dir for picker" ;;
    done) rm -rf $X/saver $X/saver.tmp $X/ctl/saver.listed ;;
    esac
}

# Bundled default screensaver images: already in screensaver/ on a fresh install; upgrading users get them from seed/screensaver/.
# Each file name is seeded only once (recorded in state/saver-seeded.list), so defaults the user deleted are not added back.
saver_seed_defaults() {
    src=$VD/seed/screensaver
    [ -d "$src" ] || return 0
    mkdir -p "$VD/screensaver" "$VD/state" 2>/dev/null || true
    list=$VD/state/saver-seeded.list
    touch "$list" 2>/dev/null || true
    for f in "$src"/*; do
        [ -f "$f" ] && [ ! -L "$f" ] || continue
        name=${f##*/}
        grep -qxF "$name" "$list" 2>/dev/null && continue
        if [ ! -f "$VD/screensaver/$name" ]; then
            cp "$f" "$VD/screensaver/$name" 2>/dev/null || continue
            chmod 644 "$VD/screensaver/$name" 2>/dev/null || true
            t "screensaver: seeded $name"
        fi
        echo "$name" >> "$list"
    done
    return 0
}

# Screensaver default changed to "random": only on the first upgrade turn mode=default / missing into rotate; afterwards respect the user's choice.
saver_migrate_rotate() {
    [ -f "$VD/state/saver-rotate.done" ] && return 0
    cur=
    [ -f "$SAVER_SEL" ] && cur=$(sed -n 's/^mode=//p' "$SAVER_SEL" 2>/dev/null | tail -n 1)
    if [ ! -f "$SAVER_SEL" ] || [ -z "$cur" ] || [ "$cur" = default ]; then
        mkdir -p "$(dirname "$SAVER_SEL")" 2>/dev/null || true
        # When the host creates this dir as root it is 0755: the launcher then gets Permission denied writing .vd-cache / the choice file
        chmod 777 "$(dirname "$SAVER_SEL")" 2>/dev/null || true
        printf 'mode=rotate\n' > "$SAVER_SEL" 2>/dev/null || true
        chmod 644 "$SAVER_SEL" 2>/dev/null || true
        t "screensaver: default mode -> rotate"
    fi
    mkdir -p "$VD/state" 2>/dev/null || true
    : > "$VD/state/saver-rotate.done" 2>/dev/null || true
    return 0
}
