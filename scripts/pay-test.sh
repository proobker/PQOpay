#!/usr/bin/env bash
# Drives a full pqopay QR payment between two phones over adb. You hold the phones;
# the script does the tapping and tells you which camera to point where.
#
#   scripts/pay-test.sh [amount in Rs]            default 1000
#   PAYER=<serial> RECEIVER=<serial> PIN=1234 scripts/pay-test.sh 500
#
# The payer needs bonds that add up to exactly the amount (bonds work like notes).
set -euo pipefail

PAYER=${PAYER:-eepvtkcmyx5pmn59}       # Xiaomi
RECEIVER=${RECEIVER:-135654053B001206} # Infinix
AMOUNT=${1:-1000}

source "$(dirname "$0")/lib/phone.sh"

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
