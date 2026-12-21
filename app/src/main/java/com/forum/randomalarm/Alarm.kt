package com.forum.randomalarm

import android.content.Context
import android.os.UserManager
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

object RepeatType {
    const val ONCE = "ONCE"
    const val DAILY = "DAILY"
    const val WEEKDAYS = "WEEKDAYS"
    const val EVERY_N_DAYS = "EVERY_N_DAYS"
    const val MONTHLY = "MONTHLY"
    const val WORKDAY = "WORKDAY"
}

object MonthlyMissing {
    const val LAST_DAY = "LAST_DAY"
    const val SKIP = "SKIP"
}

data class Alarm(
    var id: String = UUID.randomUUID().toString(),
    var name: String = "",
    var note: String = "",
    var enabled: Boolean = true,
    var hour: Int = 7,
    var minute: Int = 0,
    var repeatType: String = RepeatType.DAILY,
    /** bit 0 = Monday ... bit 6 = Sunday (java.time DayOfWeek value - 1) */
    var weekdays: Int = 0,
    var everyNDays: Int = 2,
    var anchorDate: String = "",
    var monthlyDay: Int = 1,
    var monthlyMissing: String = MonthlyMissing.LAST_DAY,
    /** Bitmask of solar months for MONTHLY (bit 0 = Jan ... bit 11 = Dec).
     * 0xFFF = every month. Old alarms have no field and read as 0xFFF. */
    var monthlyMonths: Int = 0xFFF,
    /** MONTHLY follows the lunar calendar instead of the solar one. */
    var monthlyLunar: Boolean = false,
    /** Bitmask of lunar months for lunar MONTHLY (bit 0 = 正月 ... bit 11 = 腊月).
     * 0xFFF = every lunar month. */
    var lunarMonths: Int = 0xFFF,
    var oneTimeDate: String = "",
    var folderUri: String = "",
    var folderName: String = "",
    var snoozeMinutes: Int = 5,
    var volumePercent: Int = 100,
    var skipRemaining: Int = 0,
    var skipUntilDate: String = "",
    var playedUris: MutableList<String> = mutableListOf()
) {
    fun toJson(): JSONObject {
        val o = JSONObject()
        o.put("id", id)
        o.put("name", name)
        o.put("note", note)
        o.put("enabled", enabled)
        o.put("hour", hour)
        o.put("minute", minute)
        o.put("repeatType", repeatType)
        o.put("weekdays", weekdays)
        o.put("everyNDays", everyNDays)
        o.put("anchorDate", anchorDate)
        o.put("monthlyDay", monthlyDay)
        o.put("monthlyMissing", monthlyMissing)
        o.put("monthlyMonths", monthlyMonths)
        o.put("monthlyLunar", monthlyLunar)
        o.put("lunarMonths", lunarMonths)
        o.put("oneTimeDate", oneTimeDate)
        o.put("folderUri", folderUri)
        o.put("folderName", folderName)
        o.put("snoozeMinutes", snoozeMinutes)
        o.put("volumePercent", volumePercent)
        o.put("skipRemaining", skipRemaining)
        o.put("skipUntilDate", skipUntilDate)
        val arr = JSONArray()
        for (u in playedUris) arr.put(u)
        o.put("playedUris", arr)
        return o
    }

    fun copyAsTemplate(): Alarm {
        val c = this.copy(id = UUID.randomUUID().toString(), name = "", note = "")
        c.playedUris = mutableListOf()
        c.skipRemaining = 0
        c.skipUntilDate = ""
        return c
    }

    companion object {
        fun fromJson(o: JSONObject): Alarm {
            val a = Alarm()
            a.id = o.optString("id", UUID.randomUUID().toString())
            a.name = o.optString("name", "")
            a.note = o.optString("note", "")
            a.enabled = o.optBoolean("enabled", true)
            a.hour = o.optInt("hour", 7)
            a.minute = o.optInt("minute", 0)
            a.repeatType = o.optString("repeatType", RepeatType.DAILY)
            a.weekdays = o.optInt("weekdays", 0)
            a.everyNDays = o.optInt("everyNDays", 2)
            a.anchorDate = o.optString("anchorDate", "")
            a.monthlyDay = o.optInt("monthlyDay", 1)
            a.monthlyMissing = o.optString("monthlyMissing", MonthlyMissing.LAST_DAY)
            a.monthlyMonths = o.optInt("monthlyMonths", 0xFFF)
            a.monthlyLunar = o.optBoolean("monthlyLunar", false)
            a.lunarMonths = o.optInt("lunarMonths", 0xFFF)
            a.oneTimeDate = o.optString("oneTimeDate", "")
            a.folderUri = o.optString("folderUri", "")
            a.folderName = o.optString("folderName", "")
            a.snoozeMinutes = o.optInt("snoozeMinutes", 5)
            a.volumePercent = o.optInt("volumePercent", 100)
            a.skipRemaining = o.optInt("skipRemaining", 0)
            a.skipUntilDate = o.optString("skipUntilDate", "")
            val arr = o.optJSONArray("playedUris")
            if (arr != null) {
                for (i in 0 until arr.length()) a.playedUris.add(arr.optString(i))
            }
            return a
        }
    }
}

object AlarmStore {
    private const val PREFS = "random_alarm_prefs"
    private const val KEY_ALARMS = "alarms_json"
    /** Set in device-protected prefs once the one-time migration has run. */
    private const val KEY_MIGRATED = "migrated_to_device_protected_v21"

    /**
     * Device-protected storage: readable before the first unlock after a
     * reboot (Direct Boot), so BootReceiver / AlarmReceiver / RingService
     * can read the alarms while the phone is still locked. All app state
     * (alarms, diag log, ring markers) lives in this one file.
     */
    fun prefs(context: Context) =
        context.applicationContext.createDeviceProtectedStorageContext()
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** The old credential-protected storage (v2.0 and earlier). Unreadable
     *  while locked — only touch it after unlock (see ensureMigrated). */
    private fun legacyPrefs(context: Context) =
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isMigrated(context: Context): Boolean =
        prefs(context).getBoolean(KEY_MIGRATED, false)

    /**
     * One-time copy of everything (alarms, diag log, ring markers) from
     * credential-protected storage to device-protected storage. Only runs
     * after unlock — the old file cannot be decrypted while locked, so a
     * locked call is a no-op (returns false). Safe to call repeatedly;
     * no-op once done. Old data is kept as a backup, never deleted.
     */
    fun ensureMigrated(context: Context): Boolean {
        val device = prefs(context)
        if (device.getBoolean(KEY_MIGRATED, false)) return true
        val um = context.getSystemService(Context.USER_SERVICE) as? UserManager
        if (um != null && !um.isUserUnlocked) return false
        return try {
            val all = legacyPrefs(context).all
            if (all.isNotEmpty()) {
                val e = device.edit()
                for ((k, v) in all) {
                    when (v) {
                        is String -> e.putString(k, v)
                        is Int -> e.putInt(k, v)
                        is Long -> e.putLong(k, v)
                        is Boolean -> e.putBoolean(k, v)
                        is Float -> e.putFloat(k, v)
                        is Set<*> -> @Suppress("UNCHECKED_CAST")
                        e.putStringSet(k, v as Set<String>)
                    }
                }
                e.apply()
            }
            device.edit().putBoolean(KEY_MIGRATED, true).apply()
            true
        } catch (e: Exception) {
            false
        }
    }

    fun load(context: Context): MutableList<Alarm> {
        val out = mutableListOf<Alarm>()
        val text = prefs(context).getString(KEY_ALARMS, "") ?: ""
        if (text.isEmpty()) return out
        try {
            val arr = JSONArray(text)
            for (i in 0 until arr.length()) {
                out.add(Alarm.fromJson(arr.getJSONObject(i)))
            }
        } catch (e: Exception) {
            // corrupted data: return what we have (empty)
        }
        return out
    }

    fun save(context: Context, alarms: List<Alarm>) {
        val arr = JSONArray()
        for (a in alarms) arr.put(a.toJson())
        prefs(context).edit().putString(KEY_ALARMS, arr.toString()).apply()
    }

    fun saveOne(context: Context, alarm: Alarm) {
        val alarms = load(context)
        val idx = alarms.indexOfFirst { it.id == alarm.id }
        if (idx >= 0) alarms[idx] = alarm else alarms.add(alarm)
        save(context, alarms)
    }
}
