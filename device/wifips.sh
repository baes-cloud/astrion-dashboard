#!/system/bin/sh
# Wi-Fi upkeep on the HA100: power save follows the dock, and it never stays
# off while the remote is in use.
#
# With power save on, the radio dozes between beacons and pings to the remote
# run 40 ms on average with 200 ms spikes (2026-11-04: 42 ms avg, 205 ms max;
# off: 23 ms, 95 ms). Off costs battery, so it is off only while the remote
# is charging and back on when it's lifted. The driver turns power save back
# on after every reconnect, hence the loop rather than a one-off.

IFACE=$(getprop wifi.interface)
[ -n "$IFACE" ] || IFACE=wlan0

charging() {
    for s in ac usb wireless; do
        [ "$(cat /sys/class/power_supply/$s/online 2>/dev/null)" = 1 ] && return 0
    done
    return 1
}

# Away sleep (the app's power.away_entity): in an empty house the app writes
# "off" to its wifi_request file and this turns Wi-Fi off, "on" and it comes
# back. The app can't do it itself: Android 8.1 puts up a permission box.
# Whatever the file says, Wi-Fi comes back at boot and while the screen is lit
# or the remote is charging, so a crashed app can't leave it cut off.
REQ=/data/data/com.custom.astrion/files/wifi_request
wifi_down() { [ "$(getprop init.svc.wpa_supplicant)" != running ]; }
lit() { [ "$(cat /sys/class/leds/lcd-backlight/brightness 2>/dev/null)" != 0 ]; }
want_off() {
    [ -f $REQ ] || return 1
    r=; read -r r <$REQ
    [ "$r" = off ] && ! lit && ! charging
}

rm -f $REQ
[ "$(settings get global wifi_on)" = 0 ] && svc wifi enable && log -p i -t wifips "wifi was off at boot, on"

while :; do
    if want_off; then
        wifi_down || { svc wifi disable; log -p i -t wifips "away sleep: wifi off"; }
        # Only runs while something else has the CPU awake, so a short nap is free.
        sleep 1
        continue
    fi
    if wifi_down; then
        svc wifi enable
        log -p i -t wifips "wifi back on"
        sleep 5
    fi
    if charging; then want=off; else want=on; fi
    case "$(iw dev "$IFACE" get power_save 2>/dev/null)" in
        *": $want"*) ;;
        *": o"*) iw dev "$IFACE" set power_save "$want" && log -p i -t wifips "power save $want" ;;
    esac
    # 20 s, but answer an away-sleep request sooner.
    n=0
    while [ $n -lt 10 ] && ! want_off; do sleep 2; n=$((n + 1)); done
done
