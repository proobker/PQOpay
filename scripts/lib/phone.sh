# Shared adb helpers for driving pqopay on real phones. Source it; needs adb and python.
# Buttons are found by their text through uiautomator, so any screen size works.

export MSYS_NO_PATHCONV=1
PKG=${PKG:-com.pqopay.app}
PIN=${PIN:-1234}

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
texts(){ ui "$1" | python -c "$TEXTS_PY" | tr -d '\r'; }

# tap <device> <text>...: reads the screen once, then sends every tap in one adb call,
# so typing a PIN or an amount takes one dump instead of one per key.
tap() {
    local dev=$1; shift
    local cmds missing
    missing=$(mktemp)
    cmds=$(ui "$dev" | python -c "$FIND_PY" "$@" 2>"$missing") || {
        echo "   can't find \"$(cat "$missing")\" on $dev"; rm -f "$missing"; texts "$dev"; exit 1; }
    rm -f "$missing"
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

# Some phones (Xiaomi without "USB debugging (Security settings)") refuse adb taps.
can_tap() { ! adb -s "$1" shell input keyevent 0 2>&1 | grep -q INJECT_EVENTS; }

# Opens pqopay on its home screen, unlocking with $PIN. Exits (the subshell) on failure.
open_home() {
    local dev=$1
    adb -s "$dev" shell input keyevent KEYCODE_WAKEUP 2>/dev/null
    if adb -s "$dev" shell dumpsys window | grep -q "isKeyguardShowing=true"; then
        echo "   $dev is on the lock screen: unlock it, then run this again"; exit 1
    fi
    adb -s "$dev" shell am force-stop $PKG
    adb -s "$dev" shell am start -n $PKG/.MainActivity >/dev/null
    # pqopay's own PIN prompt, not the phone's lock screen (some greet with "Namaste" too)
    case $(wait_for "$dev" 20 "Enter your PIN*" "Money that works*" "BALANCE") in
        "Enter your PIN*")
            mapfile -t pin < <(keys "$PIN"); tap "$dev" "${pin[@]}"
            wait_for "$dev" 10 "BALANCE" >/dev/null || { echo "   PIN refused on $dev"; exit 1; } ;;
        "Money that works*") echo "   $dev hasn't signed up yet: do that in the app first"; exit 1 ;;
        "BALANCE") ;;
        *) echo "   pqopay didn't come up on $dev; is the phone on its lock screen?"; exit 1 ;;
    esac
}

balance()     { texts "$1" | grep -o 'BALANCE | Rs | [^|]*' | sed 's/BALANCE | Rs | /Rs /; s/ *$//'; }
status_line() { texts "$1" | grep -o 'All synced\|[0-9]* changes\? waiting to sync\|Not set up yet\|Couldn.t reach[^|]*' | head -1; }
