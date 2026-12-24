package com.forum.randomalarm

/**
 * The 10-minute catch-up window (v2.7, user decision 2026-12-24):
 * an alarm that is more than 10 minutes late never rings — "时间如果
 * 过了，就别补响了". The window matches the 10-minute unattended
 * ring: after 10 minutes the occurrence is over anyway.
 *
 * Pure Kotlin, no Android imports, so the decision logic is unit-
 * testable on the JVM (see build-notes v2.7). Every ring path that can
 * fire late uses this one window — no second opinion anywhere.
 */
object CatchUp {
    /** A trigger older than this is never rung. */
    const val WINDOW_MS = 10 * 60 * 1000L

    /** True when [triggerMillis] (a scheduled occurrence) is too far
     *  in the past to ring now. trigger <= 0 means "unknown": not late,
     *  so callers that cannot judge lateness keep the old behaviour. */
    fun isTooLate(
        triggerMillis: Long, nowMillis: Long = System.currentTimeMillis()
    ): Boolean {
        return triggerMillis > 0L && nowMillis - triggerMillis > WINDOW_MS
    }

    /** Outcome of the open-app catch-up check for one alarm. */
    enum class Outcome { NOT_MISSED, RING_NOW, SKIP_TOO_LATE }

    fun outcome(
        triggerMillis: Long, lastRingMillis: Long, nowMillis: Long
    ): Outcome {
        if (triggerMillis <= 0L || triggerMillis >= nowMillis) {
            return Outcome.NOT_MISSED
        }
        if (lastRingMillis >= triggerMillis) return Outcome.NOT_MISSED
        return if (nowMillis - triggerMillis <= WINDOW_MS) {
            Outcome.RING_NOW
        } else {
            Outcome.SKIP_TOO_LATE
        }
    }
}
