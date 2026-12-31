#!/usr/bin/env bash
# Cleanly disables wireless ADB (and optionally USB ADB) on one or more HA100
# remotes while keeping the outbound egress firewall (/vendor/bin/adbfw.sh)
# active on boot, and disables the host PC's ADB-based astrion-health timers so they
# don't fire false offline alerts.
#
#   usage:
#     device/disable-adb.sh [-n] [--all] [--keep-timers] <ip> [<ip> ...]
#       -n             dry run (print commands, change nothing)
#       --all          also disable USB debugging (adb_enabled=0, stop adbd);
#                      default disables wireless TCP 5555 only, keeping USB
#                      as a bootloop-rescue & sideload lifeline
#       --keep-timers  don't disable astrion-health-{quick,daily}.timer on host
#
# Re-enabling later:
#   - If wireless-only was disabled: plug the remote into the host PC over USB
#     (install.sh only takes an IP, so put adbwifi.rc back by hand):
#       adb -s <serial> shell mount -o rw,remount /vendor
#       adb -s <serial> push device/adbwifi.rc /vendor/etc/init/adbwifi.rc
#       adb -s <serial> shell chmod 644 /vendor/etc/init/adbwifi.rc
#       adb -s <serial> reboot
#   - If --all was used: on the remote hold Mute -> Settings -> Developer
#     options -> enable USB debugging, then plug into USB.
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
usage() { sed -n '2,/^set /p' "$0" | sed '$d'; }

DRY=0
DISABLE_USB=0
KEEP_TIMERS=0
IPS=()
while [ $# -gt 0 ]; do
  case $1 in
    -n) DRY=1 ;;
    --all) DISABLE_USB=1 ;;
    --keep-timers) KEEP_TIMERS=1 ;;
    -h|--help) usage; exit 0 ;;
    -*) echo "unknown option $1" >&2; exit 2 ;;
    *) IPS+=("$1") ;;
  esac
  shift
done
[ ${#IPS[@]} -gt 0 ] || { usage >&2; exit 2; }

run() { echo "+ $*"; [ $DRY -eq 1 ] || "$@"; }

if [ $KEEP_TIMERS -eq 0 ]; then
  echo "== Disabling host astrion-health timers (ADB-dependent)"
  run systemctl --user disable --now astrion-health-quick.timer astrion-health-daily.timer
fi

for IP in "${IPS[@]}"; do
  case $IP in *:*) TARGET=$IP ;; *) TARGET=$IP:5555 ;; esac
  echo "== Disabling ADB on $TARGET (usb=$([ $DISABLE_USB -eq 1 ] && echo off || echo keep))"
  [ $DRY -eq 1 ] || adb connect "$TARGET" >/dev/null
  run adb -s "$TARGET" shell "mount -o rw,remount /vendor"
  run adb -s "$TARGET" push "$HERE/adbwifi-off.rc" /vendor/etc/init/adbwifi.rc
  run adb -s "$TARGET" shell "chmod 644 /vendor/etc/init/adbwifi.rc; restorecon /vendor/etc/init/adbwifi.rc 2>/dev/null; sync; mount -o ro,remount /vendor"

  if [ $DISABLE_USB -eq 1 ]; then
    # Turning off both TCP and USB adb drops the current session immediately.
    run adb -s "$TARGET" shell "nohup sh -c 'sleep 1; setprop persist.adb.tcp.port -1; setprop service.adb.tcp.port -1; settings put global adb_enabled 0; setprop persist.sys.usb.config none; setprop sys.usb.config none; stop adbd' >/dev/null 2>&1 &"
  else
    # Turning off TCP 5555 only drops this Wi-Fi adb session; USB remains active.
    # `restart` only exists in .rc files, so ask init through ctl.restart.
    run adb -s "$TARGET" shell "nohup sh -c 'sleep 1; setprop persist.adb.tcp.port -1; setprop service.adb.tcp.port -1; setprop ctl.restart adbd' >/dev/null 2>&1 &"
  fi
  [ $DRY -eq 1 ] || adb disconnect "$TARGET" >/dev/null 2>&1 || true
done

echo "Done. Outbound firewall (/vendor/bin/adbfw.sh) stays active on boot."
