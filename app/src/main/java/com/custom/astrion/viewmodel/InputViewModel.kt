package com.custom.astrion.viewmodel

import android.content.Context
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.custom.astrion.config.AppConfigRepository
import com.custom.astrion.config.HotkeyConfig
import com.custom.astrion.config.JsonPlain
import com.custom.astrion.guide.Describer
import com.custom.astrion.guide.PressKind
import com.custom.astrion.ha.HaClient
import com.custom.astrion.ha.ServiceCall
import com.custom.astrion.input.HardwareKey
import com.custom.astrion.input.HardwareKeyRouter
import com.custom.astrion.input.KeyDispatcher
import com.custom.astrion.input.TvFocus
import com.custom.astrion.input.VolumeFocus
import com.custom.astrion.ir.IrBlaster
import com.custom.astrion.ui.StrongHaptics
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

data class InputUiState(
    val isIrMode: Boolean = false,
    val irLastKey: String? = null,
    val isIrAvailable: Boolean = false,
    val irStatusLine: String = "",
    val irCodes: Map<HardwareKey, Long> = IrBlaster.DEFAULT_CODES,
    val irRepeat: Int = 1,
    val volumeTriggerEpoch: Long = 0L,
    val lastVolumeEntityId: String = "media_player.club",
    /** The button guide (hold ☰) is open: hardware keys explain, not act. */
    val isGuideOpen: Boolean = false,
    /** The last button pressed while the guide was open. */
    val guidePress: GuidePress? = null,
)

/** A press the guide caught; [epoch] makes a repeat of the same press new. */
data class GuidePress(val key: HardwareKey, val kind: PressKind, val epoch: Long)

sealed interface InputIntent {
    data class ProcessKeyEvent(val event: KeyEvent) : InputIntent
    data class ProcessTouchEvent(val event: MotionEvent) : InputIntent
    object ToggleIrMode : InputIntent
    object CloseIrMode : InputIntent
    object OpenGuide : InputIntent
    object CloseGuide : InputIntent
    data class BlastIr(val key: HardwareKey) : InputIntent
}

sealed interface InputEffect {
    data class NavigateToPage(val pageName: String) : InputEffect
    object TriggerVoiceKey : InputEffect
    /** Mic held: dictate to the TV until [VoiceHoldEnd]. */
    object VoiceHoldStart : InputEffect
    object VoiceHoldEnd : InputEffect
    object DismissTopSheet : InputEffect
    data class ShowToast(val message: String) : InputEffect
    data class LaunchPackage(val packageName: String) : InputEffect
    object OpenSystemSettings : InputEffect
}

class InputViewModel(
    private val context: Context,
    val router: HardwareKeyRouter,
    val irBlaster: IrBlaster,
    private val client: HaClient,
    private val configRepo: AppConfigRepository,
    private val haptics: StrongHaptics,
) : ViewModel() {

    companion object {
        private const val IR_TOGGLE_DEBOUNCE_MS = 500L
        /** Shorter than other holds: you're waiting to speak. */
        private const val VOICE_HOLD_MS = 400L
        val IR_INTERCEPTED = setOf(
            HardwareKey.UP, HardwareKey.DOWN, HardwareKey.LEFT, HardwareKey.RIGHT,
            HardwareKey.CENTER,
            HardwareKey.VOLUME_UP, HardwareKey.VOLUME_DOWN,
            HardwareKey.MUTE, HardwareKey.PAGE_UP, HardwareKey.PAGE_DOWN,
            HardwareKey.POWER, HardwareKey.HOME, HardwareKey.BACK,
        )
    }

    private val _uiState = MutableStateFlow(
        InputUiState(
            isIrAvailable = irBlaster.available,
            irStatusLine = irBlaster.statusLine(),
        )
    )
    val uiState: StateFlow<InputUiState> = _uiState.asStateFlow()

    private val _effects = Channel<InputEffect>(Channel.BUFFERED)
    val effects: Flow<InputEffect> = _effects.receiveAsFlow()

    val dispatcher = KeyDispatcher(
        router = router,
        scope = viewModelScope,
        onHoldFired = { haptics.tick() },
        onTapFired = { haptics.tick() },
    )

    /** The mic key: a tap talks to the house, a hold types on the TV. */
    private var voiceHeld = false
    private val voiceDispatcher = KeyDispatcher(
        router = HardwareKeyRouter().apply {
            on(HardwareKey.VOICE) { _effects.trySend(InputEffect.TriggerVoiceKey); true }
            onLong(HardwareKey.VOICE) {
                voiceHeld = true
                _effects.trySend(InputEffect.VoiceHoldStart)
                true
            }
        },
        scope = viewModelScope,
        onHoldFired = { haptics.tick() },
        longPressMs = VOICE_HOLD_MS,
    )

    private var lastIrToggleMs = 0L

    /**
     * While the guide is open every key goes here instead: same tap / double
     * / hold timing as the real bindings (so practising feels the same), but
     * each handler only reports the press to the guide.
     */
    private val practiceRouter = HardwareKeyRouter()
    private val practiceDispatcher = KeyDispatcher(
        router = practiceRouter,
        scope = viewModelScope,
        onHoldFired = { haptics.tick() },
        onTapFired = { haptics.tick() },
    )
    private var guideEpoch = 0L

    init {
        // Observe config for hotkeys and IR table updates
        viewModelScope.launch {
            configRepo.configFlow.collect { result ->
                val config = result.config
                TvFocus.setOptions(config.features.tvRouting)
                bindHotkeys(config.hotkeys, config.longHotkeys, config.doubleHotkeys)
            }
        }
    }

    fun bindHotkeys(
        short: List<HotkeyConfig>,
        long: List<HotkeyConfig>,
        double: List<HotkeyConfig> = emptyList(),
    ) {
        router.clear()
        dispatcher.pageJumpKeys.clear()
        dispatcher.cancelPendingSingle()

        short.forEach { hk ->
            val key = runCatching { HardwareKey.valueOf(hk.key.uppercase()) }.getOrNull() ?: return@forEach
            router.on(key) { runHotkey(hk) }
            if (hk.page != null && hk.then.isEmpty()) dispatcher.pageJumpKeys += key
        }
        long.forEach { hk ->
            val key = runCatching { HardwareKey.valueOf(hk.key.uppercase()) }.getOrNull() ?: return@forEach
            router.onLong(key) { runHotkey(hk) }
        }
        double.forEach { hk ->
            val key = runCatching { HardwareKey.valueOf(hk.key.uppercase()) }.getOrNull() ?: return@forEach
            router.onDouble(key) { runHotkey(hk) }
        }

        val config = configRepo.getCurrentResult().config
        val irOpts = config.features.ir
        val codes = IrBlaster.fromConfig(irOpts.codes)
        val repeat = irOpts.repeat
        _uiState.update { it.copy(irCodes = codes, irRepeat = repeat) }

        bindIrToggle()
        bindPractice(short, long, double)
    }

    private fun bindPractice(short: List<HotkeyConfig>, long: List<HotkeyConfig>, double: List<HotkeyConfig>) {
        practiceDispatcher.cancelPending()
        practiceRouter.clear()
        val ir = configRepo.getCurrentResult().config.features.ir
        fun has(list: List<HotkeyConfig>, key: HardwareKey) = list.any { it.key.equals(key.name, ignoreCase = true) }
        HardwareKey.entries.filter { it != HardwareKey.UNKNOWN }.forEach { key ->
            fun report(kind: PressKind): () -> Boolean = {
                _uiState.update { it.copy(guidePress = GuidePress(key, kind, ++guideEpoch)) }
                true
            }
            val irHere = ir.toggleKey.equals(key.name, ignoreCase = true)
            practiceRouter.on(key, report(PressKind.TAP))
            if (has(long, key) || key == HardwareKey.VOICE || (irHere && ir.toggleLong)) practiceRouter.onLong(key, report(PressKind.HOLD))
            if (has(double, key)) practiceRouter.onDouble(key, report(PressKind.DOUBLE))
        }
    }

    fun openGuide() {
        dispatcher.cancelPending()
        voiceDispatcher.cancelPending()
        practiceDispatcher.cancelPending()
        val wasOpen = _uiState.value.isGuideOpen
        _uiState.update { it.copy(isGuideOpen = true, isIrMode = false, guidePress = null) }
        if (!wasOpen) guideHook("on_open")
    }

    fun closeGuide() {
        practiceDispatcher.cancelPending()
        val wasOpen = _uiState.value.isGuideOpen
        _uiState.update { it.copy(isGuideOpen = false, guidePress = null) }
        if (wasOpen) guideHook("on_close")
    }

    /**
     * `guide.on_open` / `guide.on_close` in dashboard.json: a service call
     * run as the guide opens or closes, e.g. putting the full-screen guide
     * up on the TV and taking it down again:
     *   "on_open": { "service": "script.turn_on", "entity_id": "script.tv_remote_guide_show" }
     */
    private fun guideHook(name: String) {
        val guide = configRepo.getCurrentResult().config.options["guide"] as? Map<*, *> ?: return
        val hook = guide[name] as? Map<*, *> ?: return
        val service = hook["service"] as? String ?: return
        @Suppress("UNCHECKED_CAST")
        val data = (hook["data"] as? Map<String, Any?>).orEmpty()
        client.callService(ServiceCall.fromConfig(service, hook["entity_id"] as? String, data), confirm = false)
    }

    private fun bindIrToggle() {
        val config = configRepo.getCurrentResult().config
        val opts = config.features.ir
        val key = runCatching { HardwareKey.valueOf(opts.toggleKey.uppercase()) }.getOrNull() ?: return
        val toggle = {
            toggleIrMode()
            true
        }
        if (opts.toggleLong) router.onLong(key, toggle) else router.on(key, toggle)
    }

    fun toggleIrMode() {
        val now = SystemClock.uptimeMillis()
        if (now - lastIrToggleMs < IR_TOGGLE_DEBOUNCE_MS) return
        lastIrToggleMs = now
        val nextMode = !_uiState.value.isIrMode
        _uiState.update {
            it.copy(
                isIrMode = nextMode,
                irLastKey = null,
                isIrAvailable = irBlaster.available,
                irStatusLine = irBlaster.statusLine(),
            )
        }
        if (nextMode && !irBlaster.available) {
            viewModelScope.launch {
                _effects.send(InputEffect.ShowToast("No IR emitter available on this device"))
            }
        }
    }

    fun closeIrMode() {
        _uiState.update { it.copy(isIrMode = false) }
    }

    private fun runHotkey(hk: HotkeyConfig): Boolean {
        hk.page?.let { pageName ->
            viewModelScope.launch {
                _effects.send(InputEffect.DismissTopSheet)
                _effects.send(InputEffect.NavigateToPage(pageName))
            }
            return true
        }
        val ran = runAction(hk)
        hk.then.forEach { runAction(it) }
        return ran || hk.then.isNotEmpty()
    }

    private fun runAction(hk: HotkeyConfig): Boolean {
        val service = hk.service ?: return false
        val tvRouting = configRepo.getCurrentResult().config.features.tvRouting
        val activeTv = TvFocus.activeProfile { client.live[it] }

        // A zone picked on the Zones tab takes the volume and mute keys.
        val isVolumeKey = service == "astrion.toggle_mute" ||
            service == "media_player.volume_up" || service == "media_player.volume_down" ||
            service == "media_player.volume_mute"

        // When no Sonos zone is pinned on the Zones tab and the active TV
        // profile uses remote-step volume (e.g. Bedroom Google TV), send
        // VOLUME_UP / VOLUME_DOWN / MUTE straight to that TV's remote entity.
        if (isVolumeKey && VolumeFocus.selected.value == null && activeTv != null &&
            activeTv.volumeMode == "remote" && activeTv.volumeEntity != null
        ) {
            val remoteCmd = when (service) {
                "media_player.volume_up" -> "VOLUME_UP"
                "media_player.volume_down" -> "VOLUME_DOWN"
                "astrion.toggle_mute", "media_player.volume_mute" -> "MUTE"
                else -> null
            }
            if (remoteCmd != null) {
                client.callService(
                    ServiceCall.of("remote", "send_command", activeTv.volumeEntity, "command" to remoteCmd),
                    confirm = false,
                )
                return true
            }
        }

        // Route Club TV hotkeys (D-pad, Back, Home, Power, and ADB app keys) to
        // the active TV profile (Bedroom TV when in the bedroom, Club otherwise).
        val clubProfile = tvRouting.club
        if (activeTv != null && clubProfile != null) {
            if (service == "remote.send_command" &&
                hk.entityId == clubProfile.remoteEntity &&
                (hk.data["command"] as? String).equals("POWER", ignoreCase = true) &&
                activeTv.powerScript != null
            ) {
                client.callService(
                    ServiceCall("script", "turn_on", activeTv.powerScript, label = "${activeTv.label} power"),
                    confirm = true,
                )
                return true
            }
            if (activeTv.id != clubProfile.id) {
                if (service == "remote.send_command" && hk.entityId == clubProfile.remoteEntity) {
                    val data = hk.data.mapValues { JsonPlain.toJson(it.value) }
                    val quiet = hk.label == null
                    client.callService(
                        ServiceCall("remote", "send_command", activeTv.remoteEntity, data, label = toastLabel(hk)),
                        confirm = !quiet,
                    )
                    return true
                }
                if (service == "androidtv.adb_command" && hk.entityId == clubProfile.adbEntity) {
                    // The bedroom Chromecast forgets adb-over-network on every
                    // reboot, so an unavailable adb entity falls back to the
                    // androidtv_remote app launch below.
                    val targetAdb = activeTv.adbEntity?.takeUnless { client.live[it]?.isUnavailable ?: true }
                    if (targetAdb != null) {
                        val data = hk.data.mapValues { JsonPlain.toJson(it.value) }
                        val quiet = hk.label == null
                        client.callService(
                            ServiceCall("androidtv", "adb_command", targetAdb, data, label = toastLabel(hk)),
                            confirm = !quiet,
                        )
                        return true
                    }
                    // No ADB on this TV yet: launch app hotkeys via androidtv_remote activity.
                    val activity = TvFocus.resolveAppActivity(hk)
                    if (activity != null) {
                        client.callService(
                            ServiceCall.of("remote", "turn_on", activeTv.remoteEntity, "activity" to activity)
                                .copy(label = "${toastLabel(hk)} (${activeTv.label})"),
                            confirm = true,
                        )
                        return true
                    }
                    // Non-app ADB follow-ups (like HOME's `then` onetouchplay) are skipped cleanly.
                    return false
                }
            }
        }

        val defaultVolumeEntity = if (isVolumeKey && activeTv?.volumeEntity != null && activeTv.volumeMode == "media_player") {
            activeTv.volumeEntity
        } else {
            hk.entityId
        }
        val entityId = if (isVolumeKey) VolumeFocus.target(defaultVolumeEntity) else hk.entityId

        if (service == "astrion.toggle_mute" || service.contains("volume_") || service.contains("volume")) {
            _uiState.update {
                it.copy(
                    volumeTriggerEpoch = System.currentTimeMillis(),
                    lastVolumeEntityId = entityId ?: it.lastVolumeEntityId,
                )
            }
        }

        when (service) {
            "astrion.toggle_mute" -> {
                if (entityId == null) return false
                val muted = client.live[entityId]?.attrString("is_volume_muted") == "true"
                client.callService(
                    ServiceCall.of("media_player", "volume_mute", entityId, "is_volume_muted" to !muted)
                )
                return true
            }
            "astrion.unjoin_others" -> {
                if (entityId == null) return false
                client.live[entityId]?.attrStringList("group_members")
                    ?.filter { it != entityId }
                    ?.forEach { client.callService(ServiceCall("media_player", "unjoin", entityId = it)) }
                return true
            }
            "astrion.open_guide" -> {
                openGuide()
                return true
            }
            "astrion.open_settings" -> {
                viewModelScope.launch {
                    _effects.send(InputEffect.OpenSystemSettings)
                }
                return true
            }
            "astrion.launch" -> {
                val pkg = hk.data["package"] as? String ?: return false
                viewModelScope.launch {
                    _effects.send(InputEffect.LaunchPackage(pkg))
                }
                return true
            }
        }
        val domain = service.substringBefore('.')
        val svc = service.substringAfter('.')
        // Script-driven app keys (script.tv_open_app etc.) learn which TV the
        // remote is aimed at, so they follow the room like the D-pad.
        val rawData = TvFocus.scriptTargetData(service, entityId, hk.data) { client.live[it] } ?: hk.data
        val data = rawData.mapValues { JsonPlain.toJson(it.value) }
        // D-pad and plumbing stay silent; a labelled adb command (the colour
        // keys' "Plex on the TV") is a real action and says so.
        val quiet = svc.startsWith("volume_") ||
            ((domain == "remote" || domain == "androidtv") && hk.label == null)
        client.callService(ServiceCall(domain, svc, entityId, data, label = toastLabel(hk)), confirm = !quiet)
        return true
    }

    /** VOLUME_UP -> "Volume up": IR mode is for guests, not hex codes. */
    private fun irKeyName(key: HardwareKey): String = when (key.name) {
        "DPAD_UP" -> "Up"
        "DPAD_DOWN" -> "Down"
        "DPAD_LEFT" -> "Left"
        "DPAD_RIGHT" -> "Right"
        "DPAD_CENTER", "OK" -> "OK"
        else -> key.name.replace('_', ' ').lowercase().replaceFirstChar(Char::uppercase)
    }

    /** "Jellyfin", "Long lights": the config label, else the guide's own phrase for the key. */
    private fun toastLabel(hk: HotkeyConfig): String {
        val phrase = describer.hotkey(hk)
        // "Runs “Long lights”" reads oddly after a tick; the name alone is enough.
        return Regex("^Runs “(.+)”$").find(phrase)?.groupValues?.get(1) ?: phrase
    }

    private val describer = Describer { id ->
        client.live[id]?.friendlyName?.takeIf { it != id }
    }

    fun handleKeyEvent(event: KeyEvent, isScreensaverOn: Boolean): Boolean {
        val code = event.keyCode
        val key = HardwareKey.fromKeyCode(code)

        // Whatever else is on screen by now, letting go ends the dictation.
        if (key == HardwareKey.VOICE && event.action == KeyEvent.ACTION_UP && voiceHeld) {
            voiceHeld = false
            _effects.trySend(InputEffect.VoiceHoldEnd)
            return voiceDispatcher.handle(code, event.action, event.repeatCount)
        }

        // When screensaver is active, pass-through keys wake the screen AND execute;
        // all other keys only wake the screen and are swallowed.
        if (isScreensaverOn) {
            val screensaver = configRepo.getCurrentResult().config.features.screensaver
            if (!screensaver.passesThrough(key.name)) {
                return true
            }
        }

        // Guide: every button is explained instead of run, VOICE included.
        if (_uiState.value.isGuideOpen) {
            if (key == HardwareKey.UNKNOWN) return false
            return practiceDispatcher.handle(code, event.action, event.repeatCount)
        }

        // IR Mode interception
        if (_uiState.value.isIrMode && key in IR_INTERCEPTED) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                val codeHex = _uiState.value.irCodes[key]
                if (codeHex == null) {
                    _uiState.update { it.copy(irLastKey = "${irKeyName(key)}: not set up for the TV") }
                } else {
                    viewModelScope.launch {
                        val ok = irBlaster.blastAsync(codeHex, _uiState.value.irRepeat)
                        _uiState.update {
                            it.copy(
                                irLastKey = if (ok) "Sent: ${irKeyName(key)}"
                                else "${irKeyName(key)} didn't send. Point it at the TV and try again"
                            )
                        }
                    }
                }
            }
            return true
        }

        if (key == HardwareKey.VOICE) return voiceDispatcher.handle(code, event.action, event.repeatCount)

        if (!dispatcher.isBound(code)) {
            return false
        }

        return dispatcher.handle(code, event.action, event.repeatCount)
    }

    fun handleTouchEvent(ev: MotionEvent, isScreensaverOn: Boolean): Boolean {
        if (isScreensaverOn) {
            return true
        }
        return false
    }

    fun onIntent(intent: InputIntent) {
        when (intent) {
            is InputIntent.ProcessKeyEvent -> handleKeyEvent(intent.event, false)
            is InputIntent.ProcessTouchEvent -> handleTouchEvent(intent.event, false)
            InputIntent.ToggleIrMode -> toggleIrMode()
            InputIntent.CloseIrMode -> closeIrMode()
            InputIntent.OpenGuide -> openGuide()
            InputIntent.CloseGuide -> closeGuide()
            is InputIntent.BlastIr -> {
                val codeHex = _uiState.value.irCodes[intent.key]
                if (codeHex != null) {
                    viewModelScope.launch {
                        val ok = irBlaster.blastAsync(codeHex, _uiState.value.irRepeat)
                        _uiState.update {
                            it.copy(
                                irLastKey = if (ok) "Sent: ${irKeyName(intent.key)}"
                                else "${irKeyName(intent.key)} didn't send. Point it at the TV and try again"
                            )
                        }
                    }
                }
            }
        }
    }
}
