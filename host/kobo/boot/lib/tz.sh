# SPDX-License-Identifier: GPL-3.0-or-later
# Time zone and 12 / 24-hour format follow the Kindle (findings in the "Time zone" section of docs/host-settings.md).
#
# Kindle side (5.19 firmware, checked on the pw6-5195 / kt6-5192 emulators):
#  - /etc/localtime -> /var/local/system/tz: once the user picks a time zone in "Settings -> Device time" this is a TZif file;
#    if never picked it does not exist (= UTC). The Kindle has no /usr/share/zoneinfo files and nowhere stores the IANA name (the KPP UI
#    writes a separate /var/local/system/tzVar containing KINDLE_TZ=GMT+offset).
#  - A TZif (v2+) file ends with a POSIX TZ rule line, e.g. "CST-8", "IST-5:30", "EST5EDT,M3.2.0,M11.1.0".
#    It is looked up in the table below; if missing, search Android's own tzdata for a zone with the identical rule; failing that, use the offset.
#  - 12 / 24-hour: lipc property com.lab126.kppsettings timeFormat ("12" / "24", read/write; the settings UI sends timeFormatChanged on change).
#
# Android side: before boot write $SYS/data/property/persist.sys.timezone (read by init); at runtime (on unfreeze), if the Kindle time zone changed,
# set it with AlarmManager.setTimeZone (service call alarm 3); apps receive TIMEZONE_CHANGED.
# 12 / 24: settings put system time_12_24 (after boot completes, only when the value changed; each settings call starts a JVM).
# Setting TIME_12_24=auto|12|24 (auto = follow the Kindle).

# POSIX rule -> zone name. Many places share a rule (CST-8 = Shanghai / Taipei / Macau...); any common one will do: the time is the same.
tz_from_rule() {
    case "$1" in
        CST-8) echo Asia/Shanghai ;;
        HKT-8) echo Asia/Hong_Kong ;;
        JST-9) echo Asia/Tokyo ;;
        KST-9) echo Asia/Seoul ;;
        IST-5:30) echo Asia/Kolkata ;;
        "<+0530>-5:30") echo Asia/Colombo ;;
        "<+0545>-5:45") echo Asia/Kathmandu ;;
        "<+0630>-6:30") echo Asia/Yangon ;;
        "<+0430>-4:30") echo Asia/Kabul ;;
        "<+0330>-3:30"|"<+0330>-3:30<+0430>"*|IRST-3:30*) echo Asia/Tehran ;;
        PKT-5) echo Asia/Karachi ;;
        "<+05>-5") echo Asia/Tashkent ;;
        "<+06>-6") echo Asia/Dhaka ;;
        "<+07>-7"|ICT-7) echo Asia/Bangkok ;;
        WIB-7) echo Asia/Jakarta ;;
        "<+08>-8"|SGT-8|MYT-8) echo Asia/Singapore ;;
        PST-8) echo Asia/Manila ;;
        "<+04>-4"|GST-4) echo Asia/Dubai ;;
        "<+03>-3"|AST-3) echo Asia/Riyadh ;;
        MSK-3) echo Europe/Moscow ;;
        IST-2IDT*) echo Asia/Jerusalem ;;
        EET-2EEST,M3.5.0/3,M10.5.0/4) echo Europe/Helsinki ;;
        EET-2) echo Africa/Cairo ;;
        CET-1CEST,M3.5.0,M10.5.0/3) echo Europe/Berlin ;;
        CET-1) echo Africa/Algiers ;;
        WAT-1) echo Africa/Lagos ;;
        SAST-2) echo Africa/Johannesburg ;;
        EAT-3) echo Africa/Nairobi ;;
        GMT0BST,M3.5.0/1,M10.5.0) echo Europe/London ;;
        IST-1GMT0,M10.5.0,M3.5.0/1) echo Europe/Dublin ;;
        WET0WEST,M3.5.0/1,M10.5.0) echo Europe/Lisbon ;;
        GMT0) echo Etc/GMT ;;
        UTC0) echo Etc/UTC ;;
        EST5EDT,M3.2.0,M11.1.0) echo America/New_York ;;
        CST6CDT,M3.2.0,M11.1.0) echo America/Chicago ;;
        MST7MDT,M3.2.0,M11.1.0) echo America/Denver ;;
        MST7) echo America/Phoenix ;;
        PST8PDT,M3.2.0,M11.1.0) echo America/Los_Angeles ;;
        AKST9AKDT,M3.2.0,M11.1.0) echo America/Anchorage ;;
        HST10) echo Pacific/Honolulu ;;
        AST4ADT,M3.2.0,M11.1.0) echo America/Halifax ;;
        NST3:30NDT,M3.2.0,M11.1.0) echo America/St_Johns ;;
        CST6) echo America/Mexico_City ;;
        EST5) echo America/Cancun ;;
        "<-03>3") echo America/Sao_Paulo ;;
        "<-04>4") echo America/Caracas ;;
        "<-05>5") echo America/Bogota ;;
        AEST-10AEDT,M10.1.0,M4.1.0/3) echo Australia/Sydney ;;
        AEST-10) echo Australia/Brisbane ;;
        ACST-9:30ACDT,M10.1.0,M4.1.0/3) echo Australia/Adelaide ;;
        ACST-9:30) echo Australia/Darwin ;;
        AWST-8) echo Australia/Perth ;;
        "<+0845>-8:45") echo Australia/Eucla ;;
        NZST-12NZDT,M9.5.0,M4.1.0/3) echo Pacific/Auckland ;;
        "<+1245>-12:45<+1345>"*) echo Pacific/Chatham ;;
        "<-0930>9:30") echo Pacific/Marquesas ;;
        *) return 1 ;;
    esac
}
# Current offset -> zone name (fallback when the file has no rule). Non-whole-hour offsets use a real region (there is no Etc/GMT+5:30), whole hours use Etc/GMT∓N.
tz_from_offset() { # +0530
    case "$1" in
        +0530) echo Asia/Kolkata ;; +0545) echo Asia/Kathmandu ;; +0630) echo Asia/Yangon ;;
        +0430) echo Asia/Kabul ;; +0330) echo Asia/Tehran ;; +0930) echo Australia/Darwin ;;
        +1030) echo Australia/Adelaide ;; +0845) echo Australia/Eucla ;; +1245|+1345) echo Pacific/Chatham ;;
        -0330) echo America/St_Johns ;; -0230) echo America/St_Johns ;; -0930) echo Pacific/Marquesas ;;
        [+-][0-9][0-9]00)
            sg=${1%${1#?}}; hh=${1#?}; hh=${hh%??}; hh=${hh#0}; [ -n "$hh" ] || hh=0
            [ "$hh" = 0 ] && { echo Etc/UTC; return 0; }
            [ "$sg" = "+" ] && echo "Etc/GMT-$hh" || echo "Etc/GMT+$hh" ;;
        *) return 1 ;;
    esac
}
# POSIX rule at the end of the Kindle time zone file (last line of TZif v2+)
tz_kindle_rule() {
    f=$(readlink -f /etc/localtime 2>/dev/null); [ -f "$f" ] || f=/var/local/system/tz
    [ -f "$f" ] || return 1
    [ "$(dd if="$f" bs=4 count=1 2>/dev/null)" = TZif ] || return 1
    # Only v2+ files end with a POSIX rule line. v1 files (real PW6 on 5.19.5, KT6 on 5.17) end with zone abbreviations and flag bytes;
    # cutting them the same way yields a fake rule like "GMT+8:0100" (the abbreviation date prints in user logs) and a pointless background tzdata scan.
    case "$(dd if="$f" bs=1 skip=4 count=1 2>/dev/null)" in [2-9]) ;; *) return 1 ;; esac
    tail -c 64 "$f" 2>/dev/null | tr '\0' '\n' | sed '/^$/d' | tail -n 1 | tr -cd 'A-Za-z0-9<>+:,./-'
}
TZDATA=$R/system/usr/share/zoneinfo/tzdata
# Is the name in Android's tzdata (2016g; newer names may be missing)
tz_known() { [ -f "$TZDATA" ] || return 0; grep -q "$1" "$TZDATA" 2>/dev/null; }
# Find a zone with the identical rule in Android's tzdata (rare zones not in the table). tzdata format: 12-byte version + three 32-bit big-endian offsets
# (index, data, zone.tab); each index entry is 52 bytes: name 40 + offset 4 + length 4 + raw offset 4. Only the last 64 bytes of each zone's data are read.
tz_search_android() { # rule
    [ -f "$TZDATA" ] || return 1
    hex=$(dd if="$TZDATA" bs=1 skip=12 count=12 2>/dev/null | hexdump -v -e '1/1 "%02x"')
    [ "${#hex}" -eq 24 ] || return 1
    io=$((0x${hex%????????????????})); rest=${hex#????????}; dofs=$((0x${rest%????????})); n=$(( (dofs - io) / 52 ))
    [ $n -gt 0 ] && [ $n -lt 1000 ] || return 1
    want=$1
    dd if="$TZDATA" bs=4 skip=$((io / 4)) count=$((n * 13)) 2>/dev/null | hexdump -v -e '52/1 "%02x " "\n"' | while read -r l; do
        set -- $l
        [ $# -ge 48 ] || continue
        off=$(eval "echo \$((0x\${41}\${42}\${43}\${44}))"); len=$(eval "echo \$((0x\${45}\${46}\${47}\${48}))")
        [ "$len" -gt 64 ] || continue
        r=$(dd if="$TZDATA" bs=1 skip=$((dofs + off + len - 64)) count=64 2>/dev/null | tr '\0' '\n' | sed '/^$/d' | tail -n 1 | tr -cd 'A-Za-z0-9<>+:,./-')
        [ "$r" = "$want" ] || continue
        nm=; k=0
        for b in "$@"; do k=$((k + 1)); [ $k -gt 40 ] || [ "$b" = 00 ] && break; nm="$nm\\x$b"; done
        printf "$nm\n"; break
    done
}
# Current Kindle time zone -> Android zone name. $1=search: scan tzdata right away for rules not in the table (about 30 s on the emulator, so only in the background;
# the result is cached in $SYS/tzcache; the boot path uses the offset first and tz_sync_live switches to the exact name after the scan)
# On a real device (PW6 5.19.5) tzVar holds the zone name itself (KINDLE_TZ=Asia/Tokyo) and the zone file is TZif v1 without a POSIX rule:
# use the region name if present (on the emulator it only has a GMT offset; then fall through to the rule / offset below).
tz_kindle_name() {
    n=$(sed -n 's/^KINDLE_TZ=\([A-Za-z_]*\/[A-Za-z_/+-]*\)$/\1/p' /var/local/system/tzVar 2>/dev/null | head -n 1)
    [ -n "$n" ] && tz_known "$n" && echo "$n"
}
tz_android_name() {
    z=$(tz_kindle_name) && [ -n "$z" ] && { echo "$z"; return 0; }
    rule=$(tz_kindle_rule)
    if [ -n "$rule" ]; then
        z=$(tz_from_rule "$rule") && tz_known "$z" && { echo "$z"; return 0; }
        c=$(awk -v r="$rule" -F '\t' '$1 == r { print $2; exit }' $SYS/tzcache 2>/dev/null)
        [ -n "$c" ] && { echo "$c"; return 0; }
        if [ "$1" = search ]; then
            z=$(tz_search_android "$rule")
            [ -n "$z" ] && { printf '%s\t%s\n' "$rule" "$z" >> $SYS/tzcache; echo "$z"; return 0; }
            printf '%s\t%s\n' "$rule" "$(tz_from_offset "$(date +%z)")" >> $SYS/tzcache   # Record misses too, so we do not scan again
        else
            touch $W/tz.search
        fi
    fi
    tz_from_offset "$(date +%z)"
}
# Before boot: write persist.sys.timezone (init reads it from /data/property)
tz_prepare() {
    z=$(tz_android_name); [ -n "$z" ] || z=Etc/UTC
    mkdir -p $SYS/data/property
    # Once found created as a directory on the PW5 emulator (write failed with Is a directory): remove it if empty, otherwise just log
    [ -d $SYS/data/property/persist.sys.timezone ] && { rmdir $SYS/data/property/persist.sys.timezone 2>/dev/null || t "persist.sys.timezone is a non-empty dir"; }
    if [ ! -d $SYS/data/property/persist.sys.timezone ]; then
        printf '%s' "$z" > $SYS/data/property/persist.sys.timezone && chmod 600 $SYS/data/property/persist.sys.timezone
    fi
    echo "$z" > $W/tz.android
    t "timezone: kobo rule '$(tz_kindle_rule)' offset $(date +%z) -> $z"
    # Rule not in the table: scan Android's tzdata in the background; after boot (after_boot calls tz_sync_live) switch to the exact name
    [ -f $W/tz.search ] && { rm -f $W/tz.search; ( tz_android_name search >/dev/null ) </dev/null >/dev/null 2>&1 & }
    return 0
}
# At runtime (on unfreeze): if the Kobo time zone changed, tell Android (AlarmManager.setTimeZone, transaction 3 on 7.1)
tz_sync_live() {
    z=$(tz_android_name); [ -n "$z" ] || return 0
    [ "$z" = "$(cat $W/tz.android 2>/dev/null)" ] && return 0
    adb_sh "service call alarm 3 s16 $z" >/dev/null 2>&1 && { echo "$z" > $W/tz.android; t "timezone changed on Kobo -> $z"; }
}
# 12 / 24-hour format: read from the Kindle when auto; called after boot completes
time_format_apply() {
    case "${TIME_12_24:-auto}" in
        12|24) v=$TIME_12_24 ;;
        *) v=24 ;;
    esac
    [ "$(cat $SYS/data/.vd-time1224 2>/dev/null)" = "$v" ] && return 0
    adb_sh "settings put system time_12_24 $v" >/dev/null 2>&1 && echo "$v" > $SYS/data/.vd-time1224 && t "time format: ${v}h (${TIME_12_24:-auto})"
}
