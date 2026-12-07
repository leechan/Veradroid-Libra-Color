#!/bin/sh
set -eu

app=/mnt/onboard/.adds/Veradroid-LibraColour
mkdir -p "$app/logs"
log="$app/logs/kobo-os6-preflight.log"
. "$app/boot/lib/kobo.sh"
preflight() {
    printf 'Kobo kernel: %s\n' "$(uname -r)"
    firmware=$(awk -F, '{print $3}' /mnt/onboard/.kobo/version)
    model=$(awk -F, '{print $NF}' /mnt/onboard/.kobo/version | tr -d '\r')
    printf 'Kobo firmware: %s\n' "$firmware"
    if [ "$firmware" != 6.0.279225 ] || [ "$model" != 00000000-0000-0000-0000-000000000390 ] || [ "$(uname -r)" != 4.9.77 ]; then
        printf 'This test build requires the verified Libra Colour firmware and kernel.\n'
        return 1
    fi
    if ! unshare -m /bin/true; then
        printf 'Could not create a private mount namespace.\n'
        return 1
    fi
    printf 'Preflight passed.\n'
}
if ! preflight > "$log" 2>&1; then
    cat "$log"
    exit 1
fi
if [ "${1:-}" = check ]; then
    cat "$log"
    exit 0
fi
exec /bin/sh "$app/boot/veradroid.sh" home
