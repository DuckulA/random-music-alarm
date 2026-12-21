package com.forum.randomalarm

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Persistent ring diagnostics: a small ring buffer (last 200 entries) in
 * SharedPreferences. Records every step of the ring chain — schedule,
 * receiver fire, service start, playback start/failure and which fallback
 * was used — so a missed alarm can be traced to the exact step that failed.
 * Viewed from MainActivity ("诊断记录").
 */
object DiagLog {
    private const val KEY = "diag_log_json"
    private const val MAX = 200

    fun log(context: Context, tag: String, message: String) {
        try {
            val prefs = AlarmStore.prefs(context)
            val arr = JSONArray(prefs.getString(KEY, "[]") ?: "[]")
            val o = JSONObject()
            o.put("t", System.currentTimeMillis())
            o.put("tag", tag)
            o.put("msg", message)
            arr.put(o)
            while (arr.length() > MAX) arr.remove(0)
            prefs.edit().putString(KEY, arr.toString()).apply()
        } catch (e: Exception) {
            // diagnostics must never break the alarm itself
        }
    }

    /** Most recent first, one line per entry. */
    fun recent(context: Context): List<String> {
        val out = mutableListOf<String>()
        try {
            val arr = JSONArray(AlarmStore.prefs(context).getString(KEY, "[]") ?: "[]")
            val fmt = SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault())
            for (i in arr.length() - 1 downTo 0) {
                val o = arr.getJSONObject(i)
                out.add(
                    fmt.format(Date(o.getLong("t"))) +
                        " [" + o.optString("tag") + "] " + o.optString("msg")
                )
            }
        } catch (e: Exception) {
        }
        return out
    }

    fun clear(context: Context) {
        AlarmStore.prefs(context).edit().remove(KEY).apply()
    }
}
