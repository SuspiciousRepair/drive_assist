# Shared by apply-pin-1234.sh and revert-pin-0000.sh. Not run by itself.
#
# The PIN change is a bind mount: a copy of the car's own btDefSetting.json,
# with pairingCode 1234, is kept in $DIR and mounted over the /system file.
# Nothing under /system is written. A reboot removes the mount by itself.

TARGET=/system/etc/bluetooth/btDefSetting.json
DIR=/data/local/bt-pin
COPY=$DIR/btDefSetting.json

# The car's Bluetooth daemon (gocsdk) runs in the global mount namespace, as
# does a root adb shell, so a mount made here is the one it sees.

# A target can be mounted more than once; take every layer off.
UNMOUNT_LOOP="while grep -q ' $TARGET ' /proc/self/mountinfo; do umount -l $TARGET || break; done"

connect() {
  local car="${1:-${CAR_IP:-}}"
  if [ -n "$car" ]; then
    [[ "$car" != *":"* ]] && car="${car}:5555"
    echo "==> connecting to the car at $car"
    adb connect "$car"
    export ANDROID_SERIAL="$car"
  else
    echo "==> checking existing adb connection..."
    if ! adb get-state >/dev/null 2>&1; then
      echo "Error: No car IP supplied and no active ADB connection found."
      echo "Usage: $0 <CAR_IP>"
      exit 1
    fi
  fi
  if [ "$(adb shell id -u | tr -d '\r')" != "0" ]; then
    echo "Error: adb shell on the car is not root. This needs a root adb shell."
    exit 1
  fi
}

restart_bluetooth() {
  if [ "${BT_RESTART:-1}" = "0" ]; then
    echo "==> BT_RESTART=0: Bluetooth service not restarted"
    return
  fi
  echo "==> restarting the Bluetooth service (not a full reboot)"
  adb shell svc bluetooth disable
  sleep 2
  adb shell svc bluetooth enable
}

show() {
  echo "==> the file the car now sees:"
  adb shell "ls -lZ $TARGET; grep pairingCode $TARGET; grep ' $TARGET ' /proc/self/mountinfo | cut -d' ' -f4,5 | sed 's/^/mounted: /'" | tr -d '\r'
}
