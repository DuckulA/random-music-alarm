package com.forum.randomalarm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.time.LocalDate

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Workday.load(context)
        val id = intent.getStringExtra(Scheduler.EXTRA_ALARM_ID) ?: run {
            DiagLog.log(context, "触发", "收到闹钟广播但没有闹钟 id，忽略")
            return
        }
        val snooze = intent.getBooleanExtra(Scheduler.EXTRA_SNOOZE, false)
        val backup = intent.getBooleanExtra(Scheduler.EXTRA_BACKUP, false)
        // Which scheduled occurrence this broadcast belongs to (0 for
        // pending intents armed before v1.3, which carry no extras).
        val trigger = intent.getLongExtra(Scheduler.EXTRA_TRIGGER, 0L)
        val backupTarget = intent.getLongExtra(Scheduler.EXTRA_BACKUP_TARGET, 0L)
        val alarms = AlarmStore.load(context)
        val alarm = alarms.find { it.id == id } ?: run {
            DiagLog.log(context, "触发", "闹钟 id=$id 已不存在，忽略")
            return
        }

        if (backup) {
            handleBackup(context, alarm, alarms, trigger, backupTarget)
            return
        }
        if (snooze) {
            DiagLog.log(context, "触发", "贪睡触发：${alarm.name}")
            RingStarter.startRing(context, alarm, "贪睡")
            return
        }
        if (!alarm.enabled) {
            DiagLog.log(context, "触发", "闹钟「${alarm.name}」已关闭，忽略本次触发")
            return
        }
        if (consumeSkipIfAny(context, alarm, alarms)) return

        // Delay first: expected vs actual arrival proves how late the
        // system delivered this trigger. For pending intents armed before
        // v1.3 (no EXTRA_TRIGGER), fall back to the persisted next-trigger
        // time, which still holds this occurrence until queueNext runs.
        val expected = if (trigger > 0L) trigger else
            AlarmStore.prefs(context).getLong(
                Scheduler.KEY_NEXT_TRIGGER_PREFIX + alarm.id, 0L
            )
        val now = System.currentTimeMillis()
        logDelay(context, alarm, expected, "主触发")
        // v2.7: a trigger more than 10 minutes late never rings (user
        // decision 2026-12-24: "时间如果过了，就别补响了"). A frozen
        // broadcast is delivered the moment the app is opened, so
        // without this the alarm rings hours late. The next occurrence
        // is still queued, and the miss is recorded so the main screen
        // can show it instead of dropping it silently.
        if (CatchUp.isTooLate(expected, now)) {
            DiagLog.log(
                context, "触发",
                "已错过 10 分钟以上，不补响：${alarm.name}（应响 " +
                    "${Scheduler.fmt(expected)}，实际到达 ${Scheduler.fmt(now)}）"
            )
            MissedNotice.record(context, alarm.name, expected, now)
            queueNext(context, alarm, alarms)
            return
        }
        DiagLog.log(
            context, "触发",
            "主触发：${alarm.name} " +
                String.format("%02d:%02d", alarm.hour, alarm.minute)
        )
        // Queue the next occurrence first, so a crash cannot lose the schedule.
        queueNext(context, alarm, alarms)
        RingStarter.startRing(context, alarm, "主触发", trigger)
    }

    /** Logs how late a trigger arrived: expected vs actual time. */
    private fun logDelay(
        context: Context, alarm: Alarm, expected: Long, label: String
    ) {
        if (expected <= 0L) {
            DiagLog.log(context, "触发", "$label：${alarm.name}（无应响时间记录）")
            return
        }
        val now = System.currentTimeMillis()
        val delaySec = (now - expected) / 1000
        // A delay of minutes is not "late" — it means the broadcast was
        // held entirely while the app was frozen and only delivered when
        // the user opened the app (observed 2026-11-23: main trigger for
        // 15:30 arrived at 15:34:25, the moment the app was opened).
        val delayText = when {
            delaySec <= 0 -> "准时"
            delaySec > 60 -> "晚了 ${delaySec} 秒（可能被系统扣留至打开 App 才投递）"
            else -> "晚了 ${delaySec} 秒"
        }
        DiagLog.log(
            context, "触发",
            "$label：${alarm.name} 应响 ${Scheduler.fmt(expected)}" +
                " 实际到达 ${Scheduler.fmt(now)} $delayText"
        )
    }

    /**
     * Backup trigger (+60 s after the main trigger). Rings only when the
     * main trigger never produced sound for this occurrence.
     *
     * Two guards, in order:
     * 1. Precise: the exact scheduled trigger of the occurrence that last
     *    rang matches this backup's occurrence → already rang, skip.
     * 2. Fallback window: any playback in the last 10 minutes means we
     *    already rang (covers pending intents armed before v1.3, which
     *    carry no trigger marker, and rings via the fallback-notification
     *    path, which also carries no marker).
     */
    private fun handleBackup(
        context: Context, alarm: Alarm, alarms: MutableList<Alarm>,
        trigger: Long, backupTarget: Long
    ) {
        // Delay first: this line alone proves whether the backup arrived.
        logDelay(context, alarm, backupTarget, "备份触发")
        val now = System.currentTimeMillis()
        val prefs = AlarmStore.prefs(context)
        if (trigger > 0L) {
            val rangTrigger = prefs.getLong(
                RingStarter.KEY_LAST_RING_TRIGGER_PREFIX + alarm.id, 0L
            )
            if (rangTrigger == trigger) {
                DiagLog.log(context, "备份触发", "该次已响过，备份跳过：${alarm.name}")
                return
            }
        }
        val lastRing = prefs.getLong(RingStarter.KEY_LAST_RING_PREFIX + alarm.id, 0L)
        if (now - lastRing < 10 * 60 * 1000L) {
            DiagLog.log(
                context, "备份触发",
                "主触发已响过（${(now - lastRing) / 1000} 秒前），备份跳过"
            )
            return
        }
        // v2.7: same 10-minute window as the main trigger — and it must
        // run AFTER the two rang checks above, or a backup arriving late
        // for an occurrence that already rang on time would be logged
        // as a false miss. The backup fires 60 s after the main
        // trigger, so the window is measured from the main trigger
        // (the occurrence time), not from the backup's own target. A
        // frozen backup flushed hours late must not ring either.
        val occurrence = if (trigger > 0L) trigger else backupTarget
        if (CatchUp.isTooLate(occurrence, now)) {
            DiagLog.log(
                context, "备份触发",
                "已超过 10 分钟宽限期，不补响：${alarm.name}（应响 " +
                    "${Scheduler.fmt(occurrence)}，实际到达 ${Scheduler.fmt(now)}）"
            )
            MissedNotice.record(context, alarm.name, occurrence, now)
            queueNext(context, alarm, alarms)
            return
        }
        DiagLog.log(
            context, "备份触发",
            "主触发未响（上次响铃：" +
                if (lastRing == 0L) "从未" else "${(now - lastRing) / 1000} 秒前" +
                "），备份补响：${alarm.name}"
        )
        if (!alarm.enabled) {
            DiagLog.log(context, "备份触发", "闹钟「${alarm.name}」已关闭，不补响")
            return
        }
        // The main trigger never ran, so its skip consumption never ran
        // either: honour a pending skip instead of ringing.
        if (consumeSkipIfAny(context, alarm, alarms)) return
        queueNext(context, alarm, alarms)
        RingStarter.startRing(context, alarm, "备份触发", trigger)
    }

    /** Consumes one pending skip (skip-N or skip-today) and reschedules
     * silently. Returns true when a skip was consumed. */
    private fun consumeSkipIfAny(
        context: Context, alarm: Alarm, alarms: MutableList<Alarm>
    ): Boolean {
        if (alarm.skipRemaining > 0) {
            alarm.skipRemaining--
            AlarmStore.save(context, alarms)
            Scheduler.schedule(context, alarm)
            DiagLog.log(
                context, "触发",
                "本次跳过（还跳过 ${alarm.skipRemaining} 次），已静默重排：${alarm.name}"
            )
            return true
        }
        if (alarm.skipUntilDate.isNotEmpty() &&
            alarm.skipUntilDate == LocalDate.now().toString()
        ) {
            alarm.skipUntilDate = ""
            AlarmStore.save(context, alarms)
            Scheduler.schedule(context, alarm)
            DiagLog.log(context, "触发", "今天已跳过，已静默重排：${alarm.name}")
            return true
        }
        return false
    }

    /** ONCE alarms are disabled after firing; repeating ones get their next
     * occurrence scheduled (which also schedules a fresh backup). */
    private fun queueNext(context: Context, alarm: Alarm, alarms: MutableList<Alarm>) {
        if (alarm.repeatType == RepeatType.ONCE) {
            alarm.enabled = false
            AlarmStore.save(context, alarms)
        } else {
            Scheduler.schedule(context, alarm)
        }
    }
}
