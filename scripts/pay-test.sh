#!/usr/bin/env bash
# Drives a full pqopay QR payment between two phones over adb. You hold the phones;
# the script does the tapping and tells you which camera to point where.
#
#   scripts/pay-test.sh [amount in Rs]            default 1000
#   PAYER=<serial> RECEIVER=<serial> PIN=1234 scripts/pay-test.sh 500
#
# The payer needs bonds that add up to exactly the amount (bonds work like notes).
set -euo pipefail
export MSYS_NO_PATHCONV=1

PAYER=${PAYER:-cabyyt89dqw86pv4}       # Redmi
RECEIVER=${RECEIVER:-135654053B001206} # Infinix
PIN=${PIN:-1234}
AMOUNT=${1:-1000}
PKG=com.pqopay.app

# For each text in argv (a trailing * matches a prefix) prints "input tap x y;" for the
# last node with that text on screen (the button, when a title shares the word). Exits 1
# naming the first text it can't find.
FIND_PY='
import re, sys, html
nodes = [(html.unescape(m.group(1)), tuple(map(int, m.groups()[1:])))
         for m in re.finditer(r"<node [^>]*?text=\"([^\"]*)\"[^>]*?bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"", sys.stdin.read())]
out = []
for want in sys.argv[1:]:
    hits = [b for t, b in nodes if t == want or (want.endswith("*") and t.startswith(want[:-1]))]
    if not hits:
        print(want, file=sys.stderr); sys.exit(1)
    x1, y1, x2, y2 = hits[-1]
    out.append(f"input tap {(x1 + x2) // 2} {(y1 + y2) // 2};")
print(" ".join(out))
'
TEXTS_PY='
import re, sys, html
print(" | ".join(html.unescape(t) for t in re.findall(r"text=\"([^\"]+)\"", sys.stdin.read())))
'

say()  { printf '\n\033[1m>> %s\033[0m\n' "$*"; }
# One round trip: dump the screen and print it.
ui()   { adb -s "$1" shell "uiautomator dump --compressed /sdcard/pqo-ui.xml >/dev/null 2>&1; cat /sdcard/pqo-ui.xml" 2>/dev/null || true; }
texts(){ ui "$1" | python -c "$TEXTS_PY"; }

# tap <device> <text>...: reads the screen once, then sends every tap in one adb call,
# so typing a PIN or an amount takes one dump instead of one per key.
tap() {
    local dev=$1; shift
    local cmds
    cmds=$(ui "$dev" | python -c "$FIND_PY" "$@" 2>/tmp/pqo-missing) || {
        echo "   can't find \"$(cat /tmp/pqo-missing)\" on $dev"; texts "$dev"; exit 1; }
    adb -s "$dev" shell "$cmds"
}

# Splits "1234" into separate key labels for tap.
keys() { local s=$1 i; for ((i = 0; i < ${#s}; i++)); do printf '%s\n' "${s:i:1}"; done; }

# wait_for <device> <seconds> <text> [<text>...]: echoes the first text that shows up.
wait_for() {
    local dev=$1 secs=$2; shift 2
    local end=$((SECONDS + secs)) xml t
    while [ $SECONDS -lt $end ]; do
        xml=$(ui "$dev")
        for t in "$@"; do
            if python -c "$FIND_PY" "$t" <<<"$xml" >/dev/null 2>&1; then echo "$t"; return 0; fi
        done
        sleep 0.2
    done
    return 1
}

open_home() {
    local dev=$1
    adb -s "$dev" shell input keyevent KEYCODE_WAKEUP
    if adb -s "$dev" shell dumpsys window | grep -q "isKeyguardShowing=true"; then
        echo "   $dev is on the lock screen: unlock it, then run this again"; exit 1
    fi
    adb -s "$dev" shell am force-stop $PKG
    adb -s "$dev" shell am start -n $PKG/.MainActivity >/dev/null
    case $(wait_for "$dev" 20 "Namaste*" "Money that works*" "BALANCE") in
        "Namaste*")
            mapfile -t pin < <(keys "$PIN"); tap "$dev" "${pin[@]}"
            wait_for "$dev" 10 "BALANCE" >/dev/null || { echo "   PIN refused on $dev"; exit 1; } ;;
        "Money that works*") echo "   $dev hasn't signed up yet: do that in the app first"; exit 1 ;;
        "BALANCE") ;;
        *) echo "   pqopay didn't open on $dev"; exit 1 ;;
    esac
}

balance() { texts "$1" | grep -o 'BALANCE | Rs | [^|]*|[^|]*' | sed 's/BALANCE | //; s/ | //g'; }

say "Opening pqopay on both phones"
open_home "$PAYER" & p1=$!
open_home "$RECEIVER" & p2=$!
wait $p1 && wait $p2 || exit 1
echo "   payer    $PAYER: $(balance "$PAYER")"
echo "   receiver $RECEIVER: $(balance "$RECEIVER")"

say "Receiver asks for Rs $AMOUNT"
tap "$RECEIVER" "Receive"
wait_for "$RECEIVER" 10 "Show code" >/dev/null
mapfile -t digits < <(keys "$AMOUNT"); tap "$RECEIVER" "${digits[@]}" "Show code"
wait_for "$RECEIVER" 10 "Step 1 of 2*" >/dev/null

tap "$PAYER" "Pay"
wait_for "$PAYER" 10 "Scan the code*" >/dev/null
say "AIM: point the PAYER's camera ($PAYER) at the RECEIVER's screen ($RECEIVER)"
wait_for "$PAYER" 120 "YOU'RE PAYING" >/dev/null || { echo "   the payer never read the code"; exit 1; }
echo "   payer read the request: $(texts "$PAYER" | grep -o "YOU'RE PAYING[^|]*|[^|]*|[^|]*")"

say "Payer signs the bonds over"
tap "$PAYER" "Pay"
wait_for "$PAYER" 30 "Hold this up*" >/dev/null || { echo "   payment failed:"; texts "$PAYER"; exit 1; }

tap "$RECEIVER" "They've scanned it"
wait_for "$RECEIVER" 10 "Step 2 of 2*" >/dev/null
say "AIM: now point the RECEIVER's camera ($RECEIVER) at the PAYER's moving code ($PAYER), about 20 cm"
case $(wait_for "$RECEIVER" 180 "Received" "Payment refused") in
    "Received") say "RECEIVED offline" ;;
    "Payment refused") say "REFUSED"; texts "$RECEIVER"; exit 1 ;;
    *) echo "   timed out waiting for the receiver"; exit 1 ;;
esac

tap "$RECEIVER" "Done"
tap "$PAYER" "Done"

say "Syncing both with the server (the first call can take ~50 s if it was asleep)"
tap "$RECEIVER" "Sync"
tap "$PAYER" "Sync"
for dev in "$RECEIVER" "$PAYER"; do
    wait_for "$dev" 90 "All synced" "Synced*" "Can't reach*" >/dev/null || true
done
sleep 2
echo "   payer    $PAYER: $(balance "$PAYER")  · $(texts "$PAYER" | grep -o 'synced[^|]*\|Synced[^|]*\|waiting to sync[^|]*\|Can.t reach[^|]*' | head -1)"
echo "   receiver $RECEIVER: $(balance "$RECEIVER")  · $(texts "$RECEIVER" | grep -o 'synced[^|]*\|Synced[^|]*\|waiting to sync[^|]*\|Can.t reach[^|]*' | head -1)"
