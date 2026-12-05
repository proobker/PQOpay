#!/usr/bin/env bash
# Checks pqopay end to end and prints a PASS / FAIL / SKIP table.
#
#   scripts/check-all.sh                     tests, app build, live server, every connected phone
#   scripts/check-all.sh --relay <serial>    also: that phone hands its pending syncs to a PQRelay
#                                            hub, then confirms the server got them via the hub
#   scripts/check-all.sh --pay               also: a QR payment between two phones
#                                            (scripts/pay-test.sh; you aim the cameras)
#   scripts/check-all.sh --skip-tests        leave out the Gradle unit tests
#
#   SERVER=https://pqopay.onrender.com  PIN=1234  PAYER=<serial> RECEIVER=<serial>
#
# Exits 1 if anything failed.
set -uo pipefail
cd "$(dirname "$0")/.."
source scripts/lib/phone.sh

SERVER=${SERVER:-https://pqopay.onrender.com}
APK=app/build/outputs/apk/debug/app-debug.apk
RELAY_PHONE=""
RUN_PAY=0
RUN_TESTS=1
while [ $# -gt 0 ]; do
    case $1 in
        --relay) RELAY_PHONE=${2:?--relay needs a phone serial}; shift ;;
        --pay) RUN_PAY=1 ;;
        --skip-tests) RUN_TESTS=0 ;;
        -h|--help) sed -n 2,15p "$0"; exit 0 ;;
        *) echo "unknown option $1"; exit 2 ;;
    esac
    shift
done

RESULTS=()
pass() { RESULTS+=("PASS|$1|$2"); printf '   \033[32mPASS\033[0m  %-22s %s\n' "$1" "$2"; }
fail() { RESULTS+=("FAIL|$1|$2"); printf '   \033[31mFAIL\033[0m  %-22s %s\n' "$1" "$2"; }
skip() { RESULTS+=("SKIP|$1|$2"); printf '   \033[33mSKIP\033[0m  %-22s %s\n' "$1" "$2"; }
# Runs Gradle quietly, prints its output minus warnings, and keeps Gradle's exit code.
gradle() {
    local out rc
    out=$(./gradlew --console=plain -q "$@" 2>&1); rc=$?
    grep -v '^w:\|SLF4J' <<<"$out" || true
    return $rc
}

# ---------------------------------------------------------------- code
if [ $RUN_TESTS = 1 ]; then
    say "Unit tests (core, server, sdk)"
    rm -rf core/build/test-results server/build/test-results sdk/build/test-results
    gradle :core:test :server:test :sdk:testDebugUnitTest >/dev/null
    read -r total failed < <(cat core/build/test-results/test/*.xml server/build/test-results/test/*.xml         sdk/build/test-results/testDebugUnitTest/*.xml 2>/dev/null |
        grep -o '<testsuite [^>]*' | python -c '
import re, sys
t = f = 0
for line in sys.stdin:
    t += int(re.search(r"tests=\"(\d+)\"", line).group(1))
    f += int(re.search(r"failures=\"(\d+)\"", line).group(1)) + int(re.search(r"errors=\"(\d+)\"", line).group(1))
print(t, f)' | tr -d '\r')
    if [ "${total:-0}" -gt 0 ] && [ "$failed" = 0 ]; then pass "unit tests" "$total passed"
    else fail "unit tests" "${failed:-?} of ${total:-?} failed (see */build/reports/tests)"; fi
fi

say "App build (server $SERVER)"
if gradle :app:assembleDebug -PserverUrl="$SERVER" >/dev/null && [ -f "$APK" ]; then
    pass "app build" "$(du -h "$APK" | cut -f1) APK"
else
    fail "app build" "./gradlew :app:assembleDebug failed"
fi
if grep -q '^relayHubPassword=.' local.properties 2>/dev/null; then
    pass "relay hub key" "set in local.properties (app can join hubs itself)"
else
    skip "relay hub key" "relayHubPassword not in local.properties: phones must join the hub Wi-Fi by hand"
fi

# ---------------------------------------------------------------- server
say "Live server"
issuer=$(curl -s --max-time 90 "$SERVER/v1/issuer")   # a sleeping free instance takes ~50 s
if currency=$(python -c 'import sys, json; d = json.loads(sys.argv[1]); print(d["currency"] + ", max " + str(d["maxHops"]) + " hops")' "$issuer" 2>/dev/null | tr -d '\r'); then
    pass "server up" "$currency"
    smoke=$(gradle :server:smoke -PserverUrl="$SERVER")
    if grep -q "ALL GOOD" <<<"$smoke"; then
        pass "server protocol" "load, reused token, offline transfer, sync, double spend, refresh"
    else
        fail "server protocol" "$(grep -m1 FAILED <<<"$smoke")"
    fi
else
    fail "server up" "no answer from $SERVER/v1/issuer"
    skip "server protocol" "server is down"
fi

# ---------------------------------------------------------------- phones
say "Phones"
mapfile -t PHONES < <(adb devices | awk 'NR > 1 && $2 == "device" { print $1 }')
[ ${#PHONES[@]} -gt 0 ] || skip "phones" "none connected over adb"
apk_sum=$( [ -f "$APK" ] && sha256sum "$APK" | cut -c1-64 )

for dev in "${PHONES[@]}"; do
    model=$(adb -s "$dev" shell getprop ro.product.model | tr -d '\r')
    name="$model"

    path=$(adb -s "$dev" shell pm path $PKG 2>/dev/null | tr -d '\r' | sed -n 's/^package://p' | head -1)
    have=$( [ -n "$path" ] && adb -s "$dev" shell sha256sum "$path" 2>/dev/null | cut -c1-64 )
    if [ -n "$apk_sum" ] && [ "$have" != "$apk_sum" ]; then
        echo "   installing the current build on $name (Xiaomi phones ask on screen first)"
        timeout 120 adb -s "$dev" install -r "$APK" >/dev/null 2>&1
        path=$(adb -s "$dev" shell pm path $PKG 2>/dev/null | tr -d '\r' | sed -n 's/^package://p' | head -1)
        have=$( [ -n "$path" ] && adb -s "$dev" shell sha256sum "$path" 2>/dev/null | cut -c1-64 )
    fi
    if [ "$have" = "$apk_sum" ]; then pass "$name app" "current build installed"
    elif [ -n "$path" ]; then fail "$name app" "an older build; the install was declined or timed out"
    else fail "$name app" "not installed; on Xiaomi turn on Install via USB and accept the prompt"; continue; fi

    if ! can_tap "$dev"; then
        skip "$name wallet" "phone blocks adb taps (Xiaomi: Developer options > USB debugging (Security settings))"
        continue
    fi
    if out=$( (open_home "$dev") 2>&1 ); then
        st=$(status_line "$dev")
        case $st in
            Couldn*|"Not set up yet") fail "$name wallet" "$(balance "$dev") · $st" ;;
            *) pass "$name wallet" "$(balance "$dev") · ${st:-ok} · account $(texts "$dev" | grep -o '| [0-9a-f]\{4\} [0-9a-f]\{4\} [0-9a-f]\{4\} |' | tr -d '| ')" ;;
        esac
    else
        case $out in
            *"signed up"*) skip "$name wallet" "not signed up yet" ;;
            *"lock screen"*) skip "$name wallet" "phone is locked; unlock it to check the wallet" ;;
            *) fail "$name wallet" "$(tail -1 <<<"$out" | sed 's/^ *//')" ;;
        esac
    fi
done

# ---------------------------------------------------------------- relay
if [ -n "$RELAY_PHONE" ]; then
    say "Relay: $RELAY_PHONE -> PQRelay hub -> gateway -> server"
    if ! can_tap "$RELAY_PHONE"; then
        skip "relay" "$RELAY_PHONE blocks adb taps"
    elif ! (open_home "$RELAY_PHONE") >/dev/null 2>&1; then
        fail "relay" "couldn't open pqopay on $RELAY_PHONE"
    elif ! texts "$RELAY_PHONE" | grep -q "Via relay"; then
        skip "relay" "nothing waiting to sync on $RELAY_PHONE (make an offline payment first, don't sync)"
    else
        tap "$RELAY_PHONE" "Via relay"
        echo "   if Android asks to connect to PQRelay-Hub1, tap it and Connect"
        r=$(wait_for "$RELAY_PHONE" 90 "Handed to the relay*" "No internet. Handed*" "no relay hub*" "not on a relay*" "the hub said*" "*storage is full*")
        case $r in
            *Handed*)
                pass "relay hand-off" "the hub accepted and stored the sealed packet"
                echo "   giving the hub and gateway 45 s to reach the server"
                sleep 45
                tap "$RELAY_PHONE" "Sync"
                case $(wait_for "$RELAY_PHONE" 120 "Already up to date" "Synced*" "No internet*" "Can't reach*") in
                    "Already up to date") pass "relay delivery" "the server already had it when the phone synced: it came through the hub" ;;
                    "Synced*") fail "relay delivery" "the server only got it now, from the phone; the hub didn't deliver within 45 s" ;;
                    *) skip "relay delivery" "the phone has no internet to confirm; check the server log for 'via ESP32HTTPClient'" ;;
                esac ;;
            "") fail "relay hand-off" "no answer within 90 s (prompt not approved?)" ;;
            *) fail "relay hand-off" "$(texts "$RELAY_PHONE" | grep -o 'no relay hub[^|]*\|not on a relay[^|]*\|the hub said[^|]*\|[^|]*storage is full[^|]*' | head -1)" ;;
        esac
    fi
fi

# ---------------------------------------------------------------- payment
if [ $RUN_PAY = 1 ]; then
    say "QR payment between two phones"
    if bash scripts/pay-test.sh "${AMOUNT:-1000}"; then pass "QR payment" "paid offline, received and synced"
    else fail "QR payment" "see the output above"; fi
fi

# ---------------------------------------------------------------- summary
say "Summary"
failed=0
for r in "${RESULTS[@]}"; do
    IFS='|' read -r st what detail <<<"$r"
    case $st in PASS) c=32 ;; FAIL) c=31; failed=$((failed + 1)) ;; *) c=33 ;; esac
    printf '   \033[%sm%s\033[0m  %-22s %s\n' "$c" "$st" "$what" "$detail"
done
echo
if [ $failed = 0 ]; then echo "   everything checked works"; else echo "   $failed check(s) failed"; fi
exit $(( failed > 0 ))
