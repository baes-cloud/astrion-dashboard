package com.custom.astrion.power

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.TriggerEvent
import android.hardware.TriggerEventListener
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Decides whether accelerometer samples mean the remote moved. One odd reading
 * is not enough: the HA100's sensor emits junk (e.g. 0, 0, 1.8 lying still),
 * often as it powers up. So a resting level needs two samples that agree, and
 * movement needs two in a row away from it.
 */
class MotionFilter {
    private var previous = 0f
    private var baseline = 0f
    private var moved = 0

    fun reset() {
        previous = 0f
        baseline = 0f
        moved = 0
    }

    fun accept(x: Float, y: Float, z: Float): Boolean {
        // Real gravity never leaves both side axes at exactly zero: a junk frame.
        if (x == 0f && y == 0f) return false
        val mag = MotionWake.calculateMagnitude(x, y, z)
        if (baseline == 0f) {
            if (previous != 0f && !MotionWake.isMotionDetected(mag, previous)) baseline = mag
            previous = mag
            return false
        }
        if (!MotionWake.isMotionDetected(mag, baseline)) {
            baseline = mag
            moved = 0
            return false
        }
        return ++moved >= 2
    }
}

/**
 * Interface contract for motion-wake control as specified in PROJECT.md.
 */
interface MotionWakeController {
    fun start(onWake: () -> Unit)
    fun setTimeoutMinutes(minutes: Int) {}
    fun stop()
    fun isHardwareInterruptSupported(): Boolean
}

/**
 * Motion-wake: wakes the screen when the remote is lifted/moved.
 *
 * Modernized to eliminate the continuous accelerometer polling loop:
 * - Supports hardware interrupt trigger (`Sensor.TYPE_SIGNIFICANT_MOTION` with `TriggerEventListener`)
 *   when available on hardware, which wakes the CPU only on actual motion without keeping Cortex-A7 cores awake.
 * - For standard accelerometer fallback, provides duty-cycled listening and sleep windows so the
 *   MT6580 Cortex-A7 cores can enter deep sleep when screen is off and undocked.
 * - Replaces legacy Handler/Runnable timeouts with Kotlin Coroutines structured concurrency.
 */
class MotionWake(
    context: Context? = null,
    @Suppress("UNUSED_PARAMETER") handler: Any? = null,
    private var onMotion: () -> Unit = {},
    private val scope: CoroutineScope = CoroutineScope(Dispatchers.Default + SupervisorJob()),
    private val listenWindowMs: Long = DEFAULT_LISTEN_WINDOW_MS,
    private val sleepWindowMs: Long = DEFAULT_SLEEP_WINDOW_MS,
    sensorManagerOverride: SensorManager? = null,
) : MotionWakeController {

    private val sensorManager: SensorManager? =
        sensorManagerOverride ?: (context?.getSystemService(Context.SENSOR_SERVICE) as? SensorManager)

    // Hardware interrupt: significant motion detector (one-shot trigger)
    private val sigMotion: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_SIGNIFICANT_MOTION)

    // Fallback: wake-up accelerometer or standard accelerometer
    private val accelSensor: Sensor? = sensorManager?.getSensorList(Sensor.TYPE_ACCELEROMETER)
        ?.firstOrNull { it.isWakeUpSensor }
        ?: sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

    private var activeJob: Job? = null
    private var hwTriggerActive = false
    private val filter = MotionFilter()
    @Volatile private var timeoutMinutes: Int = 5

    private val triggerListener = object : TriggerEventListener() {
        override fun onTrigger(event: TriggerEvent?) {
            hwTriggerActive = false
            onMotion()
        }
    }

    private val accelListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            val (x, y, z) = event.values
            if (filter.accept(x, y, z)) onMotion()
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }

    override fun isHardwareInterruptSupported(): Boolean = sigMotion != null

    override fun setTimeoutMinutes(minutes: Int) {
        timeoutMinutes = minutes
    }

    override fun start(onWake: () -> Unit) {
        start(minutes = timeoutMinutes, onWake = onWake)
    }

    /**
     * Listen for [minutes] (0 = never/disabled, -1 = until [stop]).
     *
     * Uses TYPE_SIGNIFICANT_MOTION hardware interrupt trigger when available.
     * Otherwise falls back to duty-cycled accelerometer polling windows that allow
     * the SoC to enter deep sleep between sample windows.
     */
    fun start(minutes: Int = 5, onWake: (() -> Unit)? = null) {
        stop()
        if (onWake != null) this.onMotion = onWake
        if (minutes == 0) return

        val sm = sensorManager ?: return

        if (sigMotion != null) {
            // Hardware interrupt trigger
            val registered = sm.requestTriggerSensor(triggerListener, sigMotion)
            hwTriggerActive = registered
            if (minutes > 0) {
                activeJob = scope.launch {
                    delay(minutes * 60_000L)
                    stop()
                }
            }
        } else {
            val accel = accelSensor ?: return
            // Fallback: duty-cycled listening and sleep windows
            activeJob = scope.launch {
                val durationMs = if (minutes > 0) minutes * 60_000L else Long.MAX_VALUE
                val deadline = if (durationMs == Long.MAX_VALUE) Long.MAX_VALUE else SystemClock.elapsedRealtime() + durationMs

                while (isActive && SystemClock.elapsedRealtime() < deadline) {
                    filter.reset()
                    sm.registerListener(accelListener, accel, SensorManager.SENSOR_DELAY_NORMAL)
                    delay(listenWindowMs)
                    sm.unregisterListener(accelListener)

                    val remaining = deadline - SystemClock.elapsedRealtime()
                    if (remaining <= 0) break
                    delay(minOf(sleepWindowMs, remaining))
                }
                stop()
            }
        }
    }

    override fun stop() {
        activeJob?.cancel()
        activeJob = null
        if (hwTriggerActive) {
            sigMotion?.let { sensorManager?.cancelTriggerSensor(triggerListener, it) }
            hwTriggerActive = false
        }
        sensorManager?.unregisterListener(accelListener)
        filter.reset()
    }

    companion object {
        /** Accel magnitude delta (m/s²) that counts as "moved". */
        const val MOTION_THRESHOLD = 0.9f
        // 1 s listening in every 5. The accelerometer isn't a wake-up sensor
        // on the HA100 (docs/POWER.md), so a longer window can't catch more
        // pick-ups while the SoC sleeps; it only costs more while awake.
        const val DEFAULT_LISTEN_WINDOW_MS = 1_000L
        const val DEFAULT_SLEEP_WINDOW_MS = 4_000L

        fun calculateMagnitude(x: Float, y: Float, z: Float): Float =
            sqrt(x * x + y * y + z * z)

        fun isMotionDetected(currentMag: Float, lastMag: Float): Boolean =
            lastMag != 0f && abs(currentMag - lastMag) >= MOTION_THRESHOLD
    }
}
