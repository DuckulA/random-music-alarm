package com.forum.randomalarm

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Date
import java.util.Locale

object Scheduler {
    const val ACTION_RING = "com.forum.randomalarm.RING"
    const val EXTRA_ALARM_ID = "alarm_id"
    const val EXTRA_SNOOZE = "snooze"
    const val EXTRA_BACKUP = "backup"
    /** Epoch millis of the main trigger this broadcast belongs to. */
    const val EXTRA_TRIGGER = "trigger"
    /** Epoch millis this backup trigger was scheduled to fire at. */
    const val EXTRA_BACKUP_TARGET = "backup_target"

    /** First backup: +60 s, via setExactAndAllowWhileIdle. */
    const val BACKUP1_DELAY_MS = 60_000L

    /** "MM-dd HH:mm:ss" for log lines. */
    fun fmt(millis: Long): String {
        return SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault())
            .format(Date(millis))
    }

    /** Persisted per alarm so MainActivity can spot a missed trigger. */
    const val KEY_NEXT_TRIGGER_PREFIX = "next_trigger_"

    /** Next firing strictly after [fromMillis], honouring skip counts and skip-today. */
    fun computeNext(alarm: Alarm, fromMillis: Long): LocalDateTime? {
        val zone = ZoneId.systemDefault()
        val now = LocalDateTime.ofInstant(
            java.time.Instant.ofEpochMilli(fromMillis), zone
        )
        var date = now.toLocalDate()
        var remainingSkip = alarm.skipRemaining
        for (i in 0..800) {
            val skippedToday = alarm.skipUntilDate.isNotEmpty() &&
                alarm.skipUntilDate == date.toString()
            if (!skippedToday && matchesDate(alarm, date)) {
                val candidate = LocalDateTime.of(date, LocalTime.of(alarm.hour, alarm.minute))
                if (candidate.isAfter(now)) {
                    if (remainingSkip > 0) {
                        remainingSkip--
                    } else {
                        return candidate
                    }
                }
            }
            date = date.plusDays(1)
        }
        return null
    }

    private fun matchesDate(alarm: Alarm, date: LocalDate): Boolean {
        return when (alarm.repeatType) {
            RepeatType.ONCE -> alarm.oneTimeDate == date.toString()
            RepeatType.DAILY -> true
            RepeatType.WEEKDAYS ->
                (alarm.weekdays and (1 shl (date.dayOfWeek.value - 1))) != 0
            RepeatType.EVERY_N_DAYS -> {
                if (alarm.anchorDate.isEmpty()) return true
                val anchor = LocalDate.parse(alarm.anchorDate)
                val diff = ChronoUnit.DAYS.between(anchor, date)
                diff >= 0 && diff % alarm.everyNDays == 0L
            }
            RepeatType.MONTHLY -> {
                if (alarm.monthlyLunar) {
                    // Lunar: convert the solar date, then match lunar month
                    // + day. A date inside a leap month never matches —
                    // "六月十五" means the normal sixth month, never
                    // 闰六月十五. A lunar month shorter than the chosen
                    // day follows the same missing-day rule as solar.
                    // Lunar alarms do not use the workday rule (a birthday
                    // or festival rings on its day, holiday or not).
                    val lunar = LunarCalendar.fromSolar(date) ?: return false
                    if (lunar.isLeap) return false
                    val months = if (alarm.lunarMonths == 0) 0xFFF else alarm.lunarMonths
                    if ((months and (1 shl (lunar.month - 1))) == 0) return false
                    val len = LunarCalendar.monthDays(lunar.year, lunar.month)
                    if (alarm.monthlyDay <= len) {
                        lunar.day == alarm.monthlyDay
                    } else {
                        alarm.monthlyMissing == MonthlyMissing.LAST_DAY &&
                            lunar.day == len
                    }
                } else {
                    val months = if (alarm.monthlyMonths == 0) 0xFFF else alarm.monthlyMonths
                    if ((months and (1 shl (date.monthValue - 1))) == 0) return false
                    val dom = date.dayOfMonth
                    if (alarm.monthlyDay <= date.lengthOfMonth()) {
                        dom == alarm.monthlyDay
                    } else {
                        alarm.monthlyMissing == MonthlyMissing.LAST_DAY &&
                            dom == date.lengthOfMonth()
                    }
                }
            }
            RepeatType.WORKDAY -> Workday.isWorkday(date)
            else -> false
        }
    }

    /**
     * Schedules the next ring via setAlarmClock (Doze-proof) plus one
     * backup trigger: +60 s via setExactAndAllowWhileIdle. The backup
     * only rings if the main trigger never produced sound (see
     * AlarmReceiver). Returns false when the exact-alarm permission is
     * missing.
     */
    fun schedule(context: Context, alarm: Alarm): Boolean {
        if (!alarm.enabled) return false
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val next = computeNext(alarm, System.currentTimeMillis()) ?: return false
        val trigger = next.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val intent = Intent(context, AlarmReceiver::class.java).apply {
            action = ACTION_RING
            putExtra(EXTRA_ALARM_ID, alarm.id)
            putExtra(EXTRA_TRIGGER, trigger)
        }
        val pi = PendingIntent.getBroadcast(
            context, requestCode(alarm, 0), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val info = AlarmManager.AlarmClockInfo(trigger, showIntent(context, alarm))
        try {
            am.setAlarmClock(info, pi)
        } catch (e: SecurityException) {
            DiagLog.log(context, "排期失败", "精确闹钟权限被收回，无法排期：${alarm.name}")
            return false
        }
        AlarmStore.prefs(context).edit()
            .putLong(KEY_NEXT_TRIGGER_PREFIX + alarm.id, trigger).apply()
        DiagLog.log(
            context, "排期",
            "已排期：${alarm.name} 目标 ${fmt(trigger)}（setAlarmClock）" +
                "，备份 +60 秒 ${fmt(trigger + BACKUP1_DELAY_MS)}"
        )
        scheduleBackup(context, am, alarm, trigger)
        return true
    }

    /** Best-effort second chance: if the main trigger is lost (receiver
     * crash, FGS start refused, OEM freeze), the backup fires 60 s later
     * and rings only if nothing rang for this occurrence. */
    private fun scheduleBackup(
        context: Context, am: AlarmManager, alarm: Alarm, trigger: Long
    ) {
        try {
            val intent = Intent(context, AlarmReceiver::class.java).apply {
                action = ACTION_RING
                putExtra(EXTRA_ALARM_ID, alarm.id)
                putExtra(EXTRA_BACKUP, true)
                putExtra(EXTRA_TRIGGER, trigger)
                putExtra(EXTRA_BACKUP_TARGET, trigger + BACKUP1_DELAY_MS)
            }
            val pi = PendingIntent.getBroadcast(
                context, requestCode(alarm, 4), intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            am.setExactAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP, trigger + BACKUP1_DELAY_MS, pi
            )
            DiagLog.log(
                context, "排期",
                "备份触发已排期（+60 秒）：${alarm.name} 目标 ${fmt(trigger + BACKUP1_DELAY_MS)}"
            )
        } catch (e: Exception) {
            // Backup is a safety net only; the main trigger still stands.
            DiagLog.log(
                context, "排期",
                "备份触发排期失败（不影响主触发）：${e.javaClass.simpleName}"
            )
        }
    }

    fun cancel(context: Context, alarm: Alarm) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = Intent(context, AlarmReceiver::class.java).apply {
            action = ACTION_RING
            putExtra(EXTRA_ALARM_ID, alarm.id)
        }
        val pi = PendingIntent.getBroadcast(
            context, requestCode(alarm, 0), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        am.cancel(pi)
        // Cancel the backup trigger too (same PendingIntent identity minus
        // extras; request code salt 4).
        val backupIntent = Intent(context, AlarmReceiver::class.java).apply {
            action = ACTION_RING
            putExtra(EXTRA_ALARM_ID, alarm.id)
            putExtra(EXTRA_BACKUP, true)
        }
        val backupPi = PendingIntent.getBroadcast(
            context, requestCode(alarm, 4), backupIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        am.cancel(backupPi)
        AlarmStore.prefs(context).edit()
            .remove(KEY_NEXT_TRIGGER_PREFIX + alarm.id).apply()
        cancelSnooze(context, alarm)
    }

    fun scheduleSnooze(context: Context, alarm: Alarm, minutes: Int) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val trigger = System.currentTimeMillis() + minutes * 60_000L
        val intent = Intent(context, AlarmReceiver::class.java).apply {
            action = ACTION_RING
            putExtra(EXTRA_ALARM_ID, alarm.id)
            putExtra(EXTRA_SNOOZE, true)
        }
        val pi = PendingIntent.getBroadcast(
            context, requestCode(alarm, 1), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val info = AlarmManager.AlarmClockInfo(trigger, showIntent(context, alarm))
        try {
            am.setAlarmClock(info, pi)
        } catch (e: SecurityException) {
            DiagLog.log(context, "排期失败", "贪睡排期失败：精确闹钟权限被收回")
        }
    }

    fun cancelSnooze(context: Context, alarm: Alarm) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = Intent(context, AlarmReceiver::class.java).apply {
            action = ACTION_RING
            putExtra(EXTRA_ALARM_ID, alarm.id)
            putExtra(EXTRA_SNOOZE, true)
        }
        val pi = PendingIntent.getBroadcast(
            context, requestCode(alarm, 1), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        am.cancel(pi)
    }

    private fun showIntent(context: Context, alarm: Alarm): PendingIntent {
        val intent = Intent(context, RingActivity::class.java).apply {
            putExtra(EXTRA_ALARM_ID, alarm.id)
        }
        return PendingIntent.getActivity(
            context, requestCode(alarm, 2), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun requestCode(alarm: Alarm, salt: Int): Int {
        return alarm.id.hashCode() * 3 + salt
    }
}
