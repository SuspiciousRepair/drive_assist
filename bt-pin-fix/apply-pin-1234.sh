#!/bin/bash
# Makes the head unit's Bluetooth auto-pairing PIN 1234 instead of 0000, to
# match the vLinker MC+ dongle's PIN. See docs/field-history.md, "Bluetooth
# OBD2 Pairing", for why.
#
# How: copies the car's own /system/etc/bluetooth/btDefSetting.json to
# /data/local/bt-pin, changes pairingCode 0000 -> 1234 in the copy, and
# bind-mounts the copy over the original. Nothing under /system is written.
# A reboot removes the mount; revert-pin-0000.sh removes it now.
#
# Usage:
#   ./apply-pin-1234.sh [CAR_IP]
#   Example: ./apply-pin-1234.sh <CAR_IP>
#   BT_RESTART=0 ./apply-pin-1234.sh   # do not restart the Bluetooth service
#
# Reversible: run revert-pin-0000.sh (same folder) right after pairing.
set -e

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
. "$HERE/common.sh"

connect "$1"

echo "==> taking off any earlier PIN mount"
adb shell "$UNMOUNT_LOOP"

# The file under the mount must be the factory one, with one 0000 line. If it
# says 1234, an old version of this script wrote /system: restore that first.
n=$(adb shell "grep -c '\"pairingCode\": \"0000\"' $TARGET" | tr -d '\r')
if [ "$n" != "1" ]; then
  echo "Error: $TARGET does not have exactly one \"pairingCode\": \"0000\" line."
  adb shell "grep pairingCode $TARGET"
  echo "Nothing was changed. Do not continue on this firmware without checking the file."
  exit 1
fi

echo "==> making the 1234 copy in $DIR"
# The copy gets the original's SELinux label (system_file), or the Bluetooth
# daemon is denied when it reads it.
adb shell "mkdir -p $DIR && chmod 755 $DIR \
  && sed 's/\"pairingCode\": \"0000\"/\"pairingCode\": \"1234\"/' $TARGET > $COPY \
  && chmod 644 $COPY && chcon u:object_r:system_file:s0 $COPY"

n=$(adb shell "grep -c '\"pairingCode\": \"1234\"' $COPY" | tr -d '\r')
if [ "$n" != "1" ]; then
  echo "Error: the copy does not say 1234. Removing it; nothing is mounted."
  adb shell "rm -rf $DIR"
  exit 1
fi

echo "==> mounting the copy over $TARGET"
adb shell "mount -o bind $COPY $TARGET"

show
restart_bluetooth

echo "==> done. Pair the dongle now, then run revert-pin-0000.sh."
