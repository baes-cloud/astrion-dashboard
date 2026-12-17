package com.custom.astrion.power

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.util.Log
import com.custom.astrion.config.BleBeaconOptions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.nio.ByteBuffer
import java.util.UUID

/**
 * BLE iBeacon transmitter contract so [PowerViewModel] can drive advertising
 * without requiring Bluetooth hardware in unit tests.
 */
interface BleBeaconController {
    fun configure(options: BleBeaconOptions)
    fun setAwake(awake: Boolean, docked: Boolean)
    fun burst()
    fun stop()
}

object NoOpBleBeacon : BleBeaconController {
    override fun configure(options: BleBeaconOptions) = Unit
    override fun setAwake(awake: Boolean, docked: Boolean) = Unit
    override fun burst() = Unit
    override fun stop() = Unit
}

/**
 * Broadcasts a standard Apple iBeacon (0x004C) frame over Android's
 * [BluetoothLeAdvertiser] so Home Assistant's Bermuda BLE proxies can track
 * which room this remote is in.
 *
 * Power discipline for an undocked MT6580 remote:
 * - On wake / motion / user activity: advertises at LOW_LATENCY (~10 Hz) for
 *   [BleBeaconOptions.burstSeconds] so Bermuda locks onto a room change fast.
 * - While screen is on or docked: drops to LOW_POWER (~1 Hz).
 * - While screen is off and undocked: pauses advertising after
 *   [BleBeaconOptions.sleepGraceSeconds] (Bermuda holds last area; next wake
 *   immediately restarts a burst).
 */
@SuppressLint("MissingPermission")
class BleBeacon(
    private val context: Context,
    private val scope: CoroutineScope = CoroutineScope(Dispatchers.Default + SupervisorJob()),
) : BleBeaconController {

    private enum class AdvMode { OFF, LOW_POWER, BURST }

    private val lock = Any()
    private var options = BleBeaconOptions(emptyMap())
    private var awake = true
    private var docked = false
    private var desiredMode = AdvMode.OFF
    private var activeMode = AdvMode.OFF
    private var activeCallback: AdvertiseCallback? = null
    private var activePayloadKey: String? = null
    private var burstJob: Job? = null
    private var sleepJob: Job? = null
    private var receiverRegistered = false

    private val btReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            if (intent.action != BluetoothAdapter.ACTION_STATE_CHANGED) return
            val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
            synchronized(lock) {
                if (state == BluetoothAdapter.STATE_ON) {
                    activeMode = AdvMode.OFF
                    activeCallback = null
                    applyLocked()
                } else if (state == BluetoothAdapter.STATE_OFF || state == BluetoothAdapter.STATE_TURNING_OFF) {
                    activeMode = AdvMode.OFF
                    activeCallback = null
                }
            }
        }
    }

    override fun configure(options: BleBeaconOptions) {
        synchronized(lock) {
            val prev = this.options
            this.options = options
            if (!options.isConfigured) {
                cancelTimersLocked()
                desiredMode = AdvMode.OFF
                stopAdvertisingLocked()
                unregisterReceiverLocked()
                return
            }
            registerReceiverLocked()
            val payloadChanged = prev.uuid != options.uuid ||
                prev.major != options.major ||
                prev.minor != options.minor ||
                prev.txPowerAt1m != options.txPowerAt1m
            if (payloadChanged) {
                stopAdvertisingLocked()
            }
            if (awake || docked) {
                startBurstLocked()
            } else {
                scheduleSleepPauseLocked()
            }
        }
    }

    override fun setAwake(awake: Boolean, docked: Boolean) {
        synchronized(lock) {
            val woke = (!this.awake && awake) || (this.docked && !docked)
            this.awake = awake
            this.docked = docked
            if (!options.isConfigured) return

            if (woke) {
                sleepJob?.cancel()
                sleepJob = null
                startBurstLocked()
            } else if (awake || docked) {
                sleepJob?.cancel()
                sleepJob = null
                if (desiredMode == AdvMode.OFF) {
                    desiredMode = AdvMode.LOW_POWER
                    applyLocked()
                }
            } else {
                // Screen off + undocked: keep low-power briefly so Bermuda sees
                // where the remote was put down, then pause to save battery.
                scheduleSleepPauseLocked()
            }
        }
    }

    override fun burst() {
        synchronized(lock) {
            if (!options.isConfigured) return
            sleepJob?.cancel()
            sleepJob = null
            startBurstLocked()
        }
    }

    override fun stop() {
        synchronized(lock) {
            cancelTimersLocked()
            desiredMode = AdvMode.OFF
            stopAdvertisingLocked()
            unregisterReceiverLocked()
        }
    }

    private fun startBurstLocked() {
        desiredMode = AdvMode.BURST
        applyLocked()
        burstJob?.cancel()
        val burstMs = options.burstSeconds * 1000L
        burstJob = scope.launch {
            delay(burstMs)
            synchronized(lock) {
                if (!options.isConfigured) return@synchronized
                if (awake || docked) {
                    desiredMode = AdvMode.LOW_POWER
                    applyLocked()
                } else {
                    scheduleSleepPauseLocked()
                }
            }
        }
    }

    private fun scheduleSleepPauseLocked() {
        burstJob?.cancel()
        burstJob = null
        val graceMs = options.sleepGraceSeconds * 1000L
        if (graceMs <= 0L) {
            desiredMode = AdvMode.OFF
            applyLocked()
            return
        }
        desiredMode = AdvMode.LOW_POWER
        applyLocked()
        sleepJob?.cancel()
        sleepJob = scope.launch {
            delay(graceMs)
            synchronized(lock) {
                if (!awake && !docked) {
                    desiredMode = AdvMode.OFF
                    applyLocked()
                }
            }
        }
    }

    private fun cancelTimersLocked() {
        burstJob?.cancel()
        burstJob = null
        sleepJob?.cancel()
        sleepJob = null
    }

    private fun adapter(): BluetoothAdapter? = runCatching {
        val mgr = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        mgr?.adapter ?: @Suppress("DEPRECATION") BluetoothAdapter.getDefaultAdapter()
    }.getOrNull()

    private fun applyLocked() {
        if (!options.isConfigured || desiredMode == AdvMode.OFF) {
            stopAdvertisingLocked()
            return
        }
        val payloadKey = "${options.uuid}:${options.major}:${options.minor}:${options.txPowerAt1m}"
        if (activeMode == desiredMode && activePayloadKey == payloadKey && activeCallback != null) {
            return
        }
        val bt = adapter() ?: return
        if (!bt.isEnabled) {
            // Enable BT asynchronously; btReceiver will call applyLocked() once STATE_ON arrives.
            runCatching {
                @Suppress("DEPRECATION")
                bt.enable()
            }.onFailure { Log.w(TAG, "Failed to enable Bluetooth", it) }
            return
        }
        val advertiser: BluetoothLeAdvertiser = runCatching { bt.bluetoothLeAdvertiser }.getOrNull() ?: run {
            Log.w(TAG, "BluetoothLeAdvertiser unavailable on this device")
            return
        }
        val payload = runCatching {
            buildIBeaconPayload(options.uuid!!, options.major, options.minor, options.txPowerAt1m)
        }.onFailure { Log.w(TAG, "Invalid BLE beacon UUID: ${options.uuid}", it) }.getOrNull() ?: return

        stopAdvertisingLocked()

        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(
                if (desiredMode == AdvMode.BURST) AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY
                else AdvertiseSettings.ADVERTISE_MODE_LOW_POWER
            )
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM)
            .setConnectable(false)
            .setTimeout(0)
            .build()

        val data = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .setIncludeTxPowerLevel(false)
            .addManufacturerData(APPLE_COMPANY_ID, payload)
            .build()

        val modeForCb = desiredMode
        val cb = object : AdvertiseCallback() {
            override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {
                Log.i(TAG, "BLE iBeacon active ($modeForCb, major=${options.major}, minor=${options.minor})")
            }

            override fun onStartFailure(errorCode: Int) {
                Log.w(TAG, "BLE iBeacon start failed (code=$errorCode)")
                synchronized(lock) {
                    if (activeCallback === this) {
                        activeCallback = null
                        activeMode = AdvMode.OFF
                    }
                }
            }
        }

        runCatching {
            advertiser.startAdvertising(settings, data, cb)
            activeCallback = cb
            activeMode = modeForCb
            activePayloadKey = payloadKey
        }.onFailure { Log.w(TAG, "startAdvertising threw", it) }
    }

    private fun stopAdvertisingLocked() {
        val cb = activeCallback
        activeCallback = null
        activeMode = AdvMode.OFF
        activePayloadKey = null
        if (cb != null) {
            runCatching { adapter()?.bluetoothLeAdvertiser?.stopAdvertising(cb) }
        }
    }

    private fun registerReceiverLocked() {
        if (receiverRegistered) return
        runCatching {
            context.registerReceiver(btReceiver, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED))
            receiverRegistered = true
        }
    }

    private fun unregisterReceiverLocked() {
        if (!receiverRegistered) return
        receiverRegistered = false
        runCatching { context.unregisterReceiver(btReceiver) }
    }

    companion object {
        private const val TAG = "BleBeacon"
        const val APPLE_COMPANY_ID = 0x004C

        /**
         * Standard 23-byte Apple iBeacon manufacturer payload:
         * `[0x02, 0x15, UUID(16 bytes), major(2 bytes BE), minor(2 bytes BE), txPower(1 byte)]`.
         */
        fun buildIBeaconPayload(uuidStr: String, major: Int, minor: Int, txPowerAt1m: Int): ByteArray {
            val uuid = UUID.fromString(uuidStr.trim())
            return ByteBuffer.allocate(23).apply {
                put(0x02.toByte())
                put(0x15.toByte())
                putLong(uuid.mostSignificantBits)
                putLong(uuid.leastSignificantBits)
                putShort((major and 0xFFFF).toShort())
                putShort((minor and 0xFFFF).toShort())
                put(txPowerAt1m.coerceIn(-128, 127).toByte())
            }.array()
        }
    }
}
