# Lower background app priority (BG_NICE, docs/legacy-perf.md).
# Android normally puts background apps in the cpu cgroup bg_non_interactive (cpu.shares 52 vs 1024 foreground: background gets at most ~5 %);
# Boox's old firmware (i.MX6 + 512 MB) is configured the same way. The 3.0 / 4.1 kernels of older models lack CONFIG_CGROUP_SCHED (emulator /proc/cgroups:
# PW3 has no subsystems at all, PW4 only memory), so Android's set_sched_policy falls back to SCHED_BATCH and background processes split a single core evenly with the foreground:
# background sync, downloads, an app just switched away from still finishing up -- foreground scrolling and page turns slow down with them.
# This adds an approximation on the host: for app processes spawned by zygote with oom_score_adj >= BG_NICE_ADJ (500 = service and below: background services,
# previous app, launcher when not in front, cached processes), set every thread to nice BG_NICE (10: CFS weight 110 vs 1024, about 1/10);
# when it returns to foreground / visible (adj drops), each thread gets its original nice back (stored in $W/bgnice/<pid>). The watchdog runs this every 20 s and on each foreground change.
# Foreground (0), visible (100), perceptible (200, IME), backup (300) and heavy-weight (400) are left alone. BG_NICE=0 disables it (and restores everything).
bgnice_tick() {
    bn=${BG_NICE:-10}; ba=${BG_NICE_ADJ:-500}
    case "$bn" in ''|*[!0-9]*) bn=0 ;; esac
    case "$ba" in ''|*[!0-9]*) ba=500 ;; esac
    [ "$bn" -gt 19 ] && bn=19
    [ "$bn" -gt 0 ] && BG_NICE_SET=$bn
    fg_now=$(cat "$X/fg" 2>/dev/null)
    # None of the foreground app's own processes (main process + helpers such as :seg) are deprioritized: when a helper process was mistaken for background
    # and dropped to nice 10, the foreground timed out waiting on it and hit ANR (that's how WeRead's :seg got ANR'd).
    # Matched by uid, so this holds for any app, not a WeRead special case.
    fg_uid=
    [ -n "$fg_now" ] && fg_uid=$(awk -v p="$fg_now" '$1 == p { print $2; exit }' "$SYS/data/system/packages.list" 2>/dev/null)
    mkdir -p $W/bgnice 2>/dev/null || return 0
    zy=; for zp in $(pidof zygote 2>/dev/null) $(pidof zygote64 2>/dev/null); do zy="$zy $zp"; done
    # Tracked processes: drop the record if gone; restore if adj dropped (or the feature was turned off)
    for f in $W/bgnice/*; do
        [ -f "$f" ] || continue
        bp=${f##*/}
        [ -d /proc/$bp ] || { rm -f "$f"; continue; }
        # This process belongs to the current foreground app (deprioritized below earlier, e.g. a helper that just moved up): restore its original priority
        if [ -n "$fg_uid" ]; then
            _bcu=$(awk '/^Uid:/{print $2}' /proc/$bp/status 2>/dev/null)
            if [ "$_bcu" = "$fg_uid" ]; then
                while read -r bt bo; do [ -d /proc/$bp/task/$bt ] && renice "$bo" -p "$bt" >/dev/null 2>&1; done < "$f"
                rm -f "$f"; continue
            fi
        fi
        badj=$(cat /proc/$bp/oom_score_adj 2>/dev/null)
        if [ "$bn" = 0 ] || [ -z "$badj" ] || [ "$badj" -lt "$ba" ] 2>/dev/null; then
            while read -r bt bo; do [ -d /proc/$bp/task/$bt ] && renice "$bo" -p "$bt" >/dev/null 2>&1; done < "$f"
            # Threads started while deprioritized inherited BG_NICE and have no record: set them back to 0
            for tt in /proc/$bp/task/[0-9]*; do
                bt=${tt##*/}; grep -q "^$bt " "$f" && continue
                { read -r ts < $tt/stat; } 2>/dev/null || continue
                [ "$(echo "${ts##*) }" | awk '{print $17}')" = "${BG_NICE_SET:-10}" ] && renice 0 -p "$bt" >/dev/null 2>&1
            done
            rm -f "$f"
        fi
    done
    [ "$bn" = 0 ] && return 0
    [ -n "$zy" ] || return 0
    for d in /proc/[0-9]*; do
        bp=${d#/proc/}
        [ -f $W/bgnice/$bp ] && continue
        { read -r bs < $d/stat; } 2>/dev/null || continue
        bpp=${bs##*) }; bpp=${bpp#* }; bpp=${bpp%% *}     # 4th field ppid (the command name may contain spaces, so count from after ") ")
        case " $zy " in *" $bpp "*) ;; *) continue ;; esac
        badj=$(cat $d/oom_score_adj 2>/dev/null)
        [ -n "$badj" ] && [ "$badj" -ge "$ba" ] 2>/dev/null || continue
        # No process of the foreground app (main process + helpers such as :seg) is deprioritized; holds for any app.
        # Done after the adj check: only the few processes that would be deprioritized get a uid lookup, avoiding an awk fork per process for hundreds of processes every tick.
        if [ -n "$fg_uid" ]; then
            _cu=$(awk '/^Uid:/{print $2}' $d/status 2>/dev/null)
            [ "$_cu" = "$fg_uid" ] && continue
        fi
        : > $W/bgnice/$bp.tmp
        for tt in $d/task/[0-9]*; do
            bt=${tt##*/}
            { read -r ts < $tt/stat; } 2>/dev/null || continue
            bo=$(echo "${ts##*) }" | awk '{print $17}')    # nice (field 19 of stat)
            case "$bo" in ''|*[!0-9-]*) continue ;; esac
            [ "$bo" -ge "$bn" ] 2>/dev/null && continue     # already lower (background threads THREAD_PRIORITY_BACKGROUND = 10)
            renice "$bn" -p "$bt" >/dev/null 2>&1 && echo "$bt $bo" >> $W/bgnice/$bp.tmp
        done
        mv -f $W/bgnice/$bp.tmp $W/bgnice/$bp
    done
    # Reclaim idle IME caches & cached helper processes while reading in WeRead.
    # This block used to spawn tr + awk for every /proc/<pid>/cmdline every 20 s (~150 processes = 300 forks),
    # right while reading -- one source of occasional stutter while reading. Now it uses the shell builtin read (no fork) and runs at most once per 60 s.
    if [ "$(cat "$X/fg" 2>/dev/null)" = "com.tencent.weread.eink" ]; then
        _bw_now=$(date +%s 2>/dev/null || echo 0)
        _bw_last=$(cat "$W/bgnice.weread.ts" 2>/dev/null || echo 0)
        case "$_bw_last" in ''|*[!0-9]*) _bw_last=0 ;; esac
        if [ $((_bw_now - _bw_last)) -ge 60 ]; then
            echo "$_bw_now" > "$W/bgnice.weread.ts" 2>/dev/null || true
            for d in /proc/[0-9]*; do
                cm=
                { read -r cm < "$d/cmdline"; } 2>/dev/null || true
                case "$cm" in
                    com.veradroid.ime*)
                        ip=${d#/proc/}
                        iadj=$(cat "$d/oom_score_adj" 2>/dev/null || echo 0)
                        irss=$(awk '/^VmRSS:/{print $2}' "$d/status" 2>/dev/null || echo 0)
                        if [ "${iadj:-0}" -ge 200 ] 2>/dev/null && [ "${irss:-0}" -gt 8192 ] 2>/dev/null \
                            && [ "$(cat "$W/ime.trimmed" 2>/dev/null)" != "$ip" ]; then
                            echo "$ip" > "$W/ime.trimmed"
                            ( adb_sh "am send-trim-memory com.veradroid.ime COMPLETE" >/dev/null 2>&1 || true ) &
                        fi ;;
                    com.android.defcontainer*|com.android.statementservice*|com.android.externalstorage*)
                        hadj=$(cat "$d/oom_score_adj" 2>/dev/null || echo 0)
                        [ "${hadj:-0}" -ge 700 ] 2>/dev/null && kill "${d#/proc/}" 2>/dev/null || true ;;
                esac
            done
        fi
    else
        rm -f "$W/ime.trimmed" "$W/bgnice.weread.ts" 2>/dev/null || true
    fi
    return 0
}
# Before stop / freeze: restore everything (a tick with BG_NICE=0)
bgnice_restore() { BG_NICE=0 bgnice_tick; rm -rf $W/bgnice; }
