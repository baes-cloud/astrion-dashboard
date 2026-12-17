package com.custom.astrion.power

/**
 * Decides when a silent beacon needs [BleBeaconController.recover].
 *
 * The MT6580 advertiser can wedge without telling the app (2026-12-17: the
 * v1.7.4 steady session on 227 went unheard for 26 minutes until Bluetooth was
 * switched off and on). The app can't hear itself, but Home Assistant can:
 * Bermuda's area sensor for this remote goes `unknown` (or `not_home`) when no
 * proxy hears it. That state has to hold for [healAfterMs] while the app is
 * connected and the screen is on, and heals are at least [minIntervalMs] apart.
 * Pure, so it's tested without Bluetooth.
 */
class BeaconWatchdog(
    private val healAfterMs: Long,
    private val minIntervalMs: Long,
) {
    private var lostSinceMs: Long? = null
    private var lastHealMs: Long? = null

    /**
     * One check. [eligible]: configured, HA connected, screen on.
     * [watchState]: the watched entity's state, null if HA hasn't sent it.
     * Returns true when the caller should recover the beacon now.
     */
    fun check(nowMs: Long, eligible: Boolean, watchState: String?): Boolean {
        val lost = eligible && watchState != null && watchState.lowercase() in LOST_STATES
        if (!lost) {
            lostSinceMs = null
            return false
        }
        val since = lostSinceMs ?: nowMs.also { lostSinceMs = it }
        if (nowMs - since < healAfterMs) return false
        val last = lastHealMs
        if (last != null && nowMs - last < minIntervalMs) return false
        lastHealMs = nowMs
        // Give the restarted beacon a full window before judging it again.
        lostSinceMs = nowMs
        return true
    }

    companion object {
        /** `unavailable` is left out on purpose: that's HA or Bermuda being down, not us. */
        val LOST_STATES = setOf("unknown", "not_home")
    }
}
