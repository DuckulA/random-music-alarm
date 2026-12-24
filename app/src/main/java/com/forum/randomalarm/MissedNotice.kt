package com.forum.randomalarm

import android.content.Context
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject

/**
 * Records of alarms that were missed and deliberately NOT rung (v2.7:
 * more than 10 minutes late). Kept in the same device-protected prefs
 * as the alarms, so a record written by a background receiver survives
 * until MainActivity shows it. The main screen shows the pending
 * records as a dismissible notice; tapping it clears them. The
 * diagnostic log keeps the permanent record.
 */
object MissedNotice {
    private const val KEY_MISSED = "missed_notices_json"
    private const val KEY_LAST_BOOT = "last_seen_boot_time"
    private const val MAX_STORED = 5

    data class Missed(
        val name: String, val scheduledMillis: Long, val foundMillis: Long
    )

    fun record(
        context: Context, name: String, scheduledMillis: Long, foundMillis: Long
    ) {
        try {
            val prefs = AlarmStore.prefs(context)
            val arr = JSONArray(prefs.getString(KEY_MISSED, "[]") ?: "[]")
            val o = JSONObject()
            o.put("name", name)
            o.put("scheduled", scheduledMillis)
            o.put("found", foundMillis)
            arr.put(o)
            while (arr.length() > MAX_STORED) arr.remove(0)
            prefs.edit().putString(KEY_MISSED, arr.toString()).apply()
        } catch (e: Exception) {
            // a missed-notice must never break the alarm itself
        }
    }

    fun pending(context: Context): List<Missed> {
        val out = mutableListOf<Missed>()
        try {
            val arr = JSONArray(
                AlarmStore.prefs(context).getString(KEY_MISSED, "[]") ?: "[]"
            )
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                out.add(
                    Missed(
                        o.optString("name"),
                        o.optLong("scheduled"),
                        o.optLong("found")
                    )
                )
            }
        } catch (e: Exception) {
        }
        return out
    }

    fun clear(context: Context) {
        try {
            AlarmStore.prefs(context).edit().remove(KEY_MISSED).apply()
        } catch (e: Exception) {
        }
    }

    /**
     * True when the phone has rebooted since the app was last opened.
     * Boot time = wall clock minus uptime; compared with the value
     * stored on the previous open (5-minute tolerance for clock drift).
     * Only consulted when a missed alarm is being shown, and the hint
     * itself says "可能" — a miss means the trigger was frozen or the
     * schedule was never rebuilt after a reboot, both of which point
     * at the vivo autostart/background whitelist, so the hint is
     * worth showing even on the very first open (no stored value yet).
     */
    fun rebootedSinceLastOpen(context: Context): Boolean {
        val bootTime = System.currentTimeMillis() - SystemClock.elapsedRealtime()
        val prefs = AlarmStore.prefs(context)
        val last = prefs.getLong(KEY_LAST_BOOT, 0L)
        prefs.edit().putLong(KEY_LAST_BOOT, bootTime).apply()
        return last == 0L || kotlin.math.abs(bootTime - last) > 5 * 60 * 1000L
    }
}
