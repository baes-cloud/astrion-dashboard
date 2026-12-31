package com.custom.astrion.config

/**
 * The top-level feature blocks of dashboard.json (`screensaver`, `voice`,
 * `power`, `alarm`, `ir_mode`), read once per loaded config instead of being
 * cast out of the free-form map on every key press and timer tick.
 *
 * Each keeps its raw map for the composables that still take one.
 */
class FeatureOptions(options: Map<String, Any?>, defaults: Map<String, Any?>) {
    val screensaver = ScreensaverOptions(
        // dashboard.json's keys over the built-in defaults, so a config only
        // has to name what it changes (e.g. just `keys_pass_through`). A file
        // written before the screensaver existed has no such block at all.
        block(defaults, "screensaver") + block(options, "screensaver"),
    )
    val ambient = AmbientOptions(block(defaults, "ambient") + block(options, "ambient"))
    val voice = VoiceOptions.from(block(options, "voice"))
    val power = PowerOptions(block(options, "power"))
    val alarm = AlarmOptions(block(options, "alarm"))
    val ir = IrOptions(block(options, "ir_mode"))
    val bleBeacon = BleBeaconOptions(block(options, "ble_beacon"))
    val tvRouting = TvRoutingOptions.from(block(options, "tv_routing"))

    companion object {
        @Suppress("UNCHECKED_CAST")
        internal fun block(options: Map<String, Any?>, key: String): Map<String, Any?> =
            (options[key] as? Map<String, Any?>) ?: emptyMap()
    }
}

private fun Map<String, Any?>.int(key: String): Int? = (this[key] as? Number)?.toInt()
private fun Map<String, Any?>.long(key: String): Long? = (this[key] as? Number)?.toLong()
private fun Map<String, Any?>.float(key: String): Float? = (this[key] as? Number)?.toFloat()
private fun Map<String, Any?>.str(key: String): String? = this[key] as? String
private fun Map<String, Any?>.bool(key: String): Boolean? = this[key] as? Boolean
private fun Map<String, Any?>.strings(key: String): List<String> =
    (this[key] as? List<*>)?.filterIsInstance<String>().orEmpty()

class ScreensaverOptions(val raw: Map<String, Any?>) {
    val enabled = raw.bool("enabled") ?: true
    /**
     * `"always"`: off the dock the screensaver comes up after the docked
     * `idle_seconds` too. `"docked"` (default): off the dock it waits
     * `undocked_idle_seconds` instead.
     */
    val alwaysTrigger = raw["trigger"] == "always"
    val idleMs = (raw.long("idle_seconds") ?: 45L) * 1000
    /** -1 when there is no screensaver off the dock. */
    val undockedIdleMs = (raw.long("undocked_idle_seconds") ?: UNDOCKED_IDLE_S.toLong())
        .let { if (it < 0) -1 else it * 1000 }
    val keepScreenOn = raw.bool("keep_screen_on") != false
    val brightness = raw.float("brightness") ?: 0.22f
    val nightBrightness = raw.float("night_brightness") ?: 0.05f
    val undockedBrightness = raw.float("undocked_brightness") ?: UNDOCKED_BRIGHTNESS

    private val passThrough: Any? = raw["keys_pass_through"]

    /** Whether a key that wakes the screensaver also does its usual job. */
    fun passesThrough(keyName: String): Boolean = when (val v = passThrough) {
        is Boolean -> v
        is List<*> -> v.any { (it as? String)?.equals(keyName, ignoreCase = true) == true }
        else -> true
    }

    companion object {
        /**
         * `undocked_idle_seconds` default: off the dock a short idle brings
         * up a dim screensaver, until the system timeout turns the screen
         * off. -1 = no screensaver off the dock.
         */
        const val UNDOCKED_IDLE_S = 90

        /** `undocked_brightness` default: dimmer than docked, it's on battery. */
        const val UNDOCKED_BRIGHTNESS = 0.08f
    }
}

/**
 * The `ambient` block: the cinematic now-playing idle face (see
 * [com.custom.astrion.ui.ambient.AmbientScreen]). It reuses the screensaver's
 * idle timer, backlight and key handling, so the only timing here is which
 * players to watch and whether to fall back to a rest clock.
 *
 * `enabled` defaults off: turning it on changes what the remote shows on idle,
 * so a config opts in explicitly. With it off the existing screensaver is
 * unchanged.
 */
class AmbientOptions(val raw: Map<String, Any?>) {
    val enabled = raw.bool("enabled") ?: false
    /** Players to watch, in priority order. The first one `playing` wins. */
    val mediaPlayers = raw.strings("media_players")
    /** Show the brief's minimal rest clock when nothing plays; else the rich screensaver. */
    val restClock = raw.bool("rest_clock") ?: true
    val showAlbum = raw.bool("show_album") ?: true
    /** Very slow pool drift. Off by default: only worth it if it holds frame rate. */
    val drift = raw.bool("drift") ?: false
}

/** A data class, so a reload with the same `voice` block isn't a change. */
data class VoiceOptions(
    val pipeline: String?,
    val imageDir: String,
    /** `"always"`, `"docked"` (default) or anything else for off. */
    val wakeWord: String,
    val wakeWordUndockedMs: Long,
) {
    companion object {
        /** `wake_word_undocked_minutes` default: keep listening this long off the dock. */
        const val WAKE_WORD_UNDOCKED_MIN = 10

        fun from(raw: Map<String, Any?>) = VoiceOptions(
            pipeline = raw.str("pipeline"),
            imageDir = raw.str("image_dir") ?: "/sdcard/astrion/voice",
            wakeWord = raw.str("wake_word") ?: "docked",
            wakeWordUndockedMs = (raw.long("wake_word_undocked_minutes") ?: WAKE_WORD_UNDOCKED_MIN.toLong()) * 60_000,
        )
    }
}

class PowerOptions(raw: Map<String, Any?>) {
    /**
     * Applied to the system setting and re-applied whenever something else
     * changes it: the stock HaRemote app writes "never" (2147483647), which
     * kept an undocked remote's screen on until it ran flat. 0 = leave the
     * setting alone; -1 = never time out, so an undocked remote stays on its
     * screensaver (about 6% battery an hour).
     */
    val screenTimeoutSeconds = raw.int("screen_timeout_seconds") ?: 120
    /**
     * Back to the start page after this long without a touch or key press,
     * docked or not, screen on or off. 0 = stay where you left it.
     */
    val homeAfterSeconds = raw.int("home_after_seconds") ?: 300
    /** Listen for a pick-up this long after the screen goes off. */
    val motionWakeMinutes = raw.int("motion_wake_minutes") ?: 5
    /** Narrow the HA subscription after this long dark. */
    val screenOffFilterSeconds = raw.int("screen_off_filter_seconds") ?: 30
    /** Charging this long before it counts as docked. */
    val dockDebounceSeconds = raw.int("dock_debounce_seconds") ?: 5
    /** Grace period before brief dock contact loss counts as undocked. */
    val undockDebounceSeconds = raw.int("undock_debounce_seconds") ?: 0
    val reportEntity = raw.str("report_entity")
    val reportName = raw.str("report_name")
    val screenOffEntities = raw.strings("screen_off_entities")
    /**
     * Away sleep: an HA binary sensor that is `on` while the house looks
     * empty. Off the dock with the screen dark for [awayAfterMinutes] and the
     * sensor on, the remote turns its own Wi-Fi off (an idle hour costs about
     * 3% with it on, under 0.5% with it off). Unset: never.
     */
    val awayEntity = raw.str("away_entity")?.takeIf { it.isNotBlank() }
    val awayAfterMinutes = (raw.int("away_after_minutes") ?: 30).coerceIn(1, 1440)
    /** How often it comes back to report its battery and ask whether anyone is home. */
    val awayCheckInMinutes = (raw.int("away_check_in_minutes") ?: 60).coerceIn(5, 1440)
}

/** A `snooze` / `stop` action: `{ service, entity_id }`. */
data class AlarmAction(val service: String, val entityId: String?)

class AlarmOptions(raw: Map<String, Any?>) {
    val ringingEntity = raw.str("ringing_entity")
    val snoozeTimer = raw.str("snooze_timer")
    val infoEntity = raw.str("info_entity")
    val snooze = action(raw, "snooze")
    val stop = action(raw, "stop")

    /** What must keep arriving with the screen off for the alarm to work. */
    val entities: List<String> = listOfNotNull(ringingEntity, snoozeTimer, infoEntity)

    private companion object {
        fun action(raw: Map<String, Any?>, key: String): AlarmAction? {
            val m = FeatureOptions.block(raw, key)
            val service = m.str("service") ?: return null
            return AlarmAction(service, m.str("entity_id"))
        }
    }
}

class IrOptions(val raw: Map<String, Any?>) {
    @Suppress("UNCHECKED_CAST")
    val codes = raw["codes"] as? Map<String, Any?>
    /** How many times each frame is sent. */
    val repeat = (raw.int("repeat") ?: 1).coerceIn(1, 5)
    val toggleKey = raw.str("toggle_key") ?: "MENU"
    val toggleLong = raw.bool("toggle_long") ?: false
}

/**
 * BLE iBeacon transmitter config (`ble_beacon` block).
 *
 * Shared UUID/timings live in dashboard.json; each remote's `device.json`
 * turns it on and sets its own `major` (e.g. 141 or 227) so Bermuda tracks
 * every remote independently.
 */
data class BleBeaconOptions(
    val enabled: Boolean,
    val uuid: String?,
    val major: Int,
    val minor: Int,
    val txPowerAt1m: Int,
    /** Unused since v1.7.4 (one steady advertising session); still parsed so old configs load. */
    val burstSeconds: Int,
    /** Unused since v1.7.4, see [burstSeconds]. */
    val sleepGraceSeconds: Int,
    /**
     * Optional HA entity that says whether the proxies hear this remote (e.g.
     * Bermuda's `sensor.astrion_141_bermuda_area`). If it stays `unknown` or
     * `not_home` for [healAfterSeconds] while the app is connected and awake,
     * Bluetooth is switched off and on again: the one thing that has brought a
     * wedged MT6580 advertiser back.
     */
    val watchEntity: String? = null,
    val healAfterSeconds: Int = 180,
    val healMinIntervalMinutes: Int = 30,
) {
    constructor(raw: Map<String, Any?>) : this(
        enabled = raw.bool("enabled") ?: false,
        uuid = raw.str("uuid"),
        major = (raw.int("major") ?: 0).coerceIn(0, 65535),
        minor = (raw.int("minor") ?: 1).coerceIn(0, 65535),
        txPowerAt1m = (raw.int("tx_power_at_1m") ?: -59).coerceIn(-100, 20),
        burstSeconds = (raw.int("burst_seconds") ?: 15).coerceIn(3, 120),
        sleepGraceSeconds = (raw.int("sleep_grace_seconds") ?: 120).coerceIn(0, 3600),
        watchEntity = raw.str("watch_entity")?.takeIf { it.isNotBlank() },
        healAfterSeconds = (raw.int("heal_after_seconds") ?: 180).coerceIn(60, 3600),
        healMinIntervalMinutes = (raw.int("heal_min_interval_minutes") ?: 30).coerceIn(5, 1440),
    )

    val isConfigured: Boolean get() = enabled && !uuid.isNullOrBlank()
}

/**
 * One TV destination (e.g. Club Google TV Streamer vs Bedroom Google TV).
 */
data class TvProfile(
    val id: String,
    val label: String,
    val remoteEntity: String,
    val mediaEntity: String,
    val adbEntity: String?,
    val playEntity: String?,
    val artEntities: List<String>,
    /** `"media_player"` (e.g. Sonos) or `"remote"` (sends VOLUME_UP/DOWN/MUTE). */
    val volumeMode: String,
    val volumeEntity: String?,
    val cornerButton: Boolean,
    /** Optional HA script (e.g. `script.bedroom_tv_power_toggle`) that powers both Samsung + Google TV. */
    val powerScript: String? = null,
    /** Optional Samsung TV entity so the TV card power button reflects screen state even if Google TV sleeps. */
    val screenEntity: String? = null,
) {
    companion object {
        fun from(id: String, raw: Map<String, Any?>): TvProfile? {
            val remote = raw.str("remote_entity") ?: return null
            val media = raw.str("media_entity") ?: remote
            return TvProfile(
                id = id,
                label = raw.str("label") ?: id.replaceFirstChar(Char::uppercase),
                remoteEntity = remote,
                mediaEntity = media,
                adbEntity = raw.str("adb_entity")?.takeIf { it.isNotBlank() },
                playEntity = raw.str("play_entity")?.takeIf { it.isNotBlank() },
                artEntities = raw.strings("art_entities"),
                volumeMode = raw.str("volume_mode") ?: "media_player",
                volumeEntity = raw.str("volume_entity")?.takeIf { it.isNotBlank() },
                cornerButton = raw.bool("corner_button") ?: (id == "club"),
                powerScript = raw.str("power_script")?.takeIf { it.isNotBlank() },
                screenEntity = raw.str("screen_entity")?.takeIf { it.isNotBlank() },
            )
        }
    }
}

/**
 * Room-aware TV routing (`tv_routing` block).
 *
 * Watches [roomEntity] in Home Assistant (per remote via `device.json`): only
 * when its state matches [bedroomState] does the remote target [bedroom]; all
 * other states (club, kitchen, unknown, unavailable) default to [club].
 */
data class TvRoutingOptions(
    val roomEntity: String?,
    val bedroomState: String,
    val club: TvProfile?,
    val bedroom: TvProfile?,
    /**
     * HA scripts that take the target TV as variables (`tv`, `tv_adb`,
     * `tv_remote`, `tv_media`, `tv_screen`), e.g. `script.tv_open_app`. Keys
     * and tiles that run one of these get the active TV added to the call, so
     * script-driven app keys follow the room like the D-pad does.
     */
    val targetScripts: List<String> = emptyList(),
) {
    val isEnabled: Boolean get() = !roomEntity.isNullOrBlank() && club != null && bedroom != null

    companion object {
        fun from(raw: Map<String, Any?>): TvRoutingOptions = TvRoutingOptions(
            roomEntity = raw.str("room_entity")?.takeIf { it.isNotBlank() },
            bedroomState = raw.str("bedroom_state") ?: "bedroom",
            club = TvProfile.from("club", FeatureOptions.block(raw, "club")),
            bedroom = TvProfile.from("bedroom", FeatureOptions.block(raw, "bedroom")),
            targetScripts = raw.strings("target_scripts"),
        )
    }
}
