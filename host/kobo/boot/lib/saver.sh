# 屏保挑选（VeraHome 的 ScreensaverActivity，docs/host-settings.md 第 10 节）。
# 选择存在 Android 存储里的一个小文件（桌面写，宿主在每次进屏保时读）：
#   $SYS/data/media/0/Screensaver/.vd-saver   （Android 里 /sdcard/Screensaver/.vd-saver）
#     mode=kindle   用 Kindle 自带的屏保图（默认）
#     mode=rotate   轮换用户的全部图片（veradroid/screensaver/ 和 Android 的 Screensaver/）
#     mode=one      只用一张：file=sd/<文件名>（Android 的 Screensaver/）或 file=vd/<文件名>（Kindle 的 veradroid/screensaver/）
# 没有这个文件 = 以前的做法（有用户图就轮换，没有就用 Kindle 自带的），老用户行为不变。
SAVER_SEL=$SYS/data/media/0/Screensaver/.vd-saver

# 随包的默认屏保图：发版时放在 host/kobo/screensaver/，build-release 复制成 $VD/screensaver/default-*。
# 它们在屏保设置页里作为普通图片列出（可以单独指定一张），mode=default 时也是这一组随机。
# 兜底（没有其它可用图）同样用这一组，所以只认 default-* 这个前缀，用户自己导入的图不参与。
saver_default_list() {
    for f in "$VD"/screensaver/default-*; do
        [ -f "$f" ] && [ ! -L "$f" ] || continue
        case "${f##*.}" in
            png|PNG|jpg|JPG|jpeg|JPEG|bmp|BMP|gif|GIF|webp|WEBP) echo "$f" ;;
        esac
    done
}
# 读选择：设 smode（kindle / rotate / one / 空=旧做法）和 sone（一张图的宿主路径）
saver_choice() {
    smode=; sone=
    [ -f "$SAVER_SEL" ] && [ ! -L "$SAVER_SEL" ] || return 0
    smode=$(sed -n 's/^mode=\([a-z]*\)$/\1/p' "$SAVER_SEL" | tail -n 1)
    case "$smode" in default|kindle|rotate|one|wall) ;; *) smode= ; return 0 ;; esac
    [ "$smode" = one ] || return 0
    sf=$(sed -n 's/^file=\(.*\)$/\1/p' "$SAVER_SEL" | tail -n 1)
    sname=${sf#*/}
    case "$sname" in ''|*/*|.*) smode=rotate; return 0 ;; esac          # 只认文件名，不认路径（.. 之类一律不要）
    case "$sf" in
        sd/*) sone="$SYS/data/media/0/Screensaver/$sname" ;;
        vd/*) sone="$VD/screensaver/$sname" ;;
    esac
    [ -n "$sone" ] && [ -f "$sone" ] && [ ! -L "$sone" ] || { sone=; smode=rotate; }   # 那张图被删了：退回轮换
    return 0
}
# 给桌面看 veradroid/screensaver/ 里的图（Android 看不到 Kindle 的 veradroid 文件夹）：临时拷到 $X/saver/（tmpfs，Android 里 /dev/kfb/saver/），
# 另拷一张 Kindle 自带的屏保图当“Kindle 自带”的预览。页面关掉时 saver done 删掉。每张不超过 8 MB，最多 60 张。
saver_cmd() {
    case "$1" in
    list)
        # 桌面要把 .vd-cache / 选择文件写进这个目录；它可能被 root 以 0755 建出来（转换会 EACCES）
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
        # 自带的默认屏保：给桌面当缩略图（用随包图里的第一张）
        dflt=$(saver_default_list | head -n 1)
        [ -n "$dflt" ] && cp "$dflt" "$X/saver.tmp/.default-preview.png" 2>/dev/null || true
        if [ -x "$FBINK" ]; then
            eval "$("$FBINK" -e 2>/dev/null)" 2>/dev/null || true
            [ -n "${viewWidth:-}" ] && [ -n "${viewHeight:-}" ] && echo "$viewWidth $viewHeight" > "$X/saver.tmp/.panel"
        fi
        chmod 755 "$X/saver.tmp"; chmod 644 "$X/saver.tmp"/* "$X/saver.tmp/.kindle-preview.png" "$X/saver.tmp/.default-preview.png" "$X/saver.tmp/.panel" 2>/dev/null
        # 桌面转换失败时会把原因写到这里（SaverImage.convert），记进日志方便排查
        if [ -f "$X/ctl/saver-error" ]; then
            t "screensaver: convert failed: $(cat "$X/ctl/saver-error" 2>/dev/null)"
            rm -f "$X/ctl/saver-error" 2>/dev/null
        fi
        mv "$X/saver.tmp" "$X/saver"; : > "$X/ctl/saver.listed"
        t "screensaver: exported $n image(s) from screensaver dir for picker" ;;
    done) rm -rf $X/saver $X/saver.tmp $X/ctl/saver.listed ;;
    esac
}

# 随包的默认屏保图：新装时已在 screensaver/；升级用户靠 seed/screensaver/ 补。
# 每个文件名只补一次（记在 state/saver-seeded.list），用户自己删掉的默认图不会再被加回来。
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

# 屏保默认改成“随机”：只在第一次升级时把 mode=default / 缺失 改成 rotate，之后尊重用户自己的选择。
saver_migrate_rotate() {
    [ -f "$VD/state/saver-rotate.done" ] && return 0
    cur=
    [ -f "$SAVER_SEL" ] && cur=$(sed -n 's/^mode=//p' "$SAVER_SEL" 2>/dev/null | tail -n 1)
    if [ ! -f "$SAVER_SEL" ] || [ -z "$cur" ] || [ "$cur" = default ]; then
        mkdir -p "$(dirname "$SAVER_SEL")" 2>/dev/null || true
        # 宿主以 root 建这个目录时是 0755：桌面往里写 .vd-cache / 选择文件会 Permission denied
        chmod 777 "$(dirname "$SAVER_SEL")" 2>/dev/null || true
        printf 'mode=rotate\n' > "$SAVER_SEL" 2>/dev/null || true
        chmod 644 "$SAVER_SEL" 2>/dev/null || true
        t "screensaver: default mode -> rotate"
    fi
    mkdir -p "$VD/state" 2>/dev/null || true
    : > "$VD/state/saver-rotate.done" 2>/dev/null || true
    return 0
}
