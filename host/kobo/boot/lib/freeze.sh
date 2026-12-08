# SPDX-License-Identifier: GPL-3.0-or-later
# Freeze / thaw: cgroup v1 freezer. The boot script joins the group itself before forking, so every container process is in the group from the start;
# right after the fork it goes back to the root group (otherwise stop.sh and friends running in this group would freeze themselves).
# Kernels without freezer (PW4 / Oasis 3, kernel 4.1) fall back to signal mode: SIGSTOP / SIGCONT every process in the
# container's PID namespace. $FZ is still created as a plain directory; callers use [ -d $FZ ] to tell whether freezing is possible.
# The screen-off callback can still fire after freezer_cleanup or after /dev/shm was wiped (user log 43312552302:
# can't create .../freezer/vd/freezer.state: nonexistent directory) -- always make sure the directory exists before freeze/thaw.
freezer_setup() {
    mkdir -p $W/freezer
    if grep -qw freezer /proc/cgroups 2>/dev/null; then
        mountpoint -q "$W/freezer" || mount -t cgroup -o freezer freezer "$W/freezer" || mountpoint -q "$W/freezer" || return 1
        echo cgroup > $W/fzmode
    else
        echo signal > $W/fzmode
    fi
    mkdir -p $FZ
}
fz_signal() { [ "$(cat $W/fzmode 2>/dev/null)" = signal ]; }
freezer_enter() { freezer_setup || return 1; fz_signal || echo $$ > $FZ/tasks; }
freezer_leave() { fz_signal || echo $$ > $W/freezer/tasks; }
freezer_state() {
    if fz_signal; then cat $FZ/state 2>/dev/null || echo THAWED
    else cat $FZ/freezer.state 2>/dev/null; fi
}
# All processes in the container: same PID namespace as the container init ($W/pid)
ns_pids() {
    [ "$(cat $W/mode 2>/dev/null)" = chroot ] && { chroot_pids; return 0; }   # no PID namespace: match by root directory
    ip=$(cat $W/pid 2>/dev/null); [ -n "$ip" ] || return 0
    ns=$(readlink /proc/$ip/ns/pid 2>/dev/null); [ -n "$ns" ] || return 0
    for d in /proc/[0-9]*; do
        [ "$(readlink $d/ns/pid 2>/dev/null)" = "$ns" ] && echo ${d#/proc/}
    done
}
# slirp4netns (namespace mode only; chroot mode uses the host network) is also stopped while Android is frozen: open TCP connections in the container wake it every 0.5 s.
net_pause()  { sp=$(cat $W/slirp.pid 2>/dev/null); [ -n "$sp" ] && kill -STOP "$sp" 2>/dev/null; return 0; }
net_resume() { sp=$(cat $W/slirp.pid 2>/dev/null); [ -n "$sp" ] && kill -CONT "$sp" 2>/dev/null; return 0; }
# Screen locked longer than SAVER_EXIT_H hours (default 0 = never exit): on wake, don't thaw; stop Android and return to Kindle. Checked only at wake time (wall-clock time recorded by sleep.sh); no timed wakeup for this.
saver_exit_check() {
    settings_load 2>/dev/null
    h=${SAVER_EXIT_H:-0}
    case "$h" in ''|*[!0-9]*) return 0 ;; esac
    [ "$h" -gt 0 ] && [ -f $W/saver_frozen ] || return 0
    s0=$(cat $W/saver.t0 2>/dev/null); now=$(date +%s)
    case "$s0" in ''|*[!0-9]*) return 0 ;; esac
    [ $((now - s0)) -ge $((h * 3600)) ] || return 0
    t "screensaver: android was frozen for $(((now - s0) / 60)) min (SAVER_EXIT_H=$h): exiting android instead of thawing"
    rm -f $W/saver.t0
    type log_release >/dev/null 2>&1 && log_release
    VD_STOP_REASON=saver-exit sh $VD/boot/stop.sh >/dev/null 2>&1
    exit 0
}
# Touch frontend (veradroid-input): lift every pressed touch point in Android. Sent once before freeze and once before thaw, so touches
# swallowed by gestures before/while frozen don't become stuck touch points after thaw. Write the inject FIFO with 1<> so it never blocks without a reader; skip if veradroid-input isn't running.
vinput_reset() {
    pid=$(cat "$W/input.pid" 2>/dev/null)
    [ -p "$W/inject" ] && [ -n "$pid" ] && kill -0 "$pid" 2>/dev/null || return 0
    echo "reset ${1:-host}" 1<>"$W/inject" 2>/dev/null
    return 0
}
android_freeze() {
    freezer_setup || return 1
    vinput_reset freeze
    # sync no longer blocks the freeze: on the device it waits for all dirty pages of the image file to be written (tens of seconds), stalling screensaver / return to Kindle.
    # Once processes are stopped no new dirty pages appear, so writing in the background gives the same result.
    ( sync ) </dev/null >/dev/null 2>&1 &
    if fz_signal; then
        kill -STOP $(ns_pids) 2>/dev/null
        echo FROZEN > $FZ/state
        net_pause
        cpu_gov_set powersave 2>/dev/null || true
        return 0
    fi
    wd_release 2>/dev/null
    echo FROZEN > $FZ/freezer.state
    cpu_gov_set powersave 2>/dev/null || true
    i=0; while [ "$(freezer_state)" != FROZEN ] && [ $i -lt 50 ]; do usleep 100000; i=$((i + 1)); done
    [ "$(freezer_state)" = FROZEN ] && net_pause
    [ "$(freezer_state)" = FROZEN ]
}
android_thaw() {
    vinput_reset thaw
    cpu_gov_restore 2>/dev/null || true
    net_resume
    freezer_setup || return 1
    if fz_signal; then
        kill -CONT $(ns_pids) 2>/dev/null
        echo THAWED > $FZ/state
        return 0
    fi
    wd_hold
    echo THAWED > $FZ/freezer.state
    wd_release_later
}
# Screensaver wake (KINDLE_UI=freeze): release apps first, then system_server $1 seconds later. While frozen, Kindle's framework also stays in memory, so a lot is swapped out and apps
# need several seconds after thaw to swap their pages back in; if system_server wakes at the same time, a TIME_TICK foreground broadcast already in flight before the freeze (or due during it) hits its 10 s timeout,
# WeRead is declared ANR and killed outright under hide_error_dialogs (PW4 emulator 3/3, docs/legacy-perf.md). With system_server waking a few seconds later,
# apps finish handling broadcasts received before the freeze and swap their pages back in meanwhile, and its timeout check hasn't run yet.
android_thaw_staged() {
    dl=${1:-3}
    vinput_reset thaw
    cpu_gov_restore 2>/dev/null || true
    net_resume
    freezer_setup || return 1
    ss=$(for p in $(ns_pids); do [ "$(cat /proc/$p/comm 2>/dev/null)" = system_server ] && { echo $p; break; }; done)
    [ -n "$ss" ] || { android_thaw; return; }
    if fz_signal; then
        kill -CONT $(ns_pids | grep -vx "$ss") 2>/dev/null
        sleep $dl
        kill -CONT $ss 2>/dev/null
        echo THAWED > $FZ/state
        t "thaw: apps first, system_server ${dl}s later"
        return 0
    fi
    case "$(cat $FZ/freezer.state 2>/dev/null)" in FROZEN|FREEZING) ;; *) android_thaw; return ;; esac
    wd_hold
    mkdir $FZ/ss 2>/dev/null && echo FROZEN > $FZ/ss/freezer.state 2>/dev/null || { rmdir $FZ/ss 2>/dev/null; android_thaw; return; }
    held=" $(cat $FZ/wd/tasks 2>/dev/null | tr '\n' ' ') "
    for d in /proc/$ss/task/*; do
        case "$held" in *" ${d##*/} "*) continue ;; esac
        echo ${d##*/} > $FZ/ss/tasks 2>/dev/null
    done
    echo THAWED > $FZ/freezer.state
    sleep $dl
    for x in $(cat $FZ/ss/tasks 2>/dev/null); do echo $x > $FZ/tasks 2>/dev/null; done
    echo THAWED > $FZ/ss/freezer.state 2>/dev/null; rmdir $FZ/ss 2>/dev/null
    t "thaw: apps first, system_server ${dl}s later"
    wd_release_later
}
# BH081-5: CLOCK_MONOTONIC keeps running while frozen. As soon as it thaws, system_server's Watchdog thread sees "check sent >60 s ago and not completed",
# declares OVERDUE and kills system_server ("WATCHDOG KILLING SYSTEM PROCESS: Blocked in handler on ActivityManager");
# Android soft-reboots: reopen after more than 1 minute back in Kindle and all apps are gone, needing a 2-6 minute reboot.
# Fix: before thawing, move the thread named watchdog into its own frozen child group $FZ/wd, thaw the other threads first,
# and 4 s later (each Handler has processed its backlog of check messages, mCompleted=true) put it back. stop.sh stopping Android does not stage this (it must kill quickly).
# Fallback logger: freeze.sh is also sourced on its own by stop.sh / sleep.sh, when common.sh's t() may not be defined
type t >/dev/null 2>&1 || t() { echo "[$(date +%H:%M:%S) up=$(cut -d' ' -f1 /proc/uptime)] $*" >> "${LOG:-/tmp/veradroid.log}" 2>/dev/null; }
wd_hold() {
    case "$0" in *stop.sh) return 0 ;; esac
    [ -d $FZ/wd ] && return 0
    case "$(cat $FZ/freezer.state 2>/dev/null)" in FROZEN|FREEZING) ;; *) return 0 ;; esac
    ss=; for p in $(cat $FZ/cgroup.procs 2>/dev/null); do
        [ "$(cat /proc/$p/comm 2>/dev/null)" = system_server ] && { ss=$p; break; }
    done
    [ -n "$ss" ] || return 0
    wt=; for d in /proc/$ss/task/*; do
        [ "$(cat $d/comm 2>/dev/null)" = watchdog ] && { wt=${d##*/}; break; }
    done
    [ -n "$wt" ] || return 0
    mkdir $FZ/wd 2>/dev/null || return 0
    if echo FROZEN > $FZ/wd/freezer.state 2>/dev/null && echo $wt > $FZ/wd/tasks 2>/dev/null; then
        t "thaw: system_server watchdog thread $wt held 4s"
    else
        rmdir $FZ/wd 2>/dev/null; return 0
    fi
}
# Move the threads in the wd child group back to $FZ (following the parent's state: thawed if the parent is thawed, frozen if refrozen) and remove the child group
wd_release() {
    [ -d $FZ/wd ] || return 0
    for x in $(cat $FZ/wd/tasks 2>/dev/null); do echo $x > $FZ/tasks 2>/dev/null; done
    echo THAWED > $FZ/wd/freezer.state 2>/dev/null
    rmdir $FZ/wd 2>/dev/null || true
}
wd_release_later() {
    [ -d $FZ/wd ] || return 0
    ( sleep 4; wd_release; t "thaw: watchdog thread released" ) </dev/null >>"${LOG:-/tmp/veradroid.log}" 2>&1 &
}
freezer_cleanup() {
    wd_release 2>/dev/null
    [ -d $FZ/ss ] && { for x in $(cat $FZ/ss/tasks 2>/dev/null); do echo $x > $FZ/tasks 2>/dev/null; done; echo THAWED > $FZ/ss/freezer.state 2>/dev/null; rmdir $FZ/ss 2>/dev/null; }
    if fz_signal; then
        [ -d $FZ ] && { android_thaw 2>/dev/null; rm -f $FZ/state; rmdir $FZ 2>/dev/null; }
    else
        [ -d $FZ ] && { echo THAWED > $FZ/freezer.state 2>/dev/null; rmdir $FZ 2>/dev/null; }
        mountpoint -q "$W/freezer" && umount "$W/freezer" 2>/dev/null
    fi
    rmdir $W/freezer 2>/dev/null
    rm -f $W/fzmode
}
