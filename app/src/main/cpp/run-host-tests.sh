#!/bin/sh
set -eu
ROOT=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
OUTPUT="$ROOT/.voice-tx-device-mute-test"
trap 'rm -f "$OUTPUT"' EXIT
c++ -std=c++17 -Wall -Wextra -Werror -I"$ROOT" \
    "$ROOT/voice_tx_device_mute.cpp" "$ROOT/tests/voice_tx_device_mute_test.cpp" -o "$OUTPUT"
"$OUTPUT"
