# SPDX-License-Identifier: GPL-3.0-or-later
# Battery accounting:
#  - When the container starts, record battery level and time ($W/bat.start); status reports "battery drop per hour since Android started" (batdrain, %/h);
#    restart the baseline when charging or when the level goes up. Not reported under 10 minutes or under 1 % drop (the number is meaningless).
#  - $SYS/battery.log: at most one line every 10 minutes, "time level charging state(run/frozen/saver)", written by the watchdog in passing;
#    later the launcher can chart daily drain from it, split by Android foreground / frozen / screensaver. Over 64 KB, the first half is cut.
bat_level() {
    b=$(kobo_battery 2>/dev/null)
    case "$b" in ''|*[!0-9]*) b=$(cat /sys/class/power_supply/*/capacity 2>/dev/null | head -n 1) ;; esac
    echo "$b"
}
bat_charging() { kobo_is_charging; }
bat_baseline() { # Baseline: uptime seconds, battery level
    b=$(bat_level); case "$b" in ''|*[!0-9]*) return 0 ;; esac
    echo "$(cut -d. -f1 /proc/uptime) $b" > $W/bat.start
}
bat_state() { if [ -f $W/saver_frozen ]; then echo saver; elif [ -f $W/frozen ]; then echo frozen; else echo run; fi; }
bat_log() {
    now=$(cut -d. -f1 /proc/uptime)
    [ $((now - $(cat $W/bat.logt 2>/dev/null || echo -9999))) -ge 600 ] || return 0
    echo $now > $W/bat.logt
    b=$(bat_level); case "$b" in ''|*[!0-9]*) return 0 ;; esac
    c=0; bat_charging && c=1
    f=$SYS/battery.log
    [ "$( { wc -c < $f; } 2>/dev/null || echo 0)" -gt 65536 ] && { tail -c 32768 $f > $f.tmp 2>/dev/null && mv -f $f.tmp $f; }
    echo "$(date +%s) $b $c $(bat_state)" >> $f
    # Charging or level went up: reset the baseline
    set -- $(cat $W/bat.start 2>/dev/null)
    if [ $c = 1 ] || [ -z "$2" ] || [ "$b" -gt "$2" ]; then bat_baseline; fi
}
bat_status_lines() { # called by status_write
    b=$(bat_level); set -- $(cat $W/bat.start 2>/dev/null)
    [ -n "$2" ] || return 0
    now=$(cut -d. -f1 /proc/uptime); el=$((now - $1))
    echo "batstart=$2"; echo "batmins=$((el / 60))"
    case "$b" in ''|*[!0-9]*) return 0 ;; esac
    if bat_charging || [ "$b" -gt "$2" ]; then bat_baseline; return 0; fi
    [ $el -ge 600 ] && [ $(($2 - b)) -ge 1 ] && awk -v d=$(($2 - b)) -v s=$el 'BEGIN { printf "batdrain=%.1f\n", d * 3600 / s }'
    return 0
}
