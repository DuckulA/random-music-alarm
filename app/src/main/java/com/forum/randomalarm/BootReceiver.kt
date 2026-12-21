package com.forum.randomalarm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Rebuilds the alarm schedule after a reboot. AlarmManager clears all
 * scheduled alarms on reboot, so without this nothing would ring.
 *
 * BOOT_COMPLETED only fires after the first unlock — if the phone reboots
 * at night and nobody touches it before the morning alarm, the rebuild
 * would come too late. So this receiver is directBootAware and also
 * listens for LOCKED_BOOT_COMPLETED, which fires while still locked:
 * the rebuild then runs from device-protected storage (see AlarmStore).
 * Both broadcasts arrive on a normal boot; the second rebuild is
 * idempotent (Scheduler.schedule overwrites the earlier schedule).
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_LOCKED_BOOT_COMPLETED -> rebuild(context, locked = true)
            Intent.ACTION_BOOT_COMPLETED -> {
                // Unlocked now: the one-time migration from the old
                // credential-protected storage can run, then rebuild.
                AlarmStore.ensureMigrated(context)
                rebuild(context, locked = false)
            }
        }
    }

    private fun rebuild(context: Context, locked: Boolean) {
        Workday.load(context)
        val alarms = AlarmStore.load(context)
        if (alarms.isEmpty() && locked && !AlarmStore.isMigrated(context)) {
            // Upgraded and rebooted before the app was ever opened: the
            // alarms are still in the old storage, unreadable while
            // locked. The BOOT_COMPLETED pass after unlock migrates and
            // rebuilds; log it so the gap is visible, not silent.
            DiagLog.log(context, "开机", "锁屏下重建：0 个（数据未迁移）")
            return
        }
        var count = 0
        for (a in alarms) {
            if (a.enabled) {
                if (Scheduler.schedule(context, a)) count++
            }
        }
        val mode = if (locked) "开机重建（锁屏下）" else "开机重建（解锁后）"
        DiagLog.log(context, "开机", "$mode：$count 个已排期")
    }
}
