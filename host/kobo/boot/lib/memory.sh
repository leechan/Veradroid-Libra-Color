# SPDX-License-Identifier: GPL-3.0-or-later
# Memory, zram, ART heap, VM tuning, readahead, and loop page-cache deduplication for Kobo (512 MB RAM).

overcommit_on() {
    [ -f "$W/overcommit.state" ] || cat /proc/sys/vm/overcommit_memory > "$W/overcommit.state"
    echo 1 > /proc/sys/vm/overcommit_memory && t "memory: overcommit_memory=1"
}

overcommit_restore() {
    [ -f "$W/overcommit.state" ] || return 0
    cat "$W/overcommit.state" > /proc/sys/vm/overcommit_memory 2>/dev/null || true
    rm -f "$W/overcommit.state"
}

heap_values() {
    echo "${HEAP_GROWTH:-128m} ${HEAP_SIZE:-192m}"
}

heap_fix() {
    f=$R/system/build.prop
    [ -f "$f" ] || return 0
    _prop() {
        k=$1; v=$2
        ve=$(printf '%s' "$v" | sed 's/[&|\\]/\\&/g')
        if grep -q "^$k=" "$f"; then sed -i "s|^$k=.*|$k=$ve|" "$f"
        else echo "$k=$v" >> "$f"; fi
    }
    set -- $(heap_values); hg=$1; hs=$2
    _prop dalvik.vm.heapstartsize "${HEAP_START:-8m}"
    _prop dalvik.vm.heapgrowthlimit "$hg"
    _prop dalvik.vm.heapsize "$hs"
    _prop dalvik.vm.heapminfree "${HEAP_MINFREE:-2m}"
    _prop dalvik.vm.heapmaxfree "${HEAP_MAXFREE:-8m}"
    _prop dalvik.vm.heaptargetutilization "${HEAP_TARGET_UTIL:-0.75}"
    if [ -n "${DALVIK_GCTYPE:-}" ]; then
        _prop dalvik.vm.gctype "$DALVIK_GCTYPE"
    else
        sed -i '/^dalvik\.vm\.gctype=/d' "$f" 2>/dev/null || true
    fi
    _prop ro.config.low_ram true
    _prop ro.config.max_starting_bg "${MAX_STARTING_BG:-2}"
    _prop ro.sys.fw.bg_apps_limit "${PROC_LIMIT:-2}"
    # 慢 CPU 机型：把 ANR 判定时间放大（默认 4 倍：输入 20 秒、前台广播 40 秒、前台服务 80 秒）。
    # 微信读书排版/分词、多看墨水屏渲染偶尔超过 15 秒只是“慢”，不是真死；以前会被判 ANR 直接杀掉再重启，
    # 看起来就是“卡死后回到首页 / 闪退”。倍数只影响“等多久才判死”，不改变速度。
    _prop ro.hw_timeout_multiplier "${HW_TIMEOUT_MULTIPLIER:-4}"
    _prop persist.sys.strictmode.disable true
    # 省电 / 省 IO 的 AOSP 开关（都不改界面和功能）：
    _prop ro.config.nocheckin 1                 # 不跑 checkin 上报
    _prop debug.sf.nobootanimation 1            # 开机动画由宿主 splash 负责，省掉 SF 的动画
    _prop ro.logd.size 256K                     # 限制内核 logd 环形缓冲（减少常驻内存与写入）
    _prop ro.logd.size.stats 256K
    _prop persist.sys.disable_rescue true       # 关掉 rescue party 的反复重启/清数据保护
    _prop ro.product.model "VeraDroid on ${MODEL_NAME:-Kobo}"
    _prop ro.product.board "${MODEL_ID:-libra2}"
    _prop ro.config.low_ram "${ANDROID_LOW_RAM:-true}"
    # dex2oat 线程数固定在系统属性里，开机前由安装器/守护进程读取（installer 运行中再 setprop
    # 对已开始的 dex2oat 无效：2026-12-16 微信读书全新安装后 speed 仍在 291s）。
    # 1 GB 双核给 2 线程；512 MB / 单核保持 1，避免内存峰值和前台争抢。
    _dt_cpus=$(ls -d /sys/devices/system/cpu/cpu[0-9]* 2>/dev/null | wc -l | tr -d ' ')
    _dt_mt=$(awk '/^MemTotal:/{print $2}' /proc/meminfo 2>/dev/null)
    _dt=1
    [ "${_dt_cpus:-0}" -ge 2 ] && [ "${_dt_mt:-0}" -ge 850000 ] && _dt=2
    _prop dalvik.vm.dex2oat-threads "${DEX2OAT_THREADS:-$_dt}"
    t "memory: heap ${HEAP_START:-8m}/$hg/$hs (${HEAP_MINFREE:-2m}-${HEAP_MAXFREE:-8m}) + ro.config.low_ram=${ANDROID_LOW_RAM:-true}"
}

zram_on() {
    overcommit_on
    heap_fix
    tune_apply
    Z=/sys/block/zram0
    [ -e "$Z/disksize" ] || { t "zram: /sys/block/zram0 not available"; return 0; }
    [ "${ZRAM_MB:-256}" -gt 0 ] || return 0
    zm=${ZRAM_MAX_MB:-256}
    [ "$ZRAM_MB" -gt "$zm" ] && ZRAM_MB=$zm
    if ! grep -q '^/dev/zram0 ' /proc/swaps; then
        [ "$(cat "$Z/disksize" 2>/dev/null)" != 0 ] && echo 1 > "$Z/reset" 2>/dev/null || true
        # 压缩算法：优先 lz4（同样压缩率下 CPU 明显更低），只在内核列出的算法里选
        if [ -w "$Z/comp_algorithm" ]; then
            _ca=$(cat "$Z/comp_algorithm" 2>/dev/null)
            case "$_ca" in
                *\[lz4\]*) ;;
                *lz4*) echo lz4 > "$Z/comp_algorithm" 2>/dev/null && t "zram: comp_algorithm=lz4 (was $_ca)" ;;
            esac
        fi
        # 请求队列数与预读：eMMC / loop 都调小，减少排队与多余 IO
        for _b in /sys/block/mmcblk[0-9] /sys/block/loop[0-9]*; do
            [ -d "$_b/queue" ] || continue
            [ -w "$_b/queue/iostats" ] && echo 0 > "$_b/queue/iostats" 2>/dev/null
            [ -w "$_b/queue/rotational" ] && [ "$(cat "$_b/queue/rotational" 2>/dev/null)" != 0 ] && echo 0 > "$_b/queue/rotational" 2>/dev/null
            [ -w "$_b/queue/add_random" ] && echo 0 > "$_b/queue/add_random" 2>/dev/null
            case "$_b" in
                */loop*) [ -w "$_b/queue/scheduler" ] && grep -qw none "$_b/queue/scheduler" 2>/dev/null && echo none > "$_b/queue/scheduler" 2>/dev/null ;;
            esac
        done
        mksw=mkswap
        [ -x "$VD/bin/vdmkswap" ] && mksw="$VD/bin/vdmkswap"
        if echo $((ZRAM_MB * 1048576)) > "$Z/disksize" && "$mksw" /dev/zram0 >/dev/null 2>&1 && { swapon -p 100 /dev/zram0 2>/dev/null || swapon /dev/zram0 2>/dev/null; }; then
            t "zram: ${ZRAM_MB}MB active"
        else
            echo 1 > "$Z/reset" 2>/dev/null || true
            t "zram: activation failed"
            return 0
        fi
    fi
    [ -f "$W/zram.state" ] || echo "$(cat /proc/sys/vm/swappiness) $(cat /proc/sys/vm/page-cluster)" > "$W/zram.state"
    echo "${VM_SWAPPINESS:-100}" > /proc/sys/vm/swappiness
    echo 0 > /proc/sys/vm/page-cluster
    if [ "${SQUEEZE_MB:-0}" -gt 0 ] && [ -x "$VD/bin/vdsqueeze" ]; then
        sq_out=$("$VD/bin/vdsqueeze" "$SQUEEZE_MB" 2>/dev/null || true)
        [ -n "$sq_out" ] && t "$sq_out"
    fi
}

zram_restore() {
    overcommit_restore
    tune_restore
    [ -f "$W/zram.state" ] || return 0
    read sw pc < "$W/zram.state"
    echo "$sw" > /proc/sys/vm/swappiness 2>/dev/null || true
    [ -n "$pc" ] && echo "$pc" > /proc/sys/vm/page-cluster 2>/dev/null || true
    rm -f "$W/zram.state"
}

cpu_gov_set() {
    want=$1; [ -n "$want" ] || return 0
    for g in /sys/devices/system/cpu/cpu*/cpufreq/scaling_governor; do
        [ -f "$g" ] || continue
        [ -f "$W/cpu_gov.state" ] || cat "$g" > "$W/cpu_gov.state"
        echo "$want" > "$g" 2>/dev/null || true
    done
}

cpu_gov_restore() {
    [ -f "$W/cpu_gov.state" ] || return 0
    prev=$(cat "$W/cpu_gov.state")
    for g in /sys/devices/system/cpu/cpu*/cpufreq/scaling_governor; do
        [ -f "$g" ] && echo "$prev" > "$g" 2>/dev/null || true
    done
    rm -f "$W/cpu_gov.state"
    # Switching back to interactive resets kernel tunables to defaults; re-apply our balanced profile.
    if [ "$prev" = interactive ] && [ -d /sys/devices/system/cpu/cpufreq/interactive ]; then
        ig=/sys/devices/system/cpu/cpufreq/interactive
        [ -w "$ig/go_hispeed_load" ] && echo "${CPUFREQ_HISPEED_LOAD:-75}" > "$ig/go_hispeed_load" 2>/dev/null || true
        [ -n "${CPUFREQ_TARGET_LOADS:-}" ] && [ -w "$ig/target_loads" ] && echo "$CPUFREQ_TARGET_LOADS" > "$ig/target_loads" 2>/dev/null || true
        [ -w "$ig/io_is_busy" ] && echo "${CPUFREQ_IO_IS_BUSY:-1}" > "$ig/io_is_busy" 2>/dev/null || true
        [ -w "$ig/min_sample_time" ] && echo "${CPUFREQ_MIN_SAMPLE_MS:-20000}" > "$ig/min_sample_time" 2>/dev/null || true
        [ -w "$ig/above_hispeed_delay" ] && echo "${CPUFREQ_ABOVE_HISPEED_MS:-20000}" > "$ig/above_hispeed_delay" 2>/dev/null || true
    fi
}

# READAHEAD_KB: eMMC; LOOP_READAHEAD_KB: loop over veradroid-sys.img (set exactly, may lower).
# Libra 2 WeRead cold start (drop_caches, 3-4 runs each): eMMC 256/loop 256 = 20.7 s avg, 290 MB read;
# eMMC 128/loop 64 = 18.6 s avg, 250 MB read (loop readahead stacks on eMMC readahead and wastes I/O on random .odex faults).
readahead_on() {
    : > "$W/readahead.saved"
    for b in /sys/block/mmcblk[0-9] /sys/block/loop[0-9]*; do
        f=$b/queue/read_ahead_kb
        [ -w "$f" ] || continue
        case "$b" in
            */loop*) [ -s "$b/loop/backing_file" ] || continue; want=${LOOP_READAHEAD_KB:-} ;;
            *) want=${READAHEAD_KB:-} ;;
        esac
        case "$want" in ''|*[!0-9]*|0) continue ;; esac
        old=$(cat "$f" 2>/dev/null); [ -n "$old" ] && [ "$old" != "$want" ] || continue
        echo "$b $old" >> "$W/readahead.saved"
        echo "$want" > "$f" 2>/dev/null || true
    done
}

readahead_restore() {
    [ -f "$W/readahead.saved" ] || return 0
    while read b old; do
        [ -w "$b/queue/read_ahead_kb" ] && echo "$old" > "$b/queue/read_ahead_kb" 2>/dev/null || true
    done < "$W/readahead.saved"
    rm -f "$W/readahead.saved"
}

# ---- veradroid-sys.img loop direct I/O (system-wide cache / I/O path) --------------------------
# Linux 4.9 loop supports LOOP_SET_DIRECT_IO and vfat has fat_direct_IO, so ext4-on-loop can read/write
# the image without keeping a second page-cache copy inside the FAT backing file. That cuts memory
# pressure and redundant I/O for every app (cold starts, app switches, shared libraries, odex).
# Failure (kernel refuses / backing file cannot do direct I/O) is harmless and logged; behavior stays
# buffered as before. Restored before undoing the mount in storage_umount().
loopdio_dev() {
    awk -v m="$SYS" '$2 == m { print $1; exit }' /proc/mounts 2>/dev/null
}
loopdio_on() {
    [ "${LOOP_DIO:-1}" = 1 ] || return 0
    [ -x "$VD/bin/vdloopdio" ] || return 0
    dev=$(loopdio_dev)
    case "$dev" in /dev/loop*) ;; *)
        # /proc/mounts path can differ (bind/symlink); find the loop whose backing file is our sys image.
        dev=
        for lb in /sys/class/block/loop*; do
            [ -d "$lb/loop" ] || continue
            case "$(cat "$lb/loop/backing_file" 2>/dev/null)" in
                *"${SYSTEM_IMG##*/}"*) dev=/dev/${lb##*/}; break ;;
            esac
        done ;;
    esac
    case "$dev" in /dev/loop*) ;; *) return 0 ;; esac
    bf=$(cat "/sys/class/block/${dev##*/}/loop/backing_file" 2>/dev/null)
    case "$bf" in *"${SYSTEM_IMG##*/}"*) ;; *) return 0 ;; esac
    [ -f "$W/loopdio.dev" ] && [ "$(cat "$W/loopdio.dev" 2>/dev/null)" = "$dev" ] && return 0
    out=$("$VD/bin/vdloopdio" "$dev" 1 2>&1); rc=$?
    if [ "$rc" = 0 ]; then
        echo "$dev" > "$W/loopdio.dev"
        t "io: loop direct I/O on $dev (single page cache for ${SYSTEM_IMG##*/})"
    else
        t "io: loop direct I/O on $dev unavailable (rc=$rc: ${out:-?}); keeping buffered cache"
    fi
    return 0
}
loopdio_restore() {
    if [ -f "$W/loopdio.dev" ]; then
        dev=$(cat "$W/loopdio.dev" 2>/dev/null)
        case "$dev" in /dev/loop*) ;; *) dev= ;; esac
        if [ -n "$dev" ] && [ -x "$VD/bin/vdloopdio" ]; then
            bf=$(cat "/sys/class/block/${dev##*/}/loop/backing_file" 2>/dev/null)
            case "$bf" in *"${SYSTEM_IMG##*/}"*) "$VD/bin/vdloopdio" "$dev" 0 >/dev/null 2>&1 || true ;; esac
        fi
        rm -f "$W/loopdio.dev"
    fi
    return 0
}

TUNE_VM="vfs_cache_pressure:VM_VFS_CACHE_PRESSURE min_free_kbytes:VM_MIN_FREE_KB dirty_background_ratio:VM_DIRTY_BG dirty_ratio:VM_DIRTY_RATIO dirty_writeback_centisecs:VM_DIRTY_WB dirty_expire_centisecs:VM_DIRTY_EXPIRE \
watermark_scale_factor:VM_WATERMARK stat_interval:VM_STAT_INTERVAL"
tune_apply() {
    t "profile: kobo ${MODEL_ID:-?} (${MODEL_NAME:-Kobo}, $(uname -r), fw $(kobo_firmware), MemTotal $(awk '/^MemTotal:/{print $2}' /proc/meminfo) kB)"
    for kv in $TUNE_VM; do
        k=${kv%%:*}; eval "v=\$${kv#*:}"
        f=/proc/sys/vm/$k
        case "$v" in ''|*[!0-9]*) continue ;; esac
        [ -w "$f" ] || continue
        [ "$k" = min_free_kbytes ] && [ "$(cat "$f")" -ge "$v" ] 2>/dev/null && [ ! -f "$W/vm.$k.state" ] && continue
        [ -f "$W/vm.$k.state" ] || cat "$f" > "$W/vm.$k.state"
        echo "$v" > "$f" 2>/dev/null && t "vm: $k=$v (was $(cat "$W/vm.$k.state"))"
    done
    # inotify：桌面用 FileObserver 监听 ctl 目录（wifi / 状态 / 日志），默认 watches 太小会静默失败。
    for _kv in max_user_watches:32768 max_user_instances:256 max_queued_events:32768; do
        _k=${_kv%%:*}; _v=${_kv#*:}; _f=/proc/sys/fs/inotify/$_k
        [ -w "$_f" ] || continue
        [ -f "$W/ino.$_k.state" ] || cat "$_f" > "$W/ino.$_k.state" 2>/dev/null
        echo "$_v" > "$_f" 2>/dev/null && t "inotify: $_k=$_v"
    done
    f=$R/system/build.prop
    case "${LCD_DENSITY:-300}" in
        ''|*[!0-9]*) ;;
        *) if [ -f "$f" ] && ! grep -q "^ro.sf.lcd_density=${LCD_DENSITY:-300}\$" "$f"; then
               if grep -q '^ro.sf.lcd_density=' "$f"; then sed -i "s|^ro.sf.lcd_density=.*|ro.sf.lcd_density=${LCD_DENSITY:-300}|" "$f"
               else echo "ro.sf.lcd_density=${LCD_DENSITY:-300}" >> "$f"; fi
               t "display: ro.sf.lcd_density=${LCD_DENSITY:-300}"
           fi ;;
    esac
    # Tune interactive governor for balanced responsiveness & battery life.
    # Libra 2 (single i.MX6SLL) uses explicit 396/792 MHz steps; MTK uses a
    # generic profile because its OPP table differs (CPUFREQ_TARGET_LOADS empty).
    ig=/sys/devices/system/cpu/cpufreq/interactive
    if [ -d "$ig" ]; then
        [ -f "$W/cpufreq.interactive.state" ] || {
            for k in go_hispeed_load target_loads io_is_busy min_sample_time above_hispeed_delay; do
                [ -r "$ig/$k" ] && echo "$k $(cat "$ig/$k")"
            done > "$W/cpufreq.interactive.state"
        }
        [ -w "$ig/go_hispeed_load" ] && echo "${CPUFREQ_HISPEED_LOAD:-75}" > "$ig/go_hispeed_load" 2>/dev/null || true
        [ -n "${CPUFREQ_TARGET_LOADS:-}" ] && [ -w "$ig/target_loads" ] && echo "$CPUFREQ_TARGET_LOADS" > "$ig/target_loads" 2>/dev/null || true
        [ -w "$ig/io_is_busy" ] && echo "${CPUFREQ_IO_IS_BUSY:-1}" > "$ig/io_is_busy" 2>/dev/null || true
        [ -w "$ig/min_sample_time" ] && echo "${CPUFREQ_MIN_SAMPLE_MS:-20000}" > "$ig/min_sample_time" 2>/dev/null || true
        [ -w "$ig/above_hispeed_delay" ] && echo "${CPUFREQ_ABOVE_HISPEED_MS:-20000}" > "$ig/above_hispeed_delay" 2>/dev/null || true
        [ -n "${CPUFREQ_TIMER_RATE:-}" ] && [ -w "$ig/timer_rate" ] && echo "$CPUFREQ_TIMER_RATE" > "$ig/timer_rate" 2>/dev/null || true
        [ -n "${CPUFREQ_TIMER_SLACK:-}" ] && [ -w "$ig/timer_slack" ] && echo "$CPUFREQ_TIMER_SLACK" > "$ig/timer_slack" 2>/dev/null || true
        t "cpufreq: interactive tuned (hispeed=${CPUFREQ_HISPEED_LOAD:-75} target_loads=${CPUFREQ_TARGET_LOADS:-auto} io_is_busy=${CPUFREQ_IO_IS_BUSY:-1})"
    fi
    # Switch the eMMC scheduler to the model's preference (deadline on both
    # i.MX6 and MT8113; silently keeps the current one when unavailable).
    sf=/sys/block/mmcblk0/queue/scheduler
    isch=${IO_SCHEDULER:-deadline}
    if [ -n "$isch" ] && [ -w "$sf" ] && grep -qw "$isch" "$sf" 2>/dev/null; then
        cur_s=$(sed -n 's/.*\[\([^]]*\)\].*/\1/p' "$sf" 2>/dev/null)
        if [ -n "$cur_s" ] && [ "$cur_s" != "$isch" ]; then
            [ -f "$W/iosched.state" ] || echo "$cur_s" > "$W/iosched.state"
            echo "$isch" > "$sf" 2>/dev/null && t "io: mmcblk0 scheduler=$isch (was $cur_s)"
        fi
    fi
    return 0
}

tune_restore() {
    for kv in $TUNE_VM; do
        k=${kv%%:*}
        [ -f "$W/vm.$k.state" ] || continue
        cat "$W/vm.$k.state" > "/proc/sys/vm/$k" 2>/dev/null || true
        rm -f "$W/vm.$k.state"
    done
    ig=/sys/devices/system/cpu/cpufreq/interactive
    if [ -f "$W/cpufreq.interactive.state" ] && [ -d "$ig" ]; then
        while read -r k v; do
            [ -w "$ig/$k" ] && echo "$v" > "$ig/$k" 2>/dev/null || true
        done < "$W/cpufreq.interactive.state"
        rm -f "$W/cpufreq.interactive.state"
    fi
    for _k in max_user_watches max_user_instances max_queued_events; do
        [ -f "$W/ino.$_k.state" ] || continue
        cat "$W/ino.$_k.state" > "/proc/sys/fs/inotify/$_k" 2>/dev/null || true
        rm -f "$W/ino.$_k.state"
    done
    if [ -f "$W/iosched.state" ] && [ -w /sys/block/mmcblk0/queue/scheduler ]; then
        cat "$W/iosched.state" > /sys/block/mmcblk0/queue/scheduler 2>/dev/null || true
        rm -f "$W/iosched.state"
    fi
}

proc_limit_apply() {
    case "$PROC_LIMIT" in ''|*[!0-9]*) return 0 ;; esac
    r=$(adb_sh "service call activity 51 i32 $PROC_LIMIT" 2>/dev/null | tr -d '\r\n')
    t "am: background process limit $PROC_LIMIT (${r:-no reply})"
}

# Drop duplicate vfat backing page cache for veradroid-sys.img on 4.1 kernel
dedup_start() {
    [ "${CACHE_DEDUP:-1}" = 1 ] && [ -x "$VD/bin/vdloopdio" ] && [ -f "$SYSTEM_IMG" ] || return 0
    alive "$W/dedup.pid" && return 0
    (
        while [ -f "$W/pid" ]; do
            if [ -f "$W/frozen" ] || [ -f "$W/saver_frozen" ]; then sleep 30; continue; fi
            "$VD/bin/vdloopdio" --drop "$SYSTEM_IMG" 2>/dev/null || true
            sleep "${CACHE_DEDUP_S:-3}"
        done
    ) </dev/null >/dev/null 2>&1 &
    echo $! > "$W/dedup.pid"
    t "cache dedup: dropping duplicate pages of $SYSTEM_IMG every ${CACHE_DEDUP_S:-3}s"
}

dedup_stop() {
    p=$(cat "$W/dedup.pid" 2>/dev/null); rm -f "$W/dedup.pid"
    [ -n "$p" ] && kill "$p" 2>/dev/null || true
}
