#!/usr/bin/env bash
# Development only: keeps the bridge open between the phone and the Home Assistant sandbox
# on the computer (adb reverse of port 8123), until it is stopped with Ctrl+C.
# The bridge is lost every time adb reconnects to the phone, even when the phone still
# shows as connected: here it is checked every 3 seconds and, if missing, set up again.
# The phone must be connected first with dev/connect.sh.
#
#   dev/ha-bridge.sh
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/env.sh"
PORT=8123

echo "Bridge to the sandbox on port $PORT: checking it every 3 seconds (Ctrl+C to stop)."
while true; do
    for serial in $(adb devices | awk 'NR > 1 && $2 == "device" {print $1}'); do
        if ! adb -s "$serial" reverse --list 2>/dev/null | grep -q "tcp:$PORT tcp:$PORT"; then
            if adb -s "$serial" reverse "tcp:$PORT" "tcp:$PORT" > /dev/null 2>&1; then
                echo "$(date +%T) bridge set up again with $serial"
            fi
        fi
    done
    sleep 3
done
