# 后台应用降优先级（BG_NICE，docs/legacy-perf.md）。
# Android 平时把后台应用放进 cpu cgroup 的 bg_non_interactive（cpu.shares 52，前台 1024：后台最多分到约 5 %），
# 文石的老固件（i.MX6 + 512 MB）也是这么配的。老机型的 3.0 / 4.1 内核没有 CONFIG_CGROUP_SCHED（模拟器 /proc/cgroups：
# PW3 一个子系统都没有，PW4 只有 memory），Android 的 set_sched_policy 退回 SCHED_BATCH，后台进程和前台在单核上平分 CPU：
# 后台同步、下载、刚切走的应用还在收尾，前台的滑动和翻页就跟着慢。
# 这里在宿主上补一个近似：zygote 生出来的应用进程里，oom_score_adj >= BG_NICE_ADJ（500 = 服务及以下：后台服务、
# 上一个应用、桌面不在前台时、缓存进程）的，所有线程 nice 设成 BG_NICE（10：CFS 权重 110 对 1024，约 1/10）；
# 回到前台 / 可见（adj 变小）时每个线程放回原来的 nice（记在 $W/bgnice/<pid>）。看门狗每 20 秒一次、前台一换就一次。
# 前台（0）、可见（100）、可感知（200，输入法）、备份（300）、重量级（400）不动。BG_NICE=0 关掉（并全部放回）。
# 纯内建读 /proc：原来的 awk/cat 每个进程/线程一次 fork，20 秒一轮正好和前台抢 CPU。
proc_uid() { # pid; result in _pu
    _pu=
    [ -r "/proc/$1/status" ] || return 0
    while read -r _pk _pa _pb _pc _pd _pe; do
        if [ "$_pk" = "Uid:" ]; then _pu=$_pa; break; fi
    done 2>/dev/null < "/proc/$1/status" || true
}
proc_rss() { # pid; result in _prss (KB)
    _prss=
    [ -r "/proc/$1/status" ] || return 0
    while read -r _pk _pa _pb _pc _pd _pe; do
        if [ "$_pk" = "VmRSS:" ]; then _prss=$_pa; break; fi
    done 2>/dev/null < "/proc/$1/status" || true
}
proc_read() { # file; result in _pv
    _pv=
    [ -r "$1" ] || return 0
    read -r _pv 2>/dev/null < "$1" || true
}
bgnice_tick() {
    bn=${BG_NICE:-10}; ba=${BG_NICE_ADJ:-500}
    case "$bn" in ''|*[!0-9]*) bn=0 ;; esac
    case "$ba" in ''|*[!0-9]*) ba=500 ;; esac
    [ "$bn" -gt 19 ] && bn=19
    [ "$bn" -gt 0 ] && BG_NICE_SET=$bn
    proc_read "$X/fg"; fg_now=$_pv
    # 前台应用自己的全部进程（主进程 + :seg 之类的辅助进程）都不降优先级：辅助进程被误判成后台后
    # 降到 nice 10，前台等它干活就会超时 ANR（微信读书的 :seg 就是这么被判 ANR 的）。
    # 这里按 uid 判断，对任何应用都成立，不是微信读书特例。
    fg_uid=
    if [ -n "$fg_now" ]; then
        { while read -r _pl_pkg _pl_uid _pl_rest; do
            if [ "$_pl_pkg" = "$fg_now" ]; then fg_uid=$_pl_uid; break; fi
        done; } 2>/dev/null < "$SYS/data/system/packages.list" || true
    fi
    mkdir -p $W/bgnice 2>/dev/null || return 0
    zy=; for zp in $(pidof zygote 2>/dev/null) $(pidof zygote64 2>/dev/null); do zy="$zy $zp"; done
    # 记过的进程：没了就删记录；adj 变小了（或关掉了）就放回
    for f in $W/bgnice/*; do
        [ -f "$f" ] || continue
        bp=${f##*/}
        [ -d /proc/$bp ] || { rm -f "$f"; continue; }
        # 这个进程属于当前前台应用（下面被降过级，比如刚从辅助进程升上来）：恢复原优先级
        if [ -n "$fg_uid" ]; then
            proc_uid "$bp"; _bcu=$_pu
            if [ "$_bcu" = "$fg_uid" ]; then
                while read -r bt bo; do [ -d /proc/$bp/task/$bt ] && renice "$bo" -p "$bt" >/dev/null 2>&1; done < "$f"
                rm -f "$f"; continue
            fi
        fi
        proc_read "/proc/$bp/oom_score_adj"; badj=$_pv
        if [ "$bn" = 0 ] || [ -z "$badj" ] || [ "$badj" -lt "$ba" ] 2>/dev/null; then
            while read -r bt bo; do [ -d /proc/$bp/task/$bt ] && renice "$bo" -p "$bt" >/dev/null 2>&1; done < "$f"
            # 降着的时候新开的线程继承了 BG_NICE，没有记录：放回 0
            for tt in /proc/$bp/task/[0-9]*; do
                bt=${tt##*/}; grep -q "^$bt " "$f" && continue
                { read -r ts < $tt/stat; } 2>/dev/null || continue
                set -- ${ts##*) }; _bnice=${17:-}
                [ "$_bnice" = "${BG_NICE_SET:-10}" ] && renice 0 -p "$bt" >/dev/null 2>&1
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
        bpp=${bs##*) }; bpp=${bpp#* }; bpp=${bpp%% *}     # 第 4 个字段 ppid（命令名里可能有空格，从 ") " 后面数）
        case " $zy " in *" $bpp "*) ;; *) continue ;; esac
        proc_read "$d/oom_score_adj"; badj=$_pv
        [ -n "$badj" ] && [ "$badj" -ge "$ba" ] 2>/dev/null || continue
        # 前台应用的任何进程（主进程 + :seg 之类的辅助进程）都不降优先级；对任何应用都成立。
        # 放在 adj 判断之后：只对“本来要降级”的极少数进程查 uid，避免每次 tick 为上百个进程查 uid。
        if [ -n "$fg_uid" ]; then
            proc_uid "$bp"; _cu=$_pu
            [ "$_cu" = "$fg_uid" ] && continue
        fi
        : > $W/bgnice/$bp.tmp
        for tt in $d/task/[0-9]*; do
            bt=${tt##*/}
            { read -r ts < $tt/stat; } 2>/dev/null || continue
            set -- ${ts##*) }; bo=${17:-}                    # nice（stat 的第 19 个字段）
            case "$bo" in ''|*[!0-9-]*) continue ;; esac
            [ "$bo" -ge "$bn" ] 2>/dev/null && continue     # 本来就更低（后台线程 THREAD_PRIORITY_BACKGROUND = 10）
            renice "$bn" -p "$bt" >/dev/null 2>&1 && echo "$bt $bo" >> $W/bgnice/$bp.tmp
        done
        mv -f $W/bgnice/$bp.tmp $W/bgnice/$bp
    done
    # Reclaim idle IME caches & cached helper processes while reading in WeRead.
    # 这一块以前每 20 秒对每个 /proc/<pid>/cmdline 起一次 tr + awk（~150 个进程 = 300 次 fork），
    # 正好在看书时跑，是阅读中偶发卡顿的一个来源。改成 shell 内建 read（不再 fork），并且 60 秒最多做一次。
    if [ "$fg_now" = "com.tencent.weread.eink" ]; then
        _bw_now=$(date +%s 2>/dev/null || echo 0)
        proc_read "$W/bgnice.weread.ts"; _bw_last=${_pv:-0}
        case "$_bw_last" in ''|*[!0-9]*) _bw_last=0 ;; esac
        if [ $((_bw_now - _bw_last)) -ge 60 ]; then
            echo "$_bw_now" > "$W/bgnice.weread.ts" 2>/dev/null || true
            for d in /proc/[0-9]*; do
                cm=
                { read -r cm < "$d/cmdline"; } 2>/dev/null || true
                case "$cm" in
                    com.veradroid.ime*)
                        ip=${d#/proc/}
                        proc_read "$d/oom_score_adj"; iadj=${_pv:-0}
                        proc_rss "$ip"; irss=${_prss:-0}
                        proc_read "$W/ime.trimmed"
                        if [ "${iadj:-0}" -ge 200 ] 2>/dev/null && [ "${irss:-0}" -gt 8192 ] 2>/dev/null \
                            && [ "$_pv" != "$ip" ]; then
                            echo "$ip" > "$W/ime.trimmed"
                            ( adb_sh "am send-trim-memory com.veradroid.ime COMPLETE" >/dev/null 2>&1 || true ) &
                        fi ;;
                    com.android.defcontainer*|com.android.statementservice*|com.android.externalstorage*)
                        proc_read "$d/oom_score_adj"; hadj=${_pv:-0}
                        [ "${hadj:-0}" -ge 700 ] 2>/dev/null && kill "${d#/proc/}" 2>/dev/null || true ;;
                esac
            done
        fi
    else
        rm -f "$W/ime.trimmed" "$W/bgnice.weread.ts" 2>/dev/null || true
    fi
    return 0
}
# 停止 / 冻结前：全部放回（BG_NICE=0 的那一次 tick）
bgnice_restore() { BG_NICE=0 bgnice_tick; rm -rf $W/bgnice; }
