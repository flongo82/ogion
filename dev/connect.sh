#!/usr/bin/env bash
# Connects adb to the phone over Wi-Fi (wireless debugging already paired via `adb pair`).
# The connect port changes whenever wireless debugging is re-enabled, and on this network
# adb does not find it on its own (mDNS): the script scans the phone's open ports for it.
# Usage: dev/connect.sh [IP]   (without an IP it uses the last one, saved in tools/)
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/env.sh"
LAST="$OGION_ROOT/tools/phone-ip"

IP="${1:-$(cat "$LAST" 2>/dev/null || true)}"
# The Home Assistant sandbox on the computer: the phone reaches it at its 127.0.0.1:8123.
# The link is lost every time adb reconnects, so it is set up again here.
sandbox() { adb -s "$1" reverse tcp:8123 tcp:8123 > /dev/null && echo "Home Assistant sandbox reachable from the phone at 127.0.0.1:8123."; }
if [[ -z "$IP" ]]; then
    echo "Usage: $0 phone-IP (you find it in Developer options → Wireless debugging)" >&2
    exit 1
fi
serial="$(adb devices | grep -o "^$IP:[0-9]*[[:space:]]device" | cut -f1 || true)"
if [[ -n "$serial" ]]; then
    echo "Already connected to $IP."
    sandbox "$serial"
    exit 0
fi

echo "Looking for the wireless debugging port on $IP..."
export IP
PORTS=$(seq 30000 65535 | xargs -P 400 -I{} bash -c \
    'timeout 0.4 bash -c "</dev/tcp/$IP/{}" 2>/dev/null && echo {}; exit 0' | sort -n)
for port in $PORTS; do
    if timeout 15 adb connect "$IP:$port" | grep -q "^connected"; then
        adb devices | grep -q "^$IP:$port[[:space:]]device" || { adb disconnect "$IP:$port" >/dev/null; continue; }
        echo "$IP" > "$LAST"
        echo "Connected to $IP:$port."
        sandbox "$IP:$port"
        exit 0
    fi
    adb disconnect "$IP:$port" >/dev/null 2>&1 || true
done
echo "No adb port open on $IP: is wireless debugging on and is the phone on the same network?" >&2
exit 1
