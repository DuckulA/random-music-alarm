package com.forum.randomalarm

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build

/**
 * Single place that starts a ring. Tries the foreground service first; if
 * the system refuses the background start (Android 12+ foreground-service
 * launch restriction, OEM freeze), it falls back to posting a high-priority
 * notification with a full-screen intent — the documented alarm-app
 * fallback: the system itself brings up the ring screen, and RingActivity
 * then starts the service from the foreground, where it is allowed.
 *
 * Markers (in the same SharedPreferences as the alarms):
 * - last_fire_<id>: a ring was attempted for this alarm (any source).
 * - last_ring_<id>: playback actually started for this alarm.
 * - last_ring_trigger_<id>: the scheduled trigger epoch of the occurrence
 *   that last rang (v1.3). Backup triggers compare it with their own
 *   occurrence so a rung occurrence is never rung twice, even when the
 *   backup arrives more than a few minutes late.
 * - ring_active_since: the service is currently ringing (set only after
 *   startForeground succeeded; cleared when ringing stops).
 * - auto_snooze_trigger_<id>: the scheduled trigger epoch of the
 *   occurrence chain currently ringing (v1.6). Written whenever a ring
 *   starts with a known trigger; snooze and test rings pass 0 and leave
 *   it alone, so a snooze ring belongs to the same chain.
 * - auto_snooze_count_<id>_<trigger>: how many unattended auto-snoozes
 *   have already happened in this chain (v1.6).
 */
object RingStarter {
    const val KEY_LAST_FIRE_PREFIX = "last_fire_"
    const val KEY_LAST_RING_PREFIX = "last_ring_"
    const val KEY_LAST_RING_TRIGGER_PREFIX = "last_ring_trigger_"
    const val KEY_RING_ACTIVE_SINCE = "ring_active_since"
    const val KEY_AUTO_SNOOZE_TRIGGER_PREFIX = "auto_snooze_trigger_"
    const val KEY_AUTO_SNOOZE_COUNT_PREFIX = "auto_snooze_count_"
    /** Default cap on consecutive unattended auto-snoozes per chain. */
    const val MAX_AUTO_SNOOZES = 3

    /**
     * [trigger] is the epoch millis of the scheduled occurrence this ring
     * belongs to (0 when unknown, e.g. manual test). It is carried to the
     * service so playback can record exactly which occurrence rang — the
     * backup triggers use it to tell a rung occurrence from a missed one.
     */
    fun startRing(
        context: Context, alarm: Alarm, source: String, trigger: Long = 0L
    ): Boolean {
        // v2.7 backstop: every ring path passes through here, so a stale
        // trigger can never ring even if a caller forgets its own window
        // check. Snooze / test rings pass trigger = 0 and are never
        // gated — they are user-initiated, not catch-ups.
        if (CatchUp.isTooLate(trigger)) {
            val now = System.currentTimeMillis()
            DiagLog.log(
                context, "响铃",
                "$source：已错过 10 分钟以上，不补响：${alarm.name}" +
                    "（应响 ${Scheduler.fmt(trigger)}，发现时 ${Scheduler.fmt(now)}）"
            )
            MissedNotice.record(context, alarm.name, trigger, now)
            return false
        }
        DiagLog.log(
            context, "响铃",
            "触发来源=$source 闹钟=${alarm.name} " +
                String.format("%02d:%02d", alarm.hour, alarm.minute)
        )
        AlarmStore.prefs(context).edit()
            .putLong(KEY_LAST_FIRE_PREFIX + alarm.id, System.currentTimeMillis())
            .apply()
        if (trigger > 0L) {
            // Remember which occurrence this ring belongs to, so the
            // 10-minute auto-snooze can count per occurrence chain.
            // Snooze / test rings pass 0 and leave it alone.
            AlarmStore.prefs(context).edit()
                .putLong(KEY_AUTO_SNOOZE_TRIGGER_PREFIX + alarm.id, trigger)
                .apply()
        }
        val intent = Intent(context, RingService::class.java).apply {
            action = RingService.ACTION_START
            putExtra(Scheduler.EXTRA_ALARM_ID, alarm.id)
            if (trigger > 0L) putExtra(Scheduler.EXTRA_TRIGGER, trigger)
        }
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
            DiagLog.log(context, "响铃", "前台服务启动请求已发出")
            true
        } catch (e: Exception) {
            DiagLog.log(
                context, "响铃失败",
                "前台服务启动被拒：${e.javaClass.simpleName}，改走全屏通知兜底"
            )
            postFallbackNotification(context, alarm, trigger)
            false
        }
    }

    /** High-priority CATEGORY_ALARM notification with a full-screen intent.
     *  [trigger] is the scheduled occurrence this ring belongs to (0 when
     *  unknown); it rides along in the intent so the ring screen can
     *  refuse a notification tapped more than 10 minutes late (v2.7)
     *  instead of ringing hours late. */
    fun postFallbackNotification(context: Context, alarm: Alarm, trigger: Long = 0L) {
        try {
            val nm =
                context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val ch = NotificationChannel(
                    RingService.CHANNEL_ID, "闹钟响铃",
                    NotificationManager.IMPORTANCE_HIGH
                )
                ch.description = "闹钟响铃时的前台通知"
                nm.createNotificationChannel(ch)
            }
            val openIntent = Intent(context, RingActivity::class.java).apply {
                putExtra(Scheduler.EXTRA_ALARM_ID, alarm.id)
                if (trigger > 0L) putExtra(Scheduler.EXTRA_TRIGGER, trigger)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            val fullScreen = PendingIntent.getActivity(
                context, alarm.id.hashCode(), openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Notification.Builder(context, RingService.CHANNEL_ID)
            } else {
                @Suppress("DEPRECATION")
                Notification.Builder(context)
            }
            val notif = builder
                .setContentTitle("闹钟：" + alarm.name)
                .setContentText("到点响铃，点击打开")
                .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .setContentIntent(fullScreen)
                .setFullScreenIntent(fullScreen, true)
                .setOngoing(true)
                .setAutoCancel(false)
                .setCategory(Notification.CATEGORY_ALARM)
                .build()
            nm.notify(RingService.NOTIF_ID, notif)
            DiagLog.log(context, "响铃", "已发全屏通知兜底（闹钟=${alarm.name}）")
        } catch (e: Exception) {
            DiagLog.log(
                context, "响铃失败",
                "全屏通知也发不出去：${e.javaClass.simpleName} ${e.message}"
            )
        }
    }
}
