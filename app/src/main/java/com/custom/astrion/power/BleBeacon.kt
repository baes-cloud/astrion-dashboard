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
import kotlinx.coroutines.SupervisorJob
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
 * MT6580 note (`QuirkAdvertiserZeroHandle`): the MediaTek BT 4.0 controller
 * has a single VSC advertising handle and silently wedges if `stopAdvertising`
 * + `startAdvertising` are called repeatedly (e.g. switching between BURST and
 * LOW_POWER or pausing on screen-off). Keeping ONE steady non-connectable
 * `ADVERTISE_MODE_BALANCED` (~4 Hz) + `ADVERTISE_TX_POWER_HIGH` session avoids
 * the HCI wedge completely, gives fast ~2-3s room changeover even before a
 * button is pressed, and draws negligible battery (~1-2 mA).
 */
@SuppressLint("MissingPermission")
class BleBeacon(
    private val context: Context,
    @Suppress("UNUSED_PARAMETER")
    private val scope: CoroutineScope = CoroutineScope(Dispatchers.Default + SupervisorJob()),
) : BleBeaconController {

    private val lock = Any()
    private var options = BleBeaconOptions(emptyMap())
    private var activeCallback: AdvertiseCallback? = null
    private var activePayloadKey: String? = null
    private var receiverRegistered = false

    private val btReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            if (intent.action != BluetoothAdapter.ACTION_STATE_CHANGED) return
            val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
            synchronized(lock) {
                if (state == BluetoothAdapter.STATE_ON) {
                    activeCallback = null
                    activePayloadKey = null
                    ensureAdvertisingLocked()
                } else if (state == BluetoothAdapter.STATE_OFF || state == BluetoothAdapter.STATE_TURNING_OFF) {
                    activeCallback = null
                    activePayloadKey = null
                }
            }
        }
    }

    override fun configure(options: BleBeaconOptions) {
        synchronized(lock) {
            val prev = this.options
            this.options = options
            if (!options.isConfigured) {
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
            ensureAdvertisingLocked()
        }
    }

    override fun setAwake(awake: Boolean, docked: Boolean) {
        // Ensure advertising is running if BT recovered while asleep; never
        // stop/restart an already-active session (avoids MT6580 handle-0 wedge).
        synchronized(lock) {
            if (options.isConfigured && activeCallback == null) {
                ensureAdvertisingLocked()
            }
        }
    }

    override fun burst() {
        synchronized(lock) {
            if (options.isConfigured && activeCallback == null) {
                ensureAdvertisingLocked()
            }
        }
    }

    override fun stop() {
        synchronized(lock) {
            stopAdvertisingLocked()
            unregisterReceiverLocked()
        }
    }

    private fun adapter(): BluetoothAdapter? = runCatching {
        val mgr = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        mgr?.adapter ?: @Suppress("DEPRECATION") BluetoothAdapter.getDefaultAdapter()
    }.getOrNull()

    private fun ensureAdvertisingLocked() {
        if (!options.isConfigured) {
            stopAdvertisingLocked()
            return
        }
        val payloadKey = "${options.uuid}:${options.major}:${options.minor}:${options.txPowerAt1m}"
        if (activePayloadKey == payloadKey && activeCallback != null) {
            return
        }
        val bt = adapter() ?: return
        if (!bt.isEnabled) {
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
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_BALANCED)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
            .setConnectable(false)
            .setTimeout(0)
            .build()

        val data = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .setIncludeTxPowerLevel(false)
            .addManufacturerData(APPLE_COMPANY_ID, payload)
            .build()

        val cb = object : AdvertiseCallback() {
            override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {
                Log.i(TAG, "BLE iBeacon active (BALANCED/HIGH, major=${options.major}, minor=${options.minor})")
            }

            override fun onStartFailure(errorCode: Int) {
                Log.w(TAG, "BLE iBeacon start failed (code=$errorCode)")
                synchronized(lock) {
                    if (activeCallback === this) {
                        activeCallback = null
                        activePayloadKey = null
                    }
                }
            }
        }

        runCatching {
            advertiser.startAdvertising(settings, data, cb)
            activeCallback = cb
            activePayloadKey = payloadKey
        }.onFailure { Log.w(TAG, "startAdvertising threw", it) }
    }

    private fun stopAdvertisingLocked() {
        val cb = activeCallback
        activeCallback = null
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
