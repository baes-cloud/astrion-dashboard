# Changelog

## Unreleased

- **No more waking from sensor glitches:** the HA100's accelerometer sends the odd junk reading while lying still. Motion wake now needs two readings in a row that agree the remote moved.
- **Help guide matches the printed buttons:** some HA100s print rewind, play/pause, stop and forward on the four page buttons. Set `"guide": { "page_keys": "transport" }` in that remote's `device.json` and the guide draws those.
- **`device/disable-adb.sh`:** turns off wireless adb (and USB adb with `--all`) while keeping the firewall script running at boot.

## v1.7.7 (2026-12-20)

- **Away sleep:** off the dock, dark for 30 minutes and with Home Assistant saying the house is empty (`power.away_entity`), the remote turns its own Wi-Fi off. Measured on one remote overnight: about 3 % an hour with Wi-Fi on, under 0.5 % with it off. A button or the dock brings it straight back; it also checks in every hour to report its battery and hear whether anyone is home. Off unless `away_entity` is set.
- **`device/wifips.sh` does the switching** (reinstall it: an app that does so itself gets a permission box on this Android 8.1). It also brings Wi-Fi back at boot, and whenever the screen is lit or the remote is charging without it.

## v1.7.6 (2026-12-19)

- **Room switch on the TV card:** the small `CLUB TV · AUTO` label is now the TV's name with an Auto / Club / Bedroom switch beside it; power moved down next to the title. Every choice is one tap, so the bedroom TV can be pinned from the bedroom (the old label could only step to the club from there). Docking still goes back to Auto.
- **Example device configs:** `ble_beacon.watch_entity` is gone from `device-141.json` and `device-227.json`. On the HA100's Android 8.1 the Bluetooth restart it triggers asks for permission on screen.

## v1.7.5 (2026-12-18)

- **Tiles with nested data work again:** `ServiceCall.of` turned a nested `"variables": {...}` into a string, so button tiles that run `script.turn_on` with variables (the TV page's iview and Plex tiles) were rejected by Home Assistant. Maps and lists now stay JSON.
- **Script app keys follow the room:** `tv_routing.target_scripts` lists HA scripts that get the active TV as variables (`tv`, `tv_label`, `tv_remote`, `tv_media`, `tv_adb`, `tv_screen`); config values win. Lets `script.tv_open_app` (blue/yellow keys, iview/Plex tiles) open the app on the bedroom TV.
- **Bedroom adb can drop out:** when the active TV's adb entity is unavailable (the bedroom Chromecast forgets adb-over-network on reboot), app keys, tiles and Plex playback fall back to `remote.turn_on` with the app as activity instead of failing.
- **Beacon self-heal:** optional `ble_beacon.watch_entity` (e.g. Bermuda's area sensor for the remote). If it stays `unknown`/`not_home` for `heal_after_seconds` (default 180) while connected with the screen on, Bluetooth is switched off and on, at most every `heal_min_interval_minutes` (default 30). Failed advertising starts now back off (30 s doubling to 10 min) instead of retrying on every power event.
- **Bedroom TV turns off in one go:** the example Home Assistant package (`docs/astrion_room_tv.yaml`) sends both TVs their off at once; the bedroom Samsung ignores the Google TV going to sleep.
- Repo `device/config/dashboard.json` back to literal UTF-8 (v1.7.3 had re-written Æ and · as `\u` escapes).

## v1.7.4 (2026-12-17)

- **Steady BLE iBeacon (`BleBeacon`):** switched from burst/low-power/sleep-pause mode toggling to a single steady `ADVERTISE_MODE_BALANCED` (~4 Hz) / `ADVERTISE_TX_POWER_HIGH` session. Avoids a MediaTek MT6580 (`QuirkAdvertiserZeroHandle`) HCI wedge on repeated stop/start calls and speeds up room changeover to ~2–4 s.

## v1.7.3 (2026-12-17)

Room-aware TV control: carry a remote into the bedroom and every TV button, volume key, app launcher and Plex panel follows you there; carry it back out and it returns to the Club TV.

- **BLE iBeacon broadcaster (`BleBeacon`, `ble_beacon` config):** advertises a standard Apple iBeacon (shared UUID, per-remote `major` in `device.json`) so Home Assistant's Bermuda BLE proxies track each remote by room. Bursts at low latency for 15 s on wake, motion or undock, drops to low power while awake/docked, and pauses off-dock after sleeping to protect battery life.
- **Room-aware TV routing (`TvFocus`, `tv_routing` config):** watches a per-remote Home Assistant room sensor (kept live even while the screen is off) and dynamically routes D-pad, Back, Home, Power, Volume/Mute, colour app keys, Watch & Inputs tiles, the TV card and Plex Browse/shelves between the Club and Bedroom TV profiles.
- **Combined TV power toggle (`power_script` / `screen_entity`):** both the physical Power button and the TV card's power icon can call a Home Assistant script to power both the Samsung TV and Google TV on/off together, with the icon reflecting the Samsung screen's state even when Google TV is asleep.
- **Target pill & manual override:** the TV card shows `CLUB TV · AUTO` / `BEDROOM TV · AUTO`; tapping pins either TV manually (`PINNED`), and docking resets back to `AUTO`.
- **v1.7.1:** T-shirt glyph for wardrobe lights on the floorplan, plus floorplan light and disco ball updates.

## v1.7.0 (2026-11-20)

A matte redesign, chosen element by element on the real remote, and a faster, lighter app.

**Looks**
- Matte, borderless cards with no glass. Floorplan lights keep the soft see-through discs, the weather keeps its colour icons and five days.
- TV page: app tiles with logos and a dot for the matching colour key, a Samsung TV row, and Plex as its own panel instead of a poster wall.
- Media tab: shelf names marked with a small accent bar, one-line titles, and all three shelves fit without scrolling. Zones volume is blush again.
- Blinds: a window drawing that shows how far each blind is down, then 25% and 50%, then raise, stop and lower. The arrow for the way it's moving lights while it moves.
- The footer rule is fainter and as wide as the wordmark. The footer arrows step through Player, Media and Zones.

**Speed and memory** (measured on an HA100)
- Worst 1% of frames: 250 ms to 73-89 ms. App memory: 115 MB to 71 MB. Graphics memory: 29 MB to 14 MB.
- Floorplan glows are drawn once into small masks instead of every frame (`"baked_glow_masks": true` on `lit_rooms`).
- Album thumbnails decode at half the memory; big art and backgrounds keep full colour.
- A page change fades with per-draw alpha instead of copying the whole page each frame.
- File and image work moved off the UI thread.

**Fixes**
- The volume popup's slider called a service HA doesn't have, so dragging did nothing. It now sets the volume.
- The TV card shows "PC · HDMI 2 · Active" when the TV is on the PC's input (`also_on`).
- Back closes the top sheet or dialog first.
- The connection banner sits under the clock and says when HA was last heard from.
- A read-only `/data` (failing flash) is detected, shown, and reported to HA as `storage_ro`.
- HA client: separate locks for connecting and publishing, sends that fail are answered at once, and the stuck-connection timer counts deep sleep.
- Plex library paging, Zones names cut short, and "1 lights" fixed.

**Config**
- `plex_browse` takes `"style": "panel"` (or `"drawer"`), `title` and `tile_height`.
- `media_shelves` takes `"mini_player": false`.
- Section presets take a `tone`; `button_grid` buttons take `key_dot` (red, green, yellow, blue).

## Earlier unreleased work

Fixes from a full code review. Nothing here changes how a page looks.

- **A dropped socket is noticed at once.** When HA closes the connection (a restart), the client now closes its side too; before, the socket sat half-closed and looked connected until a ping went unanswered. Losing Wi-Fi drops the socket straight away instead of waiting up to 30 s for that ping. Requests waiting on a socket that drops (the doorbell's Let in, a library browse, the forecast) are answered immediately rather than after their 8 to 10 s timeout.
- **Wake-ups reach a stopped Activity.** Alarm, doorbell, pick-up and wake-word effects are collected for the Activity's whole life, not only while it is started, so one that arrives with the screen off no longer waits in a queue.
- **The keep-alive service is sticky.** If Android kills the process, the service restarts it and the HA connection; with the screen off it also brings MainActivity back, so the alarm watching returns.
- **Offline taps.** The queue is kept in memory only. The copy on disk could lose a tap when two came close together, dropped the confirmation of a queued call and never said when one was dropped.
- **Fewer, larger frames.** The client asks HA to coalesce messages, so several updates ready together arrive in one frame.
- **`connect()` is synchronised** against the reconnect job, the watchdog and the network callback calling it at once.
- **A slip in dashboard.json costs less.** A file that won't parse keeps the last layout that worked; a card that can't be read becomes a placeholder that says why instead of discarding the layout; unknown card types and hotkey names are listed in the notice banner.
- **HA URL and token per remote.** `"ha": { "url", "token" }` in device.json overrides the values compiled in (`docs/POWER.md`).
- **The token stays home.** A spoken reply whose URL points at another host is fetched without the HA token. `allowBackup` is off.
- **One current page.** The ViewModel's `currentPage` now follows swipes, and pages are keyed by position and name so a reload can't hand one page's state to another.
- **Tests.** `HaClientSocketTest` runs the client against a real websocket (MockWebServer).

Design round 1, chosen from mockups:

- **Climate.** Mode and Fan speed are captioned segmented rows on a sunken track (Fan only reads Fan, to fit). Power is a pill that says On or Off; the fan tile uses the same one.
- **Low battery.** At 15% and below, off the dock, the header's percentage, outline and fill all turn Baby Doll. Only the fill used to change, and at 10% that is two pixels.
- **Music player.** A title too long for its line scrolls through once when the track changes. A progress line with elapsed and total time sits under the artist; the cover is 26 dp shorter while it shows, so the page still fits.
- **Footer.** The page arrows are full strength and 48 dp wide, and a hairline under the wordmark, one segment per page, shows which page you are on.
- **Floorplan.** Every icon is hit through a 48 dp area, and where two areas overlap the tap goes to the nearest icon.
- **Type scale.** Fourteen interface sizes become seven (12, 14, 16, 18, 22, 28, 34): 13, 15, 17, 19, 20, 26 and 32 sp each moved to a neighbour. The three clocks keep their own sizes.

## v1.6.0 (2026-11-04)

Reliability first: the HA100's eMMC turned out to rot data at rest, and the boot loops on one remote all followed a reboot of a remote that looked frozen. 1.6 makes reboots unnecessary and the flash nearly write-free. (1.5 was a redesign that was shelved; its best parts shipped in 1.4.5.)

- **HA outages heal themselves.** Socket callbacks are matched by connection epoch (with no network, a failure could land before the socket existed and leave the client "Connecting…" forever), and a watchdog reconnects after 45 s opening or authenticating, 90 s without a seed, or 90 s in error. The disk cache no longer overwrites a live seed, which was behind floorplan lights showing "?" after a restart.
- **Spare the flash.** New `device/bootguard.{rc,sh}`: before `system_server` starts, `package_cache` and dalvik-cache files with unreadable sectors are moved aside and the rest of `package_cache` is cleared; after boot, the app's `cache/` and `files/` go on tmpfs. The art cache is capped at 28 MB, a cover read no longer rewrites its file time, and the full entity snapshot is saved at most every 6 h.
- **Wi-Fi follows the dock.** New `device/wifips.{rc,sh}`: power save off while charging (pings 42 → 23 ms on average, 205 → 95 ms worst), back on when lifted, for battery. The idea comes from [@dckiller51](https://github.com/dckiller51)'s fork.
- **Sanytron's launcher stays home.** The manifest ships Astrion's home alias and boot receiver disabled, since the HA100 can boot-loop without `com.aiks.HaRemote`. Hold **Back** to open Astrion. Opt-in steps are in `docs/POWER.md`.
- **Lighter on the dock.** The mirror ball runs at 8 fps with 48 specks, the ambient bake works at 256 px with a 32 px palette pass, radar dots ignore smaller jitter, and the screensaver starts after 30 s.
- **Music.** The local albums shelf is now Recently played; loaded shelves are reused for 15 minutes instead of re-queried on every visit; a browse row's `limit` applies too, and `0` shows the whole folder (all 31 favourite songs).
- **Floorplan.** `recolor` draws one light colour as another on the plan only (`"recolor": [{ "from": "#03FF9A", "to": "#32FFEA" }]`).
- **Home timer.** A home-page timer that ran out while the CPU slept now fires on the next touch, instead of the touch restarting it.
- **README** rewritten around a new hero (the four pages on the real remote, Media and Zones fanned behind SOUND; `scripts/make_hero.py` rebuilds it), with a button table and credits.

## v1.4.6 (2026-10-25)

- **SOUND.** A browse button beside the music search opens the Sonos library, with source logos fitted rather than cropped.

- **Buttons.** A long press now holds for 0.8 s instead of 1.5 s, and a hold that starts on a dark screen still counts. The red button opens Jellyfin on the Google TV instead of Netflix.

- **Doorbell.** When the intercom rings, a popup shows the entrance snapshot with **Let in** (`doorbell` in dashboard.json). It wakes the screen, refreshes the snapshot while up, and clears when the call ends, after 90 s, or on Hide.

- **Floorplan.** A strip light can draw as a cove strip along a path (`glow_line`, one or several runs): a lit rail with a soft wash of its colour spilling into the room and stopping at its walls, following its brightness. The Club LED uses it. The living-room TV lights up on the plan when the TV is on the PC input (`also_on`), not only when the streamer is awake. Hidden strips can halo the thing they sit under or behind (`glow_outline`): the sofa underglow and the Hue Play bars round the TV; the kitchen gets a counter strip, pools have a hotter core and softer tail, and colour comes up more at night. Blinds show on the plan, covering their window as far as they are down (`blinds`), and the mirror ball throws slowly turning specks over the main room while it spins (`mirror_ball`). The TV art lights are one fixture again, right of the TV, and the sofa icon sits on the end of the chaise.

## v1.4.5 (2026-10-21)

The 1.4 layout with the pieces of the 1.5 redesign worth keeping:
- **Every page.** The clock band (date, time, battery) sits on every page; pages fade and slide in, and a sideways swipe anywhere turns the page. The footer keeps BÆO still and crossfades the rest (REMOTE, VISION, SOUND, LIVING) in thin Syne, with faded arrows.
- **Main.** Motion Lights and Door share a chrome-free row (the padlock alone locks and unlocks), with a `mirror_ball` toggle between them that turns and sparkles while it's on (`row` children take a fixed `width`). Accent lights can glow from several spots (`glow_spots`) without lighting the whole room (`glow_ambient`), at their own strength (`glow_strength`).
- **Floorplan fixtures.** Smaller bulbs, and lights that aren't bulbs get their own line icon (`"icon"`: table lamp, LED bar, downlight, sofa, candles, artworks, mirror ball, roundel, desk and more); `"size"` makes one a bigger button. TV screens glow while the TV is on (`screens`).
- **SOUND.** Search above a squarer player: one clear cover over the blurred wash, transport, a volume fader and a queue button. The cover now follows the track when Music Assistant plays through the Sonos (its picture link never changes). The queue shows now playing and up next from Music Assistant, or the Sonos's own track when MA didn't start it. Two-line mix tiles; tighter shelves.
- **Zones.** The 1.5 BÆOLINK card and faders, with linked speakers on the card's gradient and one soft edge style throughout.
- **Light popups** from 1.5: a bottom sheet with a tall fader, big readout, warmth and colour.
- **VISION.** Slightly larger Plex posters. **LIVING.** Fits the clock band without scrolling.

## v1.4.0 (2026-10-21)

Help, search and Plex:
- **Help guide (hold ☰).** "How do I…" answers, a walkthrough on the real buttons (nothing is sent while it's open), every button's press and hold read live from the config (hotkeys take an optional `label`), real button glyphs, an example floorplan. `guide.on_open` / `on_close` hooks put a one-page version on the TV and restore it after.
- **Search.** `music_search` searches everything in Music Assistant (library and Spotify) and plays on the Club; `plex_browse` searches Plex and opens whole libraries as poster grids, shows down to their episodes.
- **Plex plays where you can see it.** Every Plex play wakes the Streamer and sends CEC One Touch Play before the deep link, so the TV switches to it (it used to start Plex behind another input).
- **Main.** Compact Door lock beside an Auto lights switch (pauses the motion and presence light automations in HA); a small "Scenes" caption above the scene pills.
- **TV card.** Plex tiles drawn inside it (`footer`), a TV-sound corner button (`corner_button`), taps on the card no longer fall through to posters behind it, a page scroll bar, narrower posters with a fifth peeking in.
- **Media.** Album art shown whole over the blurred wash; flat mix tiles (`"style": "flat"`), the button grid no longer clips its tiles; GAYFM replaces Trance; Glitterbox plays from the current NAS; random albums skip Spotify (`exclude_spotify`).
- **Security.** Artwork from other hosts (Spotify's CDN via Music Assistant) no longer receives the HA token; it's only sent to HA.
- **Screensaver.** The now-playing fallback skips Music Assistant's mirror players, which kept showing a stale track.

## v1.3.1 — 2026-10-16

Fixes from the v1.3 review, after both remotes dropped off the network:
- **Docked means plugged in.** A remote on a dirty or badly seated dock keeps its screen on and reports `dock_fault` to HA, instead of sleeping and losing Wi-Fi.
- **Power state machine.** Dock, screensaver, keep-on, backlight, motion-wake and the HA filter come from one pure, table-tested state machine (`power/PowerMachine.kt`). A ringing alarm holds the screen through it.
- **Per-remote `device.json`.** Each remote's battery sensor lives in `/sdcard/astrion/device.json`, so one `dashboard.json` serves both. Config loads before the app starts and reloads when edited.
- **Device scripts.** `device/install.sh` and `device/status.sh`; real per-house values stay in the gitignored `device/local/`.
- **Theme.** One `AstrionTheme` API on the design system's CompositionLocals; every colour and font size is a token, corrected onto the Porter's Paints palette (amber only for lights that are on). 12 sp text floor, 48 dp touch areas.
- **Back again:** the wake word, the ambient now-playing face, the screen timeout watcher.
- **Plex:** says why shelves are empty, keeps them on disk for a cold start, and fetches posters at the tile's size.
- Smaller: entity states readable from any snapshot, a TLS allow-list instead of trusting every private IP, forecasts fetched only while visible, single-entity reads without copying the whole HA state.

## v1.3.0 — 2026-10-14

Architectural modernization, system-level performance, and tactile interaction pass for the HA100's MT6580 SoC:
- **MVI Architecture & DI:** Full migration to Model-View-Intent with Kotlin Coroutines, `StateFlow`, and Koin Dependency Injection. `MainActivity.kt` reduced from 1,500 lines to ~220 lines.
- **Fast TV App Launches:** Colored hardware buttons (`CUSTOM_1`–`CUSTOM_3`) trigger native non-blocking `media_player.select_source` intents, launching Netflix, Plex, and ABC iview in under 150ms without blocking Home Assistant's ADB connection.
- **Physical Key Pass-Through:** Configured hardware keys (`VOLUME_UP`, `VOLUME_DOWN`, `MUTE`, `LIGHT`, `CURTAIN`, `SCENE`, `AC`, `VOICE`) wake the screen and immediately execute on the very first press without being swallowed.
- **Boot Persistence & Launcher Recovery:** Added `BootReceiver` and `.HomeAlias` default launcher locking so the remote automatically reboots straight into Astrion even after low-battery shutdowns.
- **RTC Drift Prevention:** Aggressive NTP polling (30 minutes) eliminates MediaTek hardware crystal oscillator drift.
- **Dynamic LitRooms Floorplan:** Shaded day/dusk/night ambient floor illumination with real-time bulb color/brightness halos and mmWave radar presence tracking.
- **BÆOSOUND Multi-Room Media Stack:** Refactored into three dedicated tabs (Player, Media shelves with Music Assistant, and Zones multi-room grouping).
- **MT6580 Kernel & Hardware Tuning:** Added `device/tuning/` suite for interactive CPU governor, 512MB LZ4 zRAM, LMK recalibration, and 40ms touch boost.

### Lit rooms

- The floor plan can light each room in its lamps' real colour and
  brightness, and shade rooms with nothing on as the sun goes down (gradually,
  following the sun's elevation from 6° to -6°). Set up with a
  `lit_rooms` block on the `picture_elements` card (room outlines plus the
  lights in each); the bundled dashboard has it for the flat. Redraws only
  when a light changes, with a short fade, so it costs nothing at rest.
- With lit rooms on, a lit bulb icon takes its light's colour.
- One light that drives several fittings (the six downlights) can glow from
  each of them with `glow_spots` on its floorplan element.
- The glow is faint by day (`day_glow`, default 0.3 of full strength) and
  comes up with the dark, on the same sun curve as the shade. Full-strength
  pools bleached the bright daytime plan.
- Nights are darker and warmer: unlit rooms shade to `shade_alpha` 0.8, a
  pool tints the plan in its light's colour like lamplight on a surface
  instead of washing it towards white, and a room with any light on keeps a
  soft glow across the whole room (`room_glow`).
- Night glow toned down, as lit rooms looked washed out: `glow` 0.6 → 0.45,
  `room_glow` 0.3 → 0.15, pools cut less of the shade and add less white
  highlight, and the whole-room tint is fainter.
- The club's ceiling LED strip glows along the whole back wall (20
  `glow_spots` in a line) rather than from its icon.

### Screen timeout

- `power.screen_timeout_seconds: -1` never times out, so an undocked remote
  stays on its screensaver instead of turning the screen off after two
  minutes (the 4 October behaviour). Costs about 6% battery an hour off the
  dock. The bundled dashboard uses it.

### Other changes

- The aircon's target temperature uses Syne's lighter cut, matching the
  weather temperature; the bold cut was very wide and odd in numerals.
- README rewritten for the current app, with new screenshots.

### Plex tiles and the October 2026 Plex app

Plex for Android TV 2026.19 (rolled out 3 October 2026) is a rewrite that
ignores the `plex://server://…` links the Plex tiles send, so a tap did
nothing while Plex was open. Its own links only reach an item's page, and
casting it through HA plays a single item without autoplay or Back. The fix
was to keep the classic app: Plex 10.30.8 for Android TV (January 2026),
reinstalled with Play Store auto-update turned off for Plex. The tiles work
unchanged with it.

### Code audit (October 2026)

Everything from the October 2026 code audit (`audit/astrion-code-audit.md`
in the project files), in its suggested order. No setting or config key
changes; `dashboard.json` files keep working as they are.

#### Battery

- The vacuum icon on the floor plan rocks in the draw phase, and only while
  its page is on screen, instead of recomposing ~60 times a second for the
  whole clean (B-1).
- The screensaver redraws only when the minute or what it shows changes (B-2).
- The alarm and alert checks read only their own entities, so other HA
  updates no longer re-run them (B-3).
- The wake word sends 80 ms audio frames instead of 32 ms: 12 Wi-Fi sends a
  second instead of 31 (B-4).
- The wake word, alert and screensaver timers wait for the next thing that
  can change instead of polling every few seconds (B-5).
- The mic level while listening only redraws the voice overlay (B-6).
- One shared minute clock for all clocks and "ago" labels, paused while the
  dashboard isn't showing, replaces five tickers (B-7).

#### Memory

- HA updates no longer copy every entity into a new map, up to 8 times a
  second (M-1).
- Audio frames reuse one buffer instead of allocating twice per frame (M-2).
- Cover art is cached per size and loaded once when several cards ask (M-3).
- The vacuum map, voice images and floor plan decode downsampled and off the
  main thread; an edited floor plan no longer leaves the old copy in memory
  (M-4, M-5, M-6).
- One OkHttp connection pool instead of three; timestamps stay numbers
  instead of round-tripping through ISO strings (M-7, M-8).

#### Code health

- CI builds, unit-tests and lints every push (A-6), and rejects unused
  imports (A-5, 61 removed). Unit tests now cover alerts, the next alarm,
  the alarm popup, key timing, dock/battery rules, config options and the
  bundled layout.
- The live `device/config/dashboard.json` is bundled in the APK as the
  default and fallback layout; the 700-line compiled copy is gone (A-8).
- `MainActivity` is ~300 lines lighter: key timing, motion wake, alarm state
  and battery rules are separate, tested classes (A-1). The HA connection
  belongs to the app rather than the Activity (A-2, first part).
- Config feature blocks are parsed once into typed options (A-3); shared
  helpers replace duplicated date, colour and service-call code (A-4).
- Toolchain: AGP 8.13.2, Gradle 8.14.5, Kotlin 2.3.21, Compose BOM
  2025.08.00, compileSdk 36 (A-7). targetSdk stays 34.

### Battery (measured)

- **The screen now actually turns off off the dock.** The stock HaRemote app
  writes the system screen timeout as "never", so an undocked remote stayed
  lit until it ran flat. Measured: −6 % an hour, with the screen on 100 % of
  the time and everything else under 1 mAh. The app now holds the timeout at
  `power.screen_timeout_seconds` (120) and puts it back whenever something
  changes it. Needs a one-off `adb shell appops set com.custom.astrion
  WRITE_SETTINGS allow`.
- **Screensaver off the dock too.** It comes on dimmed after 90 s idle
  (`screensaver.undocked_idle_seconds`), then the screen goes off. Docked
  behaviour is unchanged.
- **The screensaver redraws once a minute** instead of every second (about
  36 ms of UI thread per frame, all night on the dock). A running timer and
  the track position tick in their own small scopes.
- **The wake word streams audio continuously** (about 32 KB/s; 685 MB uploaded in
  10 h on one remote). `voice.wake_word_undocked_minutes` is now set to 2 in
  the shipped config.
- **Playhead noise is ignored.** A paused Cast/Plex session moved
  `media_position` about four times a second all day. Those diffs are
  stored, but they no longer redraw anything.
- `dock_fault` also covers a remote that reports charging while its level
  falls (`dock_draining`), the signature of worn or dirty dock contacts.
- The motion-wake note was wrong for the HA100: its accelerometer is not a
  wake-up sensor (flags `0x0`), so it never kept the CPU awake.

### Speed

- **Pre-compile after installing.** Android installed the APK as `quicken`
  (interpreted), and 89 % of frames were janky. Now `cmd package compile -m
  speed -f com.custom.astrion` runs after every install (see README).
- **Page keys are faster.** Every page stays composed and only the current
  one is drawn; page keys jump on key-down instead of key-up plus the
  double-tap window. Worst frame went from 522 ms to 200 ms.

### Usability and look

- **App-wide Material theme in Astrion colours:** a visible light press
  ripple, menus in Manrope with 12 dp corners, and real 18 ms haptics (the
  platform's LongPress was two 1 ms pulses). Holding a hardware key for its
  1.5 s long-press now buzzes too.
- **Popups are drawn in the main window:** light, vacuum and media browser.
  As separate Dialog windows they blocked the hardware keys and the idle
  timer. BACK and the page keys close them.
- **Feedback:**
  - Hardware-key actions show a short confirmation pill.
  - Failed service calls say so.
  - Calls made while offline are queued for 30 s instead of dropped.
- **The aircon setpoint is debounced:** one `set_temperature` about 0.9 s
  after the last tap, instead of one per tap, which tripped the Fujitsu cloud's
  rate limit.
- **Light group popups list their member lights:** tap a member to toggle it,
  hold to open its own popup.
- **Floorplan bulbs** buzz on tap and show a "sent" ring.
- **Header bar:** the clock is centred and a phone-style battery shows the
  remote's charge, with a bolt while charging.
- **Every page fits one screen:**
  - Thinner header band; next event and next alarm share one line, with icons.
  - One-line lock card.
  - Tighter Plex captions (`tightTextStyle`).
  - Favourites can wrap (`button_grid.label_lines`).
  - `media_player.art_aspect` option.
  - Compact `switch` tiles; speaker panels with full-height volume buttons.
  - Compact blind tiles and aircon card (Climate needs no scrolling).
- **Screensaver key handling:** `keys_pass_through` can list the keys that
  still act when they wake the screensaver. The shipped config passes volume,
  mute, page keys and voice, while OK, the D-pad and the app keys only wake.
  Pressing OK to wake a docked remote was switching the TV on (21 of 68
  Google TV sessions played nothing). MUTE no longer sends HOME to the TV.
- A `dashboard.json` `screensaver` block now overrides individual defaults
  instead of replacing all of them.
- The shipped config sets the night screensaver to 12 %: the old 5 %
  (12/255) read as a black panel on the HA100.
- **IR popup:**
  - Netflix, YouTube and Plex removed.
  - New Eye Comfort button.
  - Buttons can be guarded with `unless` (entity/attribute/is) plus `unless_text`.
- **Voice:** each conversation is logged to `/sdcard/astrion/voice/log.txt`.
- New switch tile icons: `music`, `night`.

### Final pass (2026-10-05)

- **The TV card shows what's on, and no longer controls it.** Its mute,
  previous, play, next and volume buttons are gone, with the code that routed
  them (`volume_entity`, the feature-based transport targeting). The hardware
  keys do the controlling. What's left is session information: the artwork at
  its own shape (a Plex poster is 2:3, where the old 1.6:1 hero cropped it to a
  band), the show, episode, season and episode number and rating, a Playing /
  Paused line with the app, and the position under a hairline that ticks only
  while playing and on screen. A paused Plex session left open in the
  background no longer passes for what's on the TV: a paused session only
  shows while its app is the one in front. With nothing playing, the card
  shows the app in front (its logo and name), and while the TV is off, the
  placeholder. The app tiles moved under the session, and the one in front is
  outlined. `entity_id` is now the TV's ADB entity, read for power and the app
  in front; its screen-grab `entity_picture` is no longer used as artwork. The
  card is about 100dp shorter, so the first Plex row shows in full.
- **Fan row on the Climate page.** The `fan` card is now one line the height
  of a blind row: speed down and up (taps settle before sending, as the aircon
  setpoint does) and power. Tapping the name opens a popup with everything:
  speed as eight bars, the fan's preset modes, side-to-side and up-and-down
  swing, the sleep timer with its time left, the room temperature and any
  fault. Optional `swing_entity`, `timer_entity`, `timer_left_entity`,
  `temperature_entity` and `problem_entity` add the extras. Speeds are sent as
  HA rounds them (37 % is speed 3 of 8, 38 % is speed 4).
- **The RMM dots only stream while the floorplan is on screen.** The stream
  sends two frames a second (about 6 KB/s, radar diagnostics included). With
  every page kept composed, it ran on other pages, under the screensaver and,
  because Compose doesn't run with the display off, with the screen off.
  Screen state is now handled in `HaClient` (`startForegroundSubscription`,
  `setForeground`). Frames that only jitter below 0.1 % don't redraw.
- **Plex rows and media shelves refresh on every visit to their page** again
  (`rememberPageVisits`). Since pages stay composed, they had only loaded at
  app start.
- Config: removed the Plex "Continue Watching" row (it mostly duplicated On
  Deck), and two settings the app never read (`clock_header.weather_entity`,
  and a climate `step` the aircon's own 1° step overrides).

### Battery

- **Docked means charging.** Plugged in no longer counts as docked unless the
  battery is actually charging (or full) and has been for a few seconds. A
  remote sitting badly on its dock was treated as on mains: screen held on and
  the wake word streaming, with every flicker of contact restarting the
  undocked wake word window.
- **Motion-wake listens for 5 minutes** after the screen goes off
  (`power.motion_wake_minutes`), never on the dock.
- **With the screen off, HA only sends what the alarm and alerts need.**
  After 30 s dark (`power.screen_off_filter_seconds`) the subscription narrows
  to their entities, and the full one comes back on wake. The radar sensors
  were waking the Wi-Fi radio several times a second all night.
- Entity updates publish when they arrive instead of from a loop every
  120 ms; one heartbeat instead of two.
- The dashboard isn't drawn under the screensaver, and the screensaver
  redraws once a second rather than on every HA update.
- **Battery in HA:** `power.report_entity` publishes the remote's battery, with
  a `dock_fault` attribute for "plugged in but not charging".
- **Ready to be the home app:** a HOME entry (off until enabled over adb) and
  `singleTask`, plus `astrion.open_settings` and `astrion.launch` actions to
  replace Key Mapper. `device/adbwifi.rc` brings wireless adb up before boot
  completes, so a home app that fails to start no longer locks you out.

### Changed

- **Media shelves load together** and each shows as soon as it arrives (the
  Spotify row takes ~1.3 s through HA and used to hold up the whole page);
  the last result is kept, so revisits show the shelves at once.
- **Zones fit on one screen:** `speaker_group` takes `"compact": true`: the
  master's card holds the group, its controls on one row across the top and
  each speaker as a darker panel inside it; `"height"` makes it fill the
  screen, the panels sharing the space.
- **The Main page no longer shifts as it loads:** the weather card reserves
  its forecast's space until the forecast arrives, and the forecast and the
  decoded floorplan are kept between visits.
- The now-playing mute badge is a rounded rectangle.
- **Install the release build** (`./gradlew assembleRelease`, see README).
  It's minified and signed with your debug key: ~1.7 MB against ~17 MB for
  debug, and Compose runs much faster outside a debuggable build.
- **Cards only redraw for their own entities.** A change anywhere in HA used
  to redraw every card that read any entity (several times a second with the
  floorplan's radar sensors); now each card follows just the entities it shows.
- **Less traffic from HA:** entities arrive via `subscribe_entities`
  (compact diffs) instead of the full old + new state of every change.
- **Cover art is cached** in memory and on disk (up to 500 MB) for media
  shelves, Plex posters and now-playing art, and decoded at display size, so
  pages and the screensaver show art instantly and it's downloaded once.
- Waking the screen no longer re-reads `dashboard.json` unless the file
  changed.
- The weather card's clock ticks on the minute.

### Fixed

- Requests made while connecting (e.g. the forecast at startup) were sent
  before authentication, which makes HA drop the connection; they now wait
  for it. A failed forecast retries after a minute instead of 30, and empty
  media shelves reload when HA comes back.
- Alarms and alerts are more reliable off the dock: a foreground service keeps
  the app from being killed, and it asks once to be exempt from battery
  optimisation so Doze doesn't cut the connection with the screen off.
- Reconnects immediately when the network returns, and backs off (up to a
  minute) while HA is unreachable instead of retrying every 3 s.
- Entities deleted in HA disappear from the app instead of lingering.
- The motion sensor only runs while the screen is off, where it's needed.

## v1.2.0 — 2026-09-27

A redesigned TV page and Main page, alert popups, a docked screensaver and
wake word, and a reworked Media page (Player / Media / Zones tabs, a Music
Assistant "Random albums" shelf, neater shelves).

### New (2026-09-27)

- **Alert popups.** An `alerts` list in dashboard.json raises a near-full-screen
  popup in the alarm's style while an entity condition holds (`state`,
  `for_seconds`, `unless`), with action buttons and Hide. `alarm` wakes the
  screen and keeps it on, `warning` wakes it once, `info` waits to be seen.
  Taps land even over the screensaver.
- **TV card** (`media_player` `"variant": "tv"`): a wide hero with the poster,
  title and series of what's on (from the first `art_entities` entry that is
  playing), a `placeholder` image when nothing is, a plain mute / prev / play /
  next / volume row (`volume_entity`), and an `apps` row of launcher tiles
  across the top — logo-only with `icon`, or letter badge / wordmark.
- **Scene pills** (`scene_grid` `"style": "pill"`): a scrolling row of pills with
  a glowing colour dot; the most recently activated scene is lit.
- **Floorplan overlay and stretch** (`picture_elements`): `overlay` floats
  another card (e.g. `now_playing`) over the plan — at a % row or pinned to the
  bottom edge — and `stretch` fills the slot without cropping, keeping the
  lowest icon clear of a bottom overlay.
- `button_grid` buttons take `color` / `text_color`.

### Changed (2026-09-27)

- **Door lock** is one button showing Locked / Unlocked that toggles it.
- **Plex shelves** load in parallel and reappear instantly on revisits.

### Fixed (2026-09-27)

- The wake word no longer streams audio after Home Assistant has ended the run
  (HA logged "binary message for non-existing handler" hundreds of times a
  day): frames stop with the run, the hour-long wait is rolled over before
  HA's timeout, and frames from a previous connection are dropped.
- A heartbeat could ping a reconnected socket before authenticating (HA then
  drops the connection), and a server-side close never reconnected.
- Long scene / app labels no longer break mid-word.

### New

- **Docked screensaver.** Leave the remote in its dock for 45 s and it switches
  to a black screen with a big faded clock, the date and weather, and only
  what's relevant right now: what's playing, running timers, the next alarm
  and diary entry if they're soon, and alerts such as the front door being
  unlocked. The backlight dims, and at night it goes warm amber and dimmer
  still. A touch wakes it without doing anything else, a button press wakes it
  and does its normal job (`keys_pass_through: false` to only wake), and
  lifting the remote off the dock takes it down. Configure it with the
  `screensaver` block (see `COMMUNITY.md`).
- **Docked wake word.** `voice.wake_word`: `"docked"` (default) listens for the
  pipeline's wake word while on the charger and for
  `voice.wake_word_undocked_minutes` (default 10) after it's lifted off;
  `"always"` listens on battery too; `"off"` disables it.
- **Tabbed `swipe_stack`.** With `titles`, the page switcher is a segmented tab
  bar (the current tab filled blue) instead of a caption and dots; without
  titles the dots remain. A tab can hold several cards with
  `{ "type": "column", "options": { "spacing": 10, "cards": [ ... ] } }`, and
  shorter tabs now sit at the top of the pager.
- **Music Assistant shelves.** A `media_shelves` row with
  `"source": "music_assistant"` fills itself from `music_assistant.get_library`
  (e.g. `"order_by": "random"` for a fresh random pick of albums on each visit)
  and plays with `music_assistant.play_media` on the MA player given in
  `"player"`. Needs `config_entry_id`; optional `media_type`, `limit`,
  `favorite`.
- `HaClient.callServiceForResponse()` for any service that returns data.

### Changed

- **Shelf tiles have captions**: up to two lines in a muted tone, fixed at two
  lines tall so a row stays aligned.
- **Shelf headings** are small uppercase labels followed by a hairline across
  the rest of the width.
- **Shelves scroll themselves only inside a fixed-height parent**
  (`swipe_stack` `height`); otherwise they take their full height and the page
  scrolls.
- `speaker_group` `"title": ""` hides the heading.

## v1.1.0 — 2026-09-22

A big one: a redesigned home page, a proper TV/Plex page, music shelves, an alarm
popup, working IR Mode, and a floorplan that finally puts every icon where it
belongs.

### New

- **Alarm popup.** A near-full-screen alarm that mirrors a Home Assistant
  alarm package: ringing while an `input_boolean` is on, a draining countdown
  ring while a snooze `timer` runs. It wakes the screen from sleep, keeps it on
  while ringing (and turns it back on if someone switches it off), and brings
  the app to the front. Snooze is one tap; stop is a ~1 s press-and-hold, since
  it cancels the rest of the day's alarms too. Design: warm "dawn" light, a
  pulsing alarm glyph, big clock, the shift on a small card, and glowing
  full-width buttons. Spec for other screens: `docs/ALARM_POPUP_SPEC.md`.
- **TV / Plex page** (on the Curtain button): what's on the TV, with the real
  episode/film title and poster, plus Plex poster rows — On Deck, Continue
  Watching, Recently Released, Recently Added TV and Movies, 15 each.
- **Cold-start Plex playback.** Tapping a poster now works even when the TV is
  off or on another app: it wakes the TV over `androidtv_remote`, waits for ADB,
  then fires a Plex deep link that opens the item and resumes where you were.
  Previously playback only worked if Plex was already playing something.
- **Music shelves.** Swipe the Sonos player to reveal album-art rows from HA's
  `browse_media` (Spotify albums, favourite songs, favourite playlists). One tap
  plays.
- **Home page redesign.** A glance panel (date and time; weather now with a
  range bar for today and five day columns; next diary entry as
  `Tue 8:15 HQ`; next alarm) above three cards: door lock, floorplan, and a
  now-playing strip.
- **Door-lock card.** State and "3 min ago", a Lock/Unlock toggle whose live
  side is inert, and an optional hold-the-padlock gesture for a helper such as
  "keep unlocked" (which turns the padlock red).
- **One-tap mute strip.** Tapping the now-playing strip mutes or unmutes the
  speaker **and every speaker grouped with it**, all to the same state.
- **Double-tap hotkeys** (`doubleHotkeys`). The Music button now skips the track
  on a double-tap. Opt-in per key, so every other button stays instant.
- **New cards:** `stack`, `swipe_stack`, `clock_header`, `section`, `lock`,
  `media_shelves`, `next_up`, `now_playing`, `calendar_line` (29 card types in
  all).
- **`device/` — lock down wireless ADB.** The HA100's build accepts adb
  connections from anyone on the LAN with no authorisation. An iptables script,
  re-applied at every boot, limits port 5555 to your admin machine (by MAC and
  IP). It fails open, and USB adb is unaffected.

### Fixed

- **Floorplan icons drifting off their rooms.** The image was cropped to fill its
  card while icons, radar dots and the vacuum were placed on the card itself,
  so whenever the card's shape changed they drifted — and the crop cut off real
  rooms. Overlays now sit on the image rectangle, and the plan crops at most 12%.
- **IR Mode.** The toggle had silently stopped matching any key after ☰ got its
  own key name; it now opens and closes on a tap of ☰. It sent every code twice
  (the Samsung counted both); now one frame per press. Mute and CH ▲/▼ are
  intercepted in IR Mode instead of also firing their normal actions.
- **Mute button** on units whose 🔇 reports `KEYCODE_VOLUME_MUTE` (164) rather
  than `KEYCODE_MUTE`.
- **Blinds wired backwards** — per-cover `invert_position` and `invert_buttons`.
- **TV "now playing"** showed "TV" instead of the title — it now borrows the
  title and poster from whichever TV entity has them.

### Changed

- A shared palette, type scale and card building blocks (`ui/Theme.kt`,
  `ui/CardKit.kt`) replace ~70 scattered colour literals; unavailable entities
  say so in words, and taps are gated on the connection being live.
- The lock's Lock/Unlock is a quiet segmented toggle rather than a bright
  button — it had been the loudest thing on the home page.
- `button_grid` takes `tile_height`, `icon_size` and `spacing`.
- The page header can show the live date and the next diary entry.

### Known issues

- **Remote clocks drift** when the remote can't reach an internet time server
  (for example, blocked by a firewall). Ours ran 44–60 s fast, which shows up in
  every displayed time and makes the snooze countdown end early (the alarm
  itself still resumes on Home Assistant's clock). Let the remote reach NTP, or
  run a local time server.
- No APK is attached: the HA URL and token are compiled in, so build your own
  with your `secrets.properties`.

## v1.0.3 — 2026-08-14

Light zones, embossed scenes, floorplan long-press, and more.
