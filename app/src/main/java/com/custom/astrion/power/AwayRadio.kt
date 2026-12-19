package com.custom.astrion.power

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.wifi.WifiManager
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import java.io.File
import kotlin.concurrent.thread

/** The hardware side of away sleep: Wi-Fi, a wake-up alarm and a short CPU hold. */
interface AwayRadio {
    /** Turning it off holds the CPU until it is off. */
    fun setWifi(on: Boolean)
    /** Wakes the CPU after [delayMs], asleep or not, and calls [onWake]. Replaces any earlier one. */
    fun scheduleWake(delayMs: Long, onWake: () -> Unit)
    fun cancelWake()
    /** Keeps the CPU up for at most [ms], so a step with a wait in it isn't cut off by suspend. */
    fun holdCpu(ms: Long)
    fun releaseCpu()
}

object NoOpAwayRadio : AwayRadio {
    override fun setWifi(on: Boolean) = Unit
    override fun scheduleWake(delayMs: Long, onWake: () -> Unit) = Unit
    override fun cancelWake() = Unit
    override fun holdCpu(ms: Long) = Unit
    override fun releaseCpu() = Unit
}

/**
 * Coroutine delays stop while the CPU sleeps, so away sleep starts and checks in on a real
 * alarm. device/wifips.sh does the switching, and turns Wi-Fi back on if the
 * screen is lit, the remote is charging or it has just booted.
 */
class AndroidAwayRadio(private val context: Context) : AwayRadio {
    private val alarms = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
    private val cpu = (context.getSystemService(Context.POWER_SERVICE) as? PowerManager)
        ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "astrion:away")
        ?.apply { setReferenceCounted(false) }

    @Volatile private var callback: (() -> Unit)? = null
    private var registered = false
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            // The alarm's own wake lock ends with onReceive.
            holdCpu(WAKE_HOLD_MS)
            callback?.invoke() ?: releaseCpu()
        }
    }

    private val pending: PendingIntent
        get() = PendingIntent.getBroadcast(
            context, 0, Intent(ACTION).setPackage(context.packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    /**
     * Asks device/wifips.sh, which runs as root, through a file: on this
     * Android 8.1 an app that calls setWifiEnabled gets a "wants to turn off
     * Wi-Fi" box on screen instead. Without the script nothing happens and
     * Wi-Fi simply stays on.
     */
    override fun setWifi(on: Boolean) {
        runCatching { File(context.filesDir, REQUEST_FILE).writeText(if (on) "on" else "off") }
            .onFailure { Log.w(TAG, "Couldn't ask for Wi-Fi ${if (on) "on" else "off"}", it) }
        waiter?.interrupt()
        waiter = null
        if (on) return
        // The script looks every 20 s of CPU time, so stay up until it has acted.
        holdCpu(OFF_HOLD_MS)
        waiter = thread(name = "away-wifi", isDaemon = true) {
            runCatching {
                val end = SystemClock.elapsedRealtime() + OFF_HOLD_MS
                while (wifiOn() && SystemClock.elapsedRealtime() < end) Thread.sleep(500)
                Log.i(TAG, "Wi-Fi off: ${!wifiOn()}")
                releaseCpu()
            }
        }
    }

    private var waiter: Thread? = null

    private fun wifiOn(): Boolean =
        (context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager)?.isWifiEnabled == true

    @Synchronized
    override fun scheduleWake(delayMs: Long, onWake: () -> Unit) {
        callback = onWake
        if (!registered) {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            context.registerReceiver(receiver, IntentFilter(ACTION))
            registered = true
        }
        runCatching {
            alarms?.setExactAndAllowWhileIdle(
                AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + delayMs, pending,
            )
        }.onFailure { Log.w(TAG, "Couldn't set the wake-up alarm", it) }
    }

    override fun cancelWake() {
        callback = null
        runCatching { alarms?.cancel(pending) }
    }

    override fun holdCpu(ms: Long) { runCatching { cpu?.acquire(ms) } }

    override fun releaseCpu() { runCatching { if (cpu?.isHeld == true) cpu.release() } }

    private companion object {
        const val TAG = "AwayRadio"
        const val ACTION = "com.custom.astrion.AWAY_WAKE"
        /** In the app's files/, read by device/wifips.sh. */
        const val REQUEST_FILE = "wifi_request"
        const val OFF_HOLD_MS = 45_000L
        const val WAKE_HOLD_MS = 90_000L
    }
}
