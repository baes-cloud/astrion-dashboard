# Battery life

What the app does to save power, what you can tune, and the device-side steps
(making it the home app, retiring Key Mapper and the stock HaRemote app) that
the app can't do for itself.

## What the app does

- **Docked means plugged in.** The remote counts as docked once it has been
  plugged in for `dock_debounce_seconds`, and stays docked through contact
  drops shorter than `undock_debounce_seconds`. Whether the dock is actually
  charging it is tracked separately as **`dock_fault`** (see below) and shown
  on the screensaver. Docked used to also require charging, so a remote on a
  dirty or badly seated dock counted as undocked: its screen went off after
  the timeout, Android slept, and the remote dropped off the network while
  sitting on its dock (the 16 Oct outage). Now a bad dock keeps the screen on
  and tells you about it.
- **One state machine decides.** Dock, screensaver, keep-on, backlight,
  motion-wake and the HA filter all come from `power/PowerMachine.kt`, a pure
  function of the inputs (plug and charge, screen, touches and keys, a
  ringing alarm, time). Its behaviour is pinned down as a table in
  `PowerMachineTest`: pogo bounce, bad dock, pick-up, alarm, screen off.
- **A ringing alarm holds the screen on, nothing else does off the dock.**
  A ringing alarm (or an alert with `severity: alarm`) keeps the screen on
  until it stops or is hidden. A `warning` alert wakes the screen once and
  the normal timeout then applies.
- **The wake word follows the dock.** `voice.wake_word` is `"docked"`
  (default: listening on the dock and for `wake_word_undocked_minutes`, 10,
  after it leaves; a pogo bounce doesn't count as leaving), `"always"`, or
  anything else for off. It also needs the mic permission and HA connected.
  While it listens the app holds a partial wake lock, since the CPU has to
  keep streaming the mic to HA.
- **Motion-wake is time-limited.** The accelerometer that wakes the screen
  when you pick the remote up listens for `motion_wake_minutes` after the
  screen goes off, and never on the dock. On the HA100 it is *not* a wake-up
  sensor (`dumpsys sensorservice` shows flags `0x0`), so it only sees a
  pick-up while the CPU is already awake (the wake word, off the dock); on a
  device with a wake-up accelerometer it would otherwise keep the SoC from
  ever sleeping.
- **The screen actually turns off.** The stock HaRemote app writes the
  system screen timeout as "never" (2147483647), so an undocked remote stayed
  lit until it ran flat: measured at 6% an hour with the screen on and
  everything else under 1 mAh. The app now holds the timeout at
  `screen_timeout_seconds` and puts it back whenever something changes it.
  Needs a one-off grant per remote:
  `adb shell appops set com.custom.astrion WRITE_SETTINGS allow`.
- **Screensaver off the dock too.** Put down off the dock, a dimmed
  screensaver comes up after `screensaver.undocked_idle_seconds` (90), and
  the screen then goes off at the timeout. Docked, it is as before.
- **Quiet HA connection with the screen off.** After `screen_off_filter_seconds`
  dark, the HA subscription narrows to the alarm's and the alerts' entities.
  Only with the screen off: the docked screensaver keeps the full
  subscription, so touching it brings the dashboard back without
  re-downloading every entity.
  Otherwise every change in HA (the floorplan's radar sensors alone send
  several a second) wakes the Wi-Fi radio and the CPU all night. Waking the
  screen re-subscribes to everything; the snapshot that brings refreshes
  whatever was missed.
- **Nothing runs while HA is quiet.** Entity updates are published when they
  arrive instead of by a loop every 120 ms, and there's one heartbeat (OkHttp's
  WebSocket ping, every 30 s) instead of two.
- **The screensaver draws less.** The dashboard underneath stays alive (so a
  wake is instant) but isn't drawn, and the screensaver samples HA once a
  second with its clock rather than redrawing on every update.

## `power` block in dashboard.json

All keys are optional.

```json
"power": {
  "motion_wake_minutes": 5,
  "screen_off_filter_seconds": 30,
  "screen_off_entities": [],
  "dock_debounce_seconds": 5,
  "screen_timeout_seconds": 120,
  "report_entity": "sensor.lounge_remote_battery",
  "report_name": "Lounge remote battery"
}
```

| Key | Default | |
|---|---|---|
| `motion_wake_minutes` | 5 | How long after the screen goes off a pick-up still wakes it. `0` turns motion-wake off; `-1` keeps it on as long as the screen is off (the old behaviour, and the old drain). |
| `screen_off_filter_seconds` | 30 | How long the screen must be off before the HA subscription narrows. `-1` never narrows. |
| `screen_off_entities` | – | Extra entities to keep live with the screen off, on top of the alarm's and alerts'. |
| `dock_debounce_seconds` | 5 | How long it must be plugged in before it counts as docked. |
| `undock_debounce_seconds` | 0 | How long it must be unplugged before it counts as undocked, so pogo-pin bounce doesn't undock it. A key press or touch while unplugged undocks it at once (it's been picked up). |
| `screen_timeout_seconds` | 120 | The system screen timeout, enforced (see above). Docked, the screen stays on regardless. `0` leaves the setting alone; `-1` never times out, so an undocked remote stays on its screensaver all night (about 6% an hour). |
| `report_entity` | – | Publish this remote's battery to HA under this id (see below). Give each remote its own, in `device.json`. |
| `report_name` | – | Friendly name for that entity. |

### Per-remote settings: device.json

`dashboard.json` is the shared layout, and the same file can be pushed to
every remote. Anything that differs per remote goes in
`/sdcard/astrion/device.json`, whose top-level blocks are laid over
dashboard.json's one level deep (a key in device.json's `power` block
replaces that key only). It applies over the bundled layout too, so a remote
keeps its identity even if its dashboard.json is missing or broken.

```json
{ "power": { "report_entity": "sensor.club_remote_113_battery", "report_name": "Club remote 113" } }
```

The repo keeps one per remote: `device/config/device-113.json` and
`device-141.json`. Push with
`adb push device/config/device-113.json /sdcard/astrion/device.json`.

The app reads both files at start-up, before anything else runs, and watches
the folder: saving or pushing either file applies it within a second, no
restart needed.

device.json can also say where Home Assistant is, in place of the URL and
token compiled in from `secrets.properties`:

```json
{ "ha": { "url": "http://192.0.2.10:8123", "token": "<long-lived access token>" } }
```

Either key may be left out. It is read when the app starts, so restart the
app after changing it (`adb shell am force-stop com.custom.astrion`), and on
a first install it only applies once the storage permission has been granted.
The file sits on shared storage, so give the remote a token for its own,
non-admin Home Assistant user.

### Away sleep

```json
{ "power": { "away_entity": "binary_sensor.house_empty", "away_after_minutes": 30, "away_check_in_minutes": 60 } }
```

| Key | Default | |
|---|---|---|
| `away_entity` | – | An HA binary sensor that is `on` while the house looks empty. Unset: no away sleep. |
| `away_after_minutes` | 30 | Screen off this long, off the dock, before Wi-Fi goes off. |
| `away_check_in_minutes` | 60 | How often Wi-Fi comes back for up to a minute, to report the battery and re-read `away_entity`. |

Wi-Fi is nearly all of the idle cost: every packet wakes the CPU. With it off
the remote can't hear HA, so alarms, alerts and the doorbell don't reach it
until it wakes: only point this at a sensor that means nobody is there. The
screen coming on, the dock's contacts or the sensor going `off` at a check-in
ends it. While it lasts the battery sensor carries `away_sleep: true`, so a
monitor can tell it from a fault. `device/wifips.sh` does the
actual switching, so it must be installed; without it Wi-Fi just stays on.

### Battery in Home Assistant

With `report_entity` set, the remote posts its battery to HA (`POST
/api/states`) whenever it changes and on every reconnect. The state is the
percentage, and the attributes are `plugged`, `charging`, `status`
(`charging` / `full` / `discharging` / `not_charging`), `docked` and
**`dock_fault`**. It is posted again whenever `docked` changes. `dock_fault` is true when the remote is plugged in but not
charging, or "charging" while its level has fallen 3 points since it was
docked (`dock_draining`), i.e. sitting on the dock wrong or with dirty or
worn pins: the second case is what 141 did on 4 Oct, 68% down to 42% while
reporting charging, with dozens of plug/unplug flickers a day. An automation can then tell you:

```yaml
- alias: Remote on its dock but not charging
  triggers:
    - trigger: template
      value_template: "{{ state_attr('sensor.lounge_remote_battery', 'dock_fault') }}"
      for: "00:02:00"
  actions:
    - action: notify.notify
      data:
        message: "The lounge remote is on its dock but isn't charging. Reseat it."
```

States set this way vanish when HA restarts until the remote next reconnects
(it does so on its own within a minute).

## Making it the home app

The stock HaRemote app is the launcher today, and Key Mapper is the way back
to it and into Settings. Both run all the time. HaRemote in particular is
built to hold its own HA connection subscribed to every state change, with
full old and new states, so it may well be using more battery than this app.
Check with the diagnostics below.

Once this app is the launcher, neither is needed:

- **A crash relaunches it.** Android restarts the home app on its own.
- **Settings** is a built-in action, `astrion.open_settings`; bind it to a
  long press. **BACK** (a real Android Back key on the HA100) returns from
  Settings to the dashboard.
- **Other apps** open with `astrion.launch` and `"data": { "package": "..." }`.

Note that the HA100's "home" button is *not* Android's Home key (it sends
keycode 131, F1), which is why something has to provide the way back today.

### Why it "wouldn't boot" last time

Android only sets `sys.boot_completed` once the home app has started and gone
idle. If the home app crashes or hangs at start, the boot animation can sit
there, **and the wireless adb hook in `device/adbwifi.rc` used to wait for
that same property**, so the remote looked bricked rather than stuck. The
manifest also had no HOME entry and no `singleTask`, so as a launcher it
could be started twice (two HA connections, two wake words).

This version fixes the app side (a HOME entry that is off until you enable it,
and `singleTask`) and the adb side (`adbwifi.rc` now persists the adb port so
wireless adb comes up before boot completes; push the updated file, see
`device/README.md`).

### Switching over, reversibly

Keep a **USB cable** handy for the first reboot.

1. Install this build and open it once (grant storage, mic and the battery
   exemption if asked).
2. Note the current launcher, to go back to:
   ```sh
   adb shell cmd package resolve-activity --brief \
     -a android.intent.action.MAIN -c android.intent.category.HOME
   ```
3. Enable the HOME entry and select it (both ship disabled, so a fresh
   install leaves HaRemote as home):
   ```sh
   adb shell pm enable com.custom.astrion/.HomeAlias
   adb shell pm enable com.custom.astrion/.BootReceiver
   adb shell cmd package set-home-activity com.custom.astrion/.HomeAlias
   ```
4. Test it without rebooting: this should bring up the dashboard:
   ```sh
   adb shell am start -a android.intent.action.MAIN -c android.intent.category.HOME
   ```
5. Reboot with USB attached and capture the log in case it sticks:
   ```sh
   adb reboot && adb wait-for-device && adb logcat -b all > boot.txt
   ```
   If it hangs, `boot.txt` (search for `FATAL`, `ANR` and `ActivityManager`)
   says why.
6. **Undo** at any point: `adb shell pm disable com.custom.astrion/.HomeAlias`
   and `adb shell pm disable com.custom.astrion/.BootReceiver` (HaRemote
   becomes the launcher again). Never disable HaRemote itself: with no
   launcher left the HA100 boot-loops.

Once it boots cleanly and you're happy:

- Bind the replacements in `dashboard.json`, for example:
  ```json
  "longHotkeys": [ { "key": "MUTE", "service": "astrion.open_settings" } ]
  ```
  Remove Key Mapper's own 🔇 mapping first. While Key Mapper is installed it
  swallows that key system-wide, so the binding would never fire.
- Uninstall Key Mapper, or turn off its accessibility service. Besides the
  memory, an enabled accessibility service makes Compose apps (this one
  included) do accessibility bookkeeping on every frame.
- Disable HaRemote (reversible): `adb shell pm disable-user --user 0 com.aiks.HaRemote`.
  Undo with `adb shell pm enable com.aiks.HaRemote`.

Optional: on this userdebug build you can make one physical button a true
Android Home key everywhere by editing the keypad's key layout file (`getevent
-l` shows the button's scancode; the layout is `mt_gpio_kpd.kl` under
`/system/usr/keylayout` or `/vendor/usr/keylayout`). Apps never see Home, so
that button stops working for anything else in the dashboard.

## Device settings worth changing

The screen is by far the biggest cost. After that, anything that keeps the
radio or CPU awake.

```sh
adb shell appops set com.custom.astrion WRITE_SETTINGS allow  # the app then holds the timeout itself
adb shell settings put system screen_brightness 90          # 0-255
adb shell settings put global wifi_scan_always_enabled 0
adb shell settings put global ble_scan_always_enabled 0
adb shell settings put secure location_providers_allowed -gps
adb shell settings put secure location_providers_allowed -network
```

- **Bluetooth:** this app doesn't use it. Turn it off in Settings.
- **Wi-Fi:** a strong 2.4 GHz signal and a DHCP reservation. On the router,
  IGMP snooping or multicast-to-unicast stops Sonos and mDNS multicast waking
  every sleeping client.
- **Background apps:** `adb shell ps -A` for anything that shouldn't be there.
  Some MediaTek test builds ship a logger that runs all the time
  (`ps -A | grep -i log`).

## Finding what's draining it

```sh
adb shell dumpsys batterystats --reset      # then leave it off the dock ~1 h
adb shell dumpsys batterystats > bs.txt     # per-app CPU, wakelocks, Wi-Fi packets
adb shell dumpsys sensorservice             # accelerometer wakeUp flag, active listeners
adb shell dumpsys power | grep -i wake_lock
adb shell "cat /proc/net/tcp /proc/net/tcp6 | grep -i :1FBB"   # sockets to HA :8123 (uid column)
adb shell dumpsys battery                   # plugged / status / level right now
```
