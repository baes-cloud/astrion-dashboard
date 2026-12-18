package com.custom.astrion.input

import com.custom.astrion.config.HotkeyConfig
import com.custom.astrion.config.TvProfile
import com.custom.astrion.config.TvRoutingOptions
import com.custom.astrion.ha.EntityState
import com.custom.astrion.ha.ServiceCall
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Room-aware TV target resolver (sibling to [VolumeFocus]).
 *
 * Watches the configured Home Assistant room sensor (e.g.
 * `sensor.astrion_141_tv_target`): ONLY when its state matches `bedroomState`
 * (`"bedroom"`) does the remote target the Bedroom Google TV; every other
 * state (club, kitchen, unknown, unavailable) defaults to the Club Google TV
 * Streamer.
 *
 * A user tap on the TV card's target badge can temporarily pin `"bedroom"` or
 * `"club"`, and putting the remote back on a dock clears the pin back to Auto.
 */
object TvFocus {
    private val _options = MutableStateFlow(TvRoutingOptions(null, "bedroom", null, null))
    val options: StateFlow<TvRoutingOptions> = _options.asStateFlow()

    /** `null` = Auto (follow HA room sensor), `"bedroom"` or `"club"` = pinned. */
    private val _manualOverride = MutableStateFlow<String?>(null)
    val manualOverride: StateFlow<String?> = _manualOverride.asStateFlow()

    fun setOptions(opts: TvRoutingOptions) {
        _options.value = opts
    }

    fun select(profileId: String?) {
        _manualOverride.value = profileId
    }

    fun clearOverride() {
        _manualOverride.value = null
    }

    /**
     * Toggles manual target override from the current effective profile:
     * Auto (Club) -> Pin Bedroom -> Pin Club -> Auto.
     */
    fun cycleOverride(currentEffectiveId: String) {
        _manualOverride.value = when (_manualOverride.value) {
            null -> if (currentEffectiveId == "bedroom") "club" else "bedroom"
            "bedroom" -> "club"
            else -> null
        }
    }

    /**
     * Resolve the active [TvProfile] for the current HA state. Returns `null`
     * when `tv_routing` isn't configured, so callers keep their static config.
     */
    fun activeProfile(entityLookup: (String) -> EntityState?): TvProfile? {
        val opts = _options.value
        if (!opts.isEnabled) return null
        val club = opts.club ?: return null
        val bedroom = opts.bedroom ?: return null

        val override = _manualOverride.value
        if (override == "bedroom") return bedroom
        if (override == "club") return club

        val roomState = opts.roomEntity?.let { entityLookup(it)?.state }
        return if (roomState.equals(opts.bedroomState, ignoreCase = true)) bedroom else club
    }

    private val MONKEY_PKG = Regex("""monkey\s+-p\s+([A-Za-z0-9._]+)""")

    /**
     * Extract an Android TV app package name from a hotkey so it can launch via
     * `remote.turn_on` (`activity`) on TVs that don't have ADB enabled yet.
     */
    fun resolveAppActivity(hk: HotkeyConfig): String? = resolveAppActivity(hk.data)

    fun resolveAppActivity(data: Map<String, Any?>): String? {
        (data["activity"] as? String)?.takeIf { it.isNotBlank() }?.let { return it }
        val cmd = data["command"] as? String ?: return null
        return MONKEY_PKG.find(cmd)?.groupValues?.get(1)
    }

    /** The active TV as script variables; unset entities are left out so HA's `default()` applies. */
    fun targetVariables(profile: TvProfile): Map<String, Any?> = buildMap {
        put("tv", profile.id)
        put("tv_label", profile.label)
        put("tv_remote", profile.remoteEntity)
        put("tv_media", profile.mediaEntity)
        profile.adbEntity?.let { put("tv_adb", it) }
        profile.screenEntity?.let { put("tv_screen", it) }
    }

    /**
     * For a call to one of `tv_routing.target_scripts`, the call's data with
     * the active TV added as variables (values the config sets itself win).
     * `script.turn_on` carries them under `variables`; calling the script
     * directly (`script.tv_open_app`) takes them as top-level data.
     * Returns `null` when the call isn't to a target script, routing is off,
     * or no script is listed.
     */
    @Suppress("UNCHECKED_CAST")
    fun scriptTargetData(
        service: String,
        entityId: String?,
        data: Map<String, Any?>,
        entityLookup: (String) -> EntityState?,
    ): Map<String, Any?>? {
        val scripts = _options.value.targetScripts
        if (scripts.isEmpty()) return null
        val viaTurnOn = service == "script.turn_on" && entityId != null && entityId in scripts
        val direct = service != "script.turn_on" && service.startsWith("script.") && service in scripts
        if (!viaTurnOn && !direct) return null
        val vars = targetVariables(activeProfile(entityLookup) ?: return null)
        return if (viaTurnOn) {
            val own = (data["variables"] as? Map<String, Any?>).orEmpty()
            data + ("variables" to (vars + own))
        } else {
            vars + data
        }
    }

    /**
     * Rewrite a card button's service call (e.g. Watch & Inputs tiles for
     * Jellyfin, Plex, ABC iview, TV Home) when targeting the Bedroom TV, and
     * add the active TV to calls to `tv_routing.target_scripts`.
     * Returns `null` if the call should run as configured.
     */
    fun rewriteButtonCall(
        service: String,
        entityId: String?,
        data: Map<String, Any?>,
        label: String?,
        entityLookup: (String) -> EntityState?,
    ): ServiceCall? {
        val opts = _options.value
        scriptTargetData(service, entityId, data, entityLookup)?.let {
            return ServiceCall.fromConfig(service, entityId, it)
        }
        val club = opts.club ?: return null
        val active = activeProfile(entityLookup) ?: return null
        if (active.id == club.id) return null

        if (service == "remote.send_command" && entityId == club.remoteEntity) {
            return ServiceCall.fromConfig("remote.send_command", active.remoteEntity, data)
                .let { if (label != null) it.copy(label = "$label (${active.label})") else it }
        }
        if (service == "androidtv.adb_command" && entityId == club.adbEntity) {
            // Unavailable adb (the bedroom Chromecast loses it on reboot): launch over androidtv_remote.
            val targetAdb = active.adbEntity?.takeUnless { entityLookup(it)?.isUnavailable ?: true }
            if (targetAdb != null) {
                return ServiceCall.fromConfig("androidtv.adb_command", targetAdb, data)
                    .let { if (label != null) it.copy(label = "$label (${active.label})") else it }
            }
            val activity = resolveAppActivity(data) ?: return null
            return ServiceCall.of("remote", "turn_on", active.remoteEntity, "activity" to activity)
                .let { if (label != null) it.copy(label = "$label (${active.label})") else it }
        }
        return null
    }
}
