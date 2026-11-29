#!/bin/bash
# Undoes apply-pin-1234.sh: unmounts the 1234 copy and deletes it, so the car
# sees its own /system file again (pairingCode 0000). A paired dongle stays
# paired: Android keeps its bond key, not the PIN.
#
# Usage:
#   ./revert-pin-0000.sh [CAR_IP]
#   Example: ./revert-pin-0000.sh <CAR_IP>
#   BT_RESTART=0 ./revert-pin-0000.sh   # do not restart the Bluetooth service
set -e

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
. "$HERE/common.sh"

connect "$1"

echo "==> unmounting the PIN copy"
adb shell "$UNMOUNT_LOOP"

echo "==> deleting $DIR"
adb shell "rm -rf $DIR"

show
restart_bluetooth

if adb shell "grep -q '\"pairingCode\": \"1234\"' $TARGET"; then
  echo "WARNING: $TARGET itself still says 1234. An old version of"
  echo "apply-pin-1234.sh wrote /system. Its factory content is"
  echo "bt-pin-fix/btDefSetting.json.orig."
  exit 1
fi
echo "==> done. The car sees the factory pairingCode (0000)."
