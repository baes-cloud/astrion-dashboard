package com.custom.astrion.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.custom.astrion.config.AppConfig
import com.custom.astrion.config.AppConfigRepository
import com.custom.astrion.config.DashboardConfig
import com.custom.astrion.ha.ConnectionState
import com.custom.astrion.ha.HaClient
import com.custom.astrion.ha.ServiceCall
import com.custom.astrion.ui.*
import com.custom.astrion.input.TvFocus
import com.custom.astrion.voice.TvTyping
import com.custom.astrion.voice.VoicePhase
import com.custom.astrion.voice.VoiceSession
import com.custom.astrion.voice.VoiceState
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

data class DashboardUiState(
    val config: AppConfig = DashboardConfig.fallback,
    val configNotice: String? = null,
    val currentPage: Int = 0,
    val navTarget: Int? = null,
    val navEpoch: Int = 0,
    val connectionState: ConnectionState = ConnectionState.DISCONNECTED,
    val activeAlarm: AlarmUiState? = null,
    val isAlarmHidden: Boolean = false,
    val activeAlerts: List<ActiveAlert> = emptyList(),
    val hiddenAlertTokens: Set<String> = emptySet(),
    val doorbell: DoorbellRing? = null,
    /** Where the doorbell's Let in is: null until pressed. */
    val letIn: LetInPhase? = null,
    val hiddenDoorbellToken: String? = null,
    val toastMessage: ToastMessage? = null,
    val voiceState: VoiceState = VoiceState(),
    /** Dictated while Plex was up but not on its search page: search for it here instead. */
    val plexQuery: String? = null,
) {
    /**
     * A ringing alarm, or an `alarm`-severity alert, is on screen: the power
     * state machine keeps the screen on while this holds. A `warning` alert
     * only wakes the screen; the normal timeout then applies.
     */
    val holdsScreen: Boolean
        get() = (activeAlarm?.ringing == true && !isAlarmHidden) ||
            activeAlerts.firstOrNull()?.spec?.severity == "alarm" ||
            doorbell != null
}

sealed interface DashboardIntent {
    data class NavigateToPage(val pageIndex: Int) : DashboardIntent
    data class NavigateToPageByName(val pageName: String) : DashboardIntent
    object NavTargetHandled : DashboardIntent
    /** The dashboard reports the page on screen (a swipe never asks first). */
    data class PageShown(val pageIndex: Int) : DashboardIntent
    data class ReloadConfig(val force: Boolean = false) : DashboardIntent
    object ToggleVoice : DashboardIntent
    /** Mic held: dictate to whichever TV the remote is on, until [EndTyping]. */
    object StartTyping : DashboardIntent
    object EndTyping : DashboardIntent
    object ClosePlexSearch : DashboardIntent
    object CancelVoice : DashboardIntent
    object StopVoiceListening : DashboardIntent
    object SnoozeAlarm : DashboardIntent
    object DismissAlarm : DashboardIntent
    object HideAlarm : DashboardIntent
    data class TriggerAlertAction(val action: AlertAction) : DashboardIntent
    data class DismissAlert(val token: String) : DashboardIntent
    data class LetIn(val action: AlertAction) : DashboardIntent
    object HideDoorbell : DashboardIntent
    object ClearToast : DashboardIntent
    object Foreground : DashboardIntent
    object Background : DashboardIntent
    object RetryConnection : DashboardIntent
    /** From the power state machine: docked, in the undocked grace, or "always". */
    data class SetWakeWordWanted(val wanted: Boolean) : DashboardIntent
}

sealed interface DashboardEffect {
    object RequestRecordAudioPermission : DashboardEffect
    data class WakeScreenForAlarm(val isRinging: Boolean) : DashboardEffect
    object BringActivityToFront : DashboardEffect
    /** The wake word was heard: light the screen, come to the front, chime. */
    object WakeWordHeard : DashboardEffect
}

class DashboardViewModel(
    val client: HaClient,
    val voice: VoiceSession,
    val configRepo: AppConfigRepository,
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        DashboardUiState(
            config = configRepo.getCurrentResult().config,
            configNotice = configRepo.getCurrentResult().notice,
            currentPage = configRepo.getCurrentResult().config.startPage,
        )
    )
    val uiState: StateFlow<DashboardUiState> = _uiState.asStateFlow()

    private val _effects = Channel<DashboardEffect>(Channel.BUFFERED)
    val effects: Flow<DashboardEffect> = _effects.receiveAsFlow()

    private var toastJob: Job? = null
    private var alertsJob: Job? = null
    private var doorbellJob: Job? = null
    @Volatile private var cachedAlertSpecs: List<AlertSpec> = emptyList()
    @Volatile private var cachedDoorbell: DoorbellSpec? = null
    private var lastDoorbellToken: String? = null
    private var lastAlarmPhase: Int = 0
    private var lastAlertToken: String? = null
    private val wakeWordWanted = MutableStateFlow(false)

    init {
        // Observe config updates
        viewModelScope.launch {
            configRepo.configFlow.collect { res ->
                val specs = AlertSpec.parse(res.config.options["alerts"])
                cachedAlertSpecs = specs
                cachedDoorbell = DoorbellSpec.parse(res.config.options["doorbell"])
                val watched = res.config.features.alarm.entities.toMutableSet()
                cachedDoorbell?.let { watched += it.entities }
                specs.forEach { s ->
                    watched += s.entity
                    s.unlessEntity?.let { watched += it }
                }
                res.config.features.power.awayEntity?.let { watched += it }
                client.alertWatchIds = watched
                client.trustedTlsHosts = (res.config.options["trusted_tls_hosts"] as? List<*>)
                    ?.filterIsInstance<String>()?.toSet().orEmpty()
                _uiState.update { current ->
                    current.copy(
                        config = res.config,
                        configNotice = res.notice,
                    )
                }
                updateAlertsAndAlarms()
            }
        }

        // Observe connection
        viewModelScope.launch {
            client.connection.collect { conn ->
                _uiState.update { it.copy(connectionState = conn) }
            }
        }

        // Ensure HA connection is active
        if (client.connection.value == ConnectionState.DISCONNECTED || client.connection.value == ConnectionState.ERROR) {
            client.connect()
        }

        // Observe voice
        viewModelScope.launch {
            voice.state.collect { vState ->
                _uiState.update { it.copy(voiceState = vState) }
            }
        }

        // Observe outcomes for toast
        viewModelScope.launch {
            client.outcomes.collect { outcome ->
                val label = callLabel(outcome.call)
                val now = System.nanoTime()
                val msg = when (outcome.kind) {
                    HaClient.CallOutcome.Kind.SENT -> {
                        showSending(ToastMessage(now, "$label…", sticky = true))
                        return@collect
                    }
                    HaClient.CallOutcome.Kind.DONE -> ToastMessage(now, "✓  $label")
                    HaClient.CallOutcome.Kind.FAILED -> ToastMessage(now, "Didn't work: $label", outcome.error, bad = true)
                    HaClient.CallOutcome.Kind.QUEUED -> ToastMessage(now, "Offline", "Will send when Home Assistant is back", bad = true)
                    HaClient.CallOutcome.Kind.DROPPED -> ToastMessage(now, "Not sent: $label", "Home Assistant was offline too long", bad = true)
                    HaClient.CallOutcome.Kind.NOT_SENT -> ToastMessage(now, "Not sent: $label", "Home Assistant is offline", bad = true)
                }
                showToast(msg)
            }
        }

        // Observe HA entities for alarms and alerts
        viewModelScope.launch {
            client.entities.collect {
                updateAlertsAndAlarms()
            }
        }

        voice.onWakeWord = { _effects.trySend(DashboardEffect.WakeWordHeard) }
        watchWakeWord()
    }

    /**
     * Arms the wake word while the power state wants it and it can work
     * (mic permission, HA connected, no voice run in progress), disarms it
     * otherwise. Re-checked whenever one of those changes, and when a failed
     * run's backoff ends or permission might have been granted in Settings.
     */
    private fun watchWakeWord() {
        viewModelScope.launch {
            combine(
                wakeWordWanted,
                client.connection,
                voice.state.map { it.armed to it.phase }.distinctUntilChanged(),
            ) { _, _, _ -> }.collectLatest {
                while (true) {
                    val wait = updateWakeWord() ?: break
                    delay(wait)
                }
            }
        }
    }

    /** Arm or disarm to match; returns when to look again, or null if only an event can change it. */
    private fun updateWakeWord(): Long? {
        val wanted = wakeWordWanted.value
        val can = voice.hasPermission && client.connection.value == ConnectionState.CONNECTED
        val s = voice.state.value
        val backoffLeft = voice.lastWakeFailureAt + WAKE_WORD_BACKOFF_MS - System.currentTimeMillis()
        if (wanted && can && !s.armed && s.phase == VoicePhase.IDLE && backoffLeft <= 0) {
            voice.armWakeWord(uiState.value.config.features.voice.pipeline)
        } else if (!(wanted && can) && s.armed) {
            voice.disarm()
        }
        return listOfNotNull(
            backoffLeft.takeIf { wanted && can && it > 0 },
            WAKE_WORD_RECHECK_MS.takeIf { wanted && !can },
        ).minOrNull()?.coerceAtLeast(250L)
    }

    override fun onCleared() {
        voice.onWakeWord = null
        voice.disarm()
        super.onCleared()
    }

    /** A name a guest would recognise: the call's label, else the entity's friendly name. */
    private fun callLabel(call: ServiceCall): String {
        call.label?.let { return it }
        val id = call.entityId
        if (id != null) {
            client.live[id]?.friendlyName?.takeIf { it != id }?.let { return it }
            return id.substringAfter('.').replace('_', ' ').replaceFirstChar(Char::uppercase)
        }
        return call.service.replace('_', ' ').replaceFirstChar(Char::uppercase)
    }

    /**
     * Shown the moment a hardware-key call goes out, so a slow Wi-Fi round
     * trip doesn't read as "nothing happened" and get pressed again. DONE or
     * FAILED replaces it; if HA hasn't answered in a few seconds it says so.
     */
    private fun showSending(msg: ToastMessage) {
        toastJob?.cancel()
        _uiState.update { it.copy(toastMessage = msg) }
        toastJob = viewModelScope.launch {
            delay(SLOW_REPLY_MS)
            _uiState.update {
                if (it.toastMessage?.id == msg.id) it.copy(toastMessage = msg.copy(detail = "Still waiting for Home Assistant"))
                else it
            }
            delay(SENDING_GIVE_UP_MS)
            _uiState.update { if (it.toastMessage?.id == msg.id) it.copy(toastMessage = null) else it }
        }
    }

    private fun showToast(msg: ToastMessage) {
        toastJob?.cancel()
        _uiState.update { it.copy(toastMessage = msg) }
        toastJob = viewModelScope.launch {
            delay(4000L)
            _uiState.update { it.copy(toastMessage = null) }
        }
    }

    private fun startWatchers() {
        updateAlertsAndAlarms()
    }

    private fun updateAlertsAndAlarms() {
        val now = System.currentTimeMillis()
        val live = client.current
        val alarmState = alarmUiState(uiState.value.config.features.alarm, live)
        val phase = alarmState?.let { if (it.ringing) 1 else 2 } ?: 0

        val specs = cachedAlertSpecs
        val active = activeAlerts(specs, live, now)
        val hidden = uiState.value.hiddenAlertTokens
        val filtered = active.filter { it.token !in hidden }

        val ring = doorbellRing(cachedDoorbell, live, now)?.takeIf { it.token != uiState.value.hiddenDoorbellToken }

        val unhideAlarm = phase != lastAlarmPhase && phase == 1
        _uiState.update {
            it.copy(
                activeAlarm = alarmState,
                isAlarmHidden = if (unhideAlarm) false else it.isAlarmHidden,
                activeAlerts = filtered,
                doorbell = ring,
            )
        }

        // A new ring wakes the screen and comes to the front, like an alarm,
        // then takes itself down when it times out.
        if (ring?.token != lastDoorbellToken) {
            lastDoorbellToken = ring?.token
            doorbellJob?.cancel()
            if (ring != null) _uiState.update { it.copy(letIn = null) }
            if (ring != null) {
                _effects.trySend(DashboardEffect.WakeScreenForAlarm(isRinging = true))
                _effects.trySend(DashboardEffect.BringActivityToFront)
                doorbellJob = viewModelScope.launch {
                    delay((ring.untilMs - System.currentTimeMillis()).coerceAtLeast(50L))
                    updateAlertsAndAlarms()
                }
            }
        }

        if (phase != lastAlarmPhase) {
            lastAlarmPhase = phase
            if (phase == 1) {
                _effects.trySend(DashboardEffect.WakeScreenForAlarm(isRinging = true))
                _effects.trySend(DashboardEffect.BringActivityToFront)
            }
        }

        val top = filtered.firstOrNull()
        if (top?.token != lastAlertToken) {
            lastAlertToken = top?.token
            if (top?.spec?.severity == "alarm" || top?.spec?.severity == "warning") {
                _effects.trySend(DashboardEffect.WakeScreenForAlarm(isRinging = top.spec.severity == "alarm"))
                if (top.spec.severity == "alarm") {
                    _effects.trySend(DashboardEffect.BringActivityToFront)
                }
            }
        }

        // Schedule a one-shot timer only if a `for_seconds` alert is currently pending.
        alertsJob?.cancel()
        val dueMs = nextAlertDueMs(specs, live, now)
        alertsJob = if (dueMs != null) {
            viewModelScope.launch {
                delay((dueMs - System.currentTimeMillis()).coerceAtLeast(50L))
                updateAlertsAndAlarms()
            }
        } else {
            null
        }
    }

    private fun startTyping() {
        val tv = TvFocus.activeProfile { client.live[it] }
        val adb = tv?.adbEntity
        if (tv == null || adb == null || client.live[adb]?.isUnavailable != false) {
            voice.showError("Can't type on the ${tv?.label ?: "TV"} right now")
            return
        }
        _uiState.update { it.copy(plexQuery = null) }
        voice.dictate(tv.label, uiState.value.config.features.voice.pipeline) { text ->
            viewModelScope.launch { typeOnTv(tv.label, adb, text) }
        }
    }

    private suspend fun typeOnTv(label: String, adb: String, text: String) {
        // Unique, so the last command's answer can't be taken for this one's.
        val token = "mic" + System.nanoTime().toString(36).removePrefix("-")
        val command = TvTyping.command(text, token)
        if (command == null) {
            voice.finishDictation("Nothing in that can be typed")
            return
        }
        val call = ServiceCall.of("androidtv", "adb_command", adb, "command" to command)
        val sent = client.callServiceAwait(call, TYPE_TIMEOUT_MS) == true
        val outcome = if (!sent) null else withTimeoutOrNull(TYPE_ANSWER_MS) {
            var got: TvTyping.Outcome? = null
            while (got == null) {
                got = TvTyping.outcome(client.live[adb]?.attrString("adb_response"), token)
                if (got == null) delay(100)
            }
            got
        }
        when (outcome) {
            TvTyping.Outcome.TYPED -> voice.finishDictation()
            TvTyping.Outcome.PLEX -> {
                voice.cancel()
                _uiState.update { it.copy(plexQuery = TvTyping.clean(text)) }
            }
            TvTyping.Outcome.NO_TEXT_BOX -> voice.finishDictation("Select a text box on the $label first")
            null -> voice.finishDictation("Couldn't type it on the $label")
        }
    }

    fun onIntent(intent: DashboardIntent) {
        when (intent) {
            is DashboardIntent.NavigateToPage -> {
                val pages = uiState.value.config.pages
                if (intent.pageIndex in pages.indices) {
                    _uiState.update {
                        it.copy(
                            currentPage = intent.pageIndex,
                            navTarget = intent.pageIndex,
                            navEpoch = it.navEpoch + 1,
                        )
                    }
                }
            }
            is DashboardIntent.NavigateToPageByName -> {
                val idx = uiState.value.config.pages.indexOfFirst { it.name.equals(intent.pageName, ignoreCase = true) }
                if (idx >= 0) {
                    onIntent(DashboardIntent.NavigateToPage(idx))
                }
            }
            is DashboardIntent.PageShown -> {
                if (intent.pageIndex in uiState.value.config.pages.indices) {
                    _uiState.update { if (it.currentPage == intent.pageIndex) it else it.copy(currentPage = intent.pageIndex) }
                }
            }
            DashboardIntent.NavTargetHandled -> {
                _uiState.update { it.copy(navTarget = null) }
            }
            is DashboardIntent.ReloadConfig -> {
                viewModelScope.launch {
                    configRepo.loadConfig(intent.force)
                }
            }
            DashboardIntent.ToggleVoice -> {
                val phase = voice.state.value.phase
                if (phase == VoicePhase.LISTENING) {
                    voice.stopListening()
                } else if (phase != VoicePhase.IDLE && phase != VoicePhase.DONE && phase != VoicePhase.ERROR) {
                    voice.cancel()
                } else {
                    voice.start(uiState.value.config.features.voice.pipeline)
                }
            }
            DashboardIntent.StartTyping -> startTyping()
            DashboardIntent.EndTyping -> voice.release()
            DashboardIntent.ClosePlexSearch -> _uiState.update { it.copy(plexQuery = null) }
            DashboardIntent.CancelVoice -> {
                voice.cancel()
            }
            DashboardIntent.StopVoiceListening -> {
                voice.stopListening()
            }
            DashboardIntent.SnoozeAlarm -> {
                uiState.value.config.features.alarm.snooze?.let {
                    client.callService(ServiceCall.fromConfig(it.service, it.entityId))
                }
            }
            DashboardIntent.DismissAlarm -> {
                uiState.value.config.features.alarm.stop?.let {
                    client.callService(ServiceCall.fromConfig(it.service, it.entityId))
                }
            }
            DashboardIntent.HideAlarm -> {
                _uiState.update { it.copy(isAlarmHidden = true) }
            }
            is DashboardIntent.TriggerAlertAction -> {
                client.callService(ServiceCall.fromConfig(intent.action.service, intent.action.entityId, intent.action.data))
            }
            is DashboardIntent.LetIn -> {
                if (uiState.value.letIn == LetInPhase.SENDING || uiState.value.letIn == LetInPhase.DONE) return
                // The popup stays up saying "Letting in…" until HA answers, so
                // a slow or failed call isn't a popup that vanished anyway.
                _uiState.update { it.copy(letIn = LetInPhase.SENDING) }
                viewModelScope.launch {
                    val call = ServiceCall.fromConfig(intent.action.service, intent.action.entityId, intent.action.data)
                    val ok = client.callServiceAwait(call) == true
                    _uiState.update { it.copy(letIn = if (ok) LetInPhase.DONE else LetInPhase.FAILED) }
                    if (ok) {
                        delay(LET_IN_SHOW_MS)
                        _uiState.update { it.copy(hiddenDoorbellToken = it.doorbell?.token, doorbell = null, letIn = null) }
                    }
                }
            }
            DashboardIntent.HideDoorbell -> {
                _uiState.update { it.copy(hiddenDoorbellToken = it.doorbell?.token, doorbell = null, letIn = null) }
            }
            is DashboardIntent.DismissAlert -> {
                _uiState.update { it.copy(hiddenAlertTokens = it.hiddenAlertTokens + intent.token) }
                updateAlertsAndAlarms()
            }
            DashboardIntent.ClearToast -> {
                toastJob?.cancel()
                _uiState.update { it.copy(toastMessage = null) }
            }
            DashboardIntent.Foreground -> {
                viewModelScope.launch {
                    configRepo.loadConfig(force = false)
                }
                startWatchers()
                if (client.connection.value == ConnectionState.DISCONNECTED || client.connection.value == ConnectionState.ERROR) {
                    client.connect()
                }
            }
            DashboardIntent.Background -> {
                // Background operations if any
            }
            DashboardIntent.RetryConnection -> {
                client.connect()
            }
            is DashboardIntent.SetWakeWordWanted -> wakeWordWanted.value = intent.wanted
        }
    }
}

enum class LetInPhase { SENDING, DONE, FAILED }

/** After a failed wake word run, wait this long before arming again. */
private const val WAKE_WORD_BACKOFF_MS = 15_000L

/** HA allows an adb command about 9 s, and a long title is a lot of taps. */
private const val TYPE_TIMEOUT_MS = 12_000L
/** HA answers the call before the entity update carrying the TV's reply arrives. */
private const val TYPE_ANSWER_MS = 3_000L
private const val SLOW_REPLY_MS = 3_000L
/** How long "Door opening" stays up before the doorbell popup closes. */
private const val LET_IN_SHOW_MS = 2_500L
private const val SENDING_GIVE_UP_MS = 7_000L
/** Wanted but not possible (no mic permission, offline): look again this often. */
private const val WAKE_WORD_RECHECK_MS = 60_000L
