/*
 * Failure log throttle for hot event paths.
 *
 * A persistently broken sandbox subscriber would otherwise log every
 * tick/frame; this rate-limits each named failure to one line per interval.
 */
package net.ccbluex.liquidbounce.frankenstein.bridge

internal object FailureLogThrottle {

    private const val INTERVAL_MS = 5_000L

    private val lastLogAt = HashMap<String, Long>()

    @Synchronized
    fun shouldLog(name: String, now: Long = System.currentTimeMillis()): Boolean {
        val last = lastLogAt[name] ?: 0L
        if (now - last < INTERVAL_MS) {
            return false
        }
        lastLogAt[name] = now
        return true
    }
}
