#!/usr/bin/env bash
# Development only: sends Bartimaeus, from the phone, a written phrase as if you had said it,
# through the Home Assistant sandbox running on this computer. Ogion sends it to the
# pipeline, speaks the reply and keeps the conversation for the next turn (5 minutes).
# The phone must be connected with dev/connect.sh and the sandbox running
# (dev/sandbox/sandbox.sh start in the Bartimaeus repo).
#
#   dev/test-ha.sh "accendi la luce della cucina"
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/env.sh"
PKG=io.github.flongo82.ogion
# The sandbox port, the same on the computer and, thanks to adb reverse, on the phone.
PORT=8123

text="${1:-}"
if [[ -z "$text" ]]; then sed -n '2,8p' "${BASH_SOURCE[0]}"; exit 1; fi

code="$(curl -s -o /dev/null -w '%{http_code}' "http://127.0.0.1:$PORT/api/" || true)"
if [[ "$code" != "401" && "$code" != "200" ]]; then
    echo "The Home Assistant sandbox does not answer on 127.0.0.1:$PORT (response: ${code:-none})" >&2
    exit 1
fi
# The phone reaches the sandbox at 127.0.0.1: its traffic goes to the computer.
adb reverse "tcp:$PORT" "tcp:$PORT" > /dev/null

diary() { adb exec-out run-as "$PKG" sh -c 'cat files/diary.txt 2>/dev/null' || true; }
before="$(diary | wc -l)"
# The phrase goes through a shell on the phone: in single quotes, with the apostrophes escaped.
quoted="'${text//\'/\'\\\'\'}'"
# With Ogion already open, Android says it delivers the phrase to the existing screen: that's fine.
adb shell am start -n "$PKG/.MainActivity" --es test_text "$quoted" 2>&1 | grep -v -e '^Starting:' -e 'Activity not started' || true
echo "For Bartimaeus: «$text»"

for _ in $(seq 1 30); do
    sleep 1
    new="$(diary | tail -n "+$((before + 1))" | grep -E 'Reply from|Exchange with|is not connected' || true)"
    if [[ -n "$new" ]]; then echo "$new"; exit 0; fi
done
echo "No reply in the diary after 30 seconds (dev/test-audio.sh diary to see all of it)" >&2
exit 1
