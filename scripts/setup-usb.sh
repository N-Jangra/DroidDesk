#!/usr/bin/env bash
# Run ADB reverse so the PC client can connect to the device over USB.
# Usage: ./scripts/setup-usb.sh

set -e
adb reverse tcp:7110 tcp:7110
adb reverse tcp:7111 tcp:7111
echo "USB ports forwarded: 7110 (video), 7111 (input)."
echo "You can now start the PC client and connect via USB."
