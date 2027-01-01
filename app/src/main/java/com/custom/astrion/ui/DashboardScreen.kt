package com.custom.astrion.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import com.custom.astrion.cards.CardContext
import com.custom.astrion.cards.impl.PlexSearchDialog
import com.custom.astrion.cards.impl.plexBrowseConfig
import com.custom.astrion.guide.GuideCatalog
import com.custom.astrion.guide.GuideOverlay
import com.custom.astrion.ha.ConnectionState
import com.custom.astrion.ir.IrModeOverlay
import com.custom.astrion.ui.ambient.AmbientScreen
import com.custom.astrion.viewmodel.*
import com.custom.astrion.voice.VoiceOverlay
import com.custom.astrion.voice.VoicePhase

@Composable
fun DashboardScreen(
    dashboardVm: DashboardViewModel,
    powerVm: PowerViewModel,
    inputVm: InputViewModel,
    sheetHost: SheetHost = remember { SheetHost() },
    onRequestMicPermission: () -> Unit = {},
) {
    val dashboardState by dashboardVm.uiState.collectAsState()
    val powerState by powerVm.uiState.collectAsState()
    val inputState by inputVm.uiState.collectAsState()

    LaunchedEffect(powerState.isScreensaverOn) {
        if (powerState.isScreensaverOn && !inputState.isIrMode) {
            sheetHost.dismissAll()
        }
        // The guide is for someone at the remote; idle long enough for the
        // screensaver and they've wandered off.
        if (powerState.isScreensaverOn && inputState.isGuideOpen) inputVm.onIntent(InputIntent.CloseGuide)
    }

    CompositionLocalProvider(
        LocalSheetHost provides sheetHost,
        LocalOpenIrMode provides { inputVm.onIntent(InputIntent.ToggleIrMode) },
        LocalBatteryState provides BatteryReadout(
            pct = powerState.batteryPct,
            charging = powerState.isCharging || powerState.isDocked,
        ),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Box(modifier = Modifier.fillMaxSize().unplacedWhen(powerState.isScreensaverOn)) {
                CompositionLocalProvider(
                    LocalDashboardShowing provides (powerState.isScreenOn && !powerState.isScreensaverOn)
                ) {
                    MinuteClock {
                        Dashboard(
                            client = dashboardVm.client,
                            connectionState = rememberUpdatedState(dashboardState.connectionState),
                            config = dashboardState.config,
                            configNotice = dashboardState.configNotice,
                            navTarget = dashboardState.navTarget,
                            onNavHandled = { dashboardVm.onIntent(DashboardIntent.NavTargetHandled) },
                            onPageShown = { dashboardVm.onIntent(DashboardIntent.PageShown(it)) },
                            onOpenGuide = { inputVm.onIntent(InputIntent.OpenGuide) },
                        )
                        dashboardState.plexQuery?.let { query ->
                            val card = remember(dashboardState.config) { plexBrowseConfig(dashboardState.config.pages) }
                            val connection = rememberUpdatedState(dashboardState.connectionState)
                            val ctx = remember { CardContext(dashboardVm.client, connection) }
                            if (card != null) {
                                PlexSearchDialog(card, ctx, query) { dashboardVm.onIntent(DashboardIntent.ClosePlexSearch) }
                            }
                        }
                        sheetHost.Host()
                    }
                }
            }

            if (powerState.isScreensaverOn) {
                val features = dashboardState.config.features
                val connected = dashboardState.connectionState == ConnectionState.CONNECTED
                val charging = powerState.isCharging || powerState.isDocked
                if (features.ambient.enabled) {
                    AmbientScreen(
                        cfg = features.ambient,
                        screensaverOptions = features.screensaver.raw,
                        entities = { dashboardVm.client.snapshot() },
                        client = dashboardVm.client,
                        connected = connected,
                        batteryPct = powerState.batteryPct,
                        charging = charging,
                        is24 = (features.screensaver.raw["time_format"] as? Number)?.toInt() == 24,
                    )
                } else {
                    Screensaver(
                        options = features.screensaver.raw,
                        entities = { dashboardVm.client.snapshot() },
                        client = dashboardVm.client,
                        connected = connected,
                        batteryPct = powerState.batteryPct,
                        charging = charging,
                        dockFault = powerState.isDockFault || powerState.isDockDraining,
                    )
                }
            }

            if (inputState.isIrMode) {
                IrModeOverlay(
                    options = dashboardState.config.features.ir.raw,
                    client = dashboardVm.client,
                    blaster = inputVm.irBlaster,
                    lastKeyLabel = inputState.irLastKey,
                    onClose = { inputVm.onIntent(InputIntent.CloseIrMode) },
                )
            }

            if (inputState.isGuideOpen) {
                val config = dashboardState.config
                val catalog = remember(config) {
                    GuideCatalog.from(config) { id -> dashboardVm.client.live[id]?.friendlyName }
                }
                GuideOverlay(
                    catalog = catalog,
                    pageNames = config.pages.map { it.name },
                    press = inputState.guidePress,
                    onClose = { inputVm.onIntent(InputIntent.CloseGuide) },
                )
            }

            val doorbell = dashboardState.doorbell
            if (doorbell != null) {
                DoorbellOverlay(
                    ring = doorbell,
                    client = dashboardVm.client,
                    camera = doorbell.spec.camera?.let { dashboardVm.client.live[it] },
                    onLetIn = { dashboardVm.onIntent(DashboardIntent.LetIn(it)) },
                    onHide = { dashboardVm.onIntent(DashboardIntent.HideDoorbell) },
                    letIn = dashboardState.letIn,
                )
            } else if (dashboardState.activeAlerts.isNotEmpty() && (dashboardState.activeAlarm == null || dashboardState.isAlarmHidden)) {
                val top = dashboardState.activeAlerts.first()
                AlertOverlay(
                    alert = top,
                    moreCount = dashboardState.activeAlerts.size - 1,
                    nowMs = System.currentTimeMillis(),
                    onAction = { dashboardVm.onIntent(DashboardIntent.TriggerAlertAction(it)) },
                    onHide = { dashboardVm.onIntent(DashboardIntent.DismissAlert(top.token)) },
                )
            }

            val ringing = dashboardState.activeAlarm
            if (ringing != null && !dashboardState.isAlarmHidden) {
                AlarmOverlay(
                    state = ringing,
                    onSnooze = { dashboardVm.onIntent(DashboardIntent.SnoozeAlarm) },
                    onDismiss = { dashboardVm.onIntent(DashboardIntent.DismissAlarm) },
                    onHide = { dashboardVm.onIntent(DashboardIntent.HideAlarm) },
                )
            }

            VolumePopup(
                client = dashboardVm.client,
                targetEntityId = inputState.lastVolumeEntityId,
                externalTriggerEpoch = inputState.volumeTriggerEpoch,
                suppressPassive = powerState.isScreensaverOn,
            )

            ActionToast(dashboardState.toastMessage, onGone = { dashboardVm.onIntent(DashboardIntent.ClearToast) })

            VoiceOverlay(
                state = dashboardState.voiceState,
                imageDir = dashboardState.config.features.voice.imageDir,
                onDismiss = {
                    if (dashboardState.voiceState.phase == VoicePhase.LISTENING) {
                        dashboardVm.onIntent(DashboardIntent.StopVoiceListening)
                    } else {
                        dashboardVm.onIntent(DashboardIntent.CancelVoice)
                    }
                },
            )
        }
    }
}
