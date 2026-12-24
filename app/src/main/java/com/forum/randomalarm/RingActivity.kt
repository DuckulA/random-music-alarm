package com.forum.randomalarm

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import android.widget.TextView
import android.widget.Toast
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

class RingActivity : Activity() {

    private var alarm: Alarm? = null
    private var snoozed = false
    private val handler = Handler(Looper.getMainLooper())
    private var autoFinishRunnable: Runnable? = null
    private var trackView: TextView? = null
    private var trackReceiver: BroadcastReceiver? = null
    private var timeView: TextView? = null
    private var clockRunnable: Runnable? = null

    /** The big time on the ring screen is the CURRENT time, not the
     *  scheduled alarm time (v2.4): it ticks over every minute while
     *  the screen is up, including the 60s after a manual snooze. */
    private fun updateClock() {
        val now = LocalDateTime.now()
        timeView?.text = now.format(DateTimeFormatter.ofPattern("HH:mm"))
        // Re-fire just after the next minute boundary, not every second.
        val delay = 60_000L - (System.currentTimeMillis() % 60_000L) + 200L
        clockRunnable?.let { handler.postDelayed(it, delay) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        }
        @Suppress("DEPRECATION")
        window.addFlags(
            WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        )
        setContentView(R.layout.activity_ring)

        val id = intent.getStringExtra(Scheduler.EXTRA_ALARM_ID)
        val alarms = AlarmStore.load(this)
        alarm = if (id != null) {
            alarms.find { it.id == id }
        } else {
            alarms.firstOrNull()
        }
        val a = alarm
        if (a == null) {
            finish()
            return
        }

        // Fallback path: if we got here via the full-screen notification
        // because the foreground service could not start in the background,
        // start it now — from an activity it is always allowed.
        val activeSince = AlarmStore.prefs(this)
            .getLong(RingStarter.KEY_RING_ACTIVE_SINCE, 0L)
        if (System.currentTimeMillis() - activeSince > 10 * 60 * 1000L) {
            // v2.7: the ring screen may be opened long after the alarm
            // time (e.g. a fallback notification tapped hours later).
            // The scheduled time rides in the intent when the screen was
            // opened from a fallback notification; without it the old
            // behaviour stands (lateness cannot be judged).
            val trigger = intent.getLongExtra(Scheduler.EXTRA_TRIGGER, 0L)
            if (CatchUp.isTooLate(trigger)) {
                val now = System.currentTimeMillis()
                DiagLog.log(
                    this, "响铃页",
                    "已错过 10 分钟以上，不补响：${a.name}（应响 " +
                        "${Scheduler.fmt(trigger)}，打开时 ${Scheduler.fmt(now)}）"
                )
                MissedNotice.record(this, a.name, trigger, now)
                Toast.makeText(
                    this, "闹钟「${a.name}」已错过 10 分钟以上，不补响",
                    Toast.LENGTH_LONG
                ).show()
                finish()
                return
            }
            DiagLog.log(this, "响铃页", "响铃服务未在运行，响铃页补启服务")
            RingStarter.startRing(this, a, "响铃页补启")
        }

        val nameView = findViewById<TextView>(R.id.ringName)
        timeView = findViewById<TextView>(R.id.ringTime)
        trackView = findViewById<TextView>(R.id.ringTrack)
        val statusView = findViewById<TextView>(R.id.ringStatus)
        val slider = findViewById<RingSliderView>(R.id.ringSlider)

        nameView.text = if (a.name.isEmpty()) "闹钟" else a.name
        // Live clock (v2.4): show the current time, updated every minute.
        clockRunnable = Runnable { updateClock() }
        updateClock()
        val track = AlarmStore.prefs(this).getString(RingService.KEY_RING_TRACK, "") ?: ""
        trackView?.text = if (track.isEmpty()) "正在播放：系统默认铃声" else "正在播放：$track"

        // The service broadcasts each track change (v1.5: a song no longer
        // loops, the next random track starts when one finishes); update
        // the name shown instead of leaving the first track on screen.
        trackReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val name = intent.getStringExtra(RingService.KEY_RING_TRACK) ?: ""
                trackView?.text =
                    if (name.isEmpty()) "正在播放：系统默认铃声" else "正在播放：$name"
            }
        }
        val trackFilter = IntentFilter(RingService.ACTION_TRACK_CHANGED)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(
                trackReceiver, trackFilter, Context.RECEIVER_NOT_EXPORTED
            )
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(trackReceiver, trackFilter)
        }

        // Safety: never ring forever unattended — after 10 minutes with
        // no interaction, auto-snooze (up to 3 times per occurrence),
        // then stop like before.
        autoFinishRunnable = Runnable { autoSnoozeOrDismiss() }
        autoFinishRunnable?.let { handler.postDelayed(it, 10 * 60 * 1000L) }

        slider.listener = object : RingSliderView.Listener {
            override fun onSnooze() {
                if (snoozed) return
                snoozed = true
                // Manual snooze: the snooze ring starts its auto-snooze
                // allowance fresh (the manual action resets the count).
                AlarmStore.prefs(this@RingActivity).edit()
                    .remove(autoSnoozeCountKey(a)).apply()
                stopService()
                Scheduler.scheduleSnooze(this@RingActivity, a, a.snoozeMinutes)
                val again = LocalDateTime.now().plusMinutes(a.snoozeMinutes.toLong())
                val fmt = DateTimeFormatter.ofPattern("HH:mm")
                statusView.text = "已贪睡，" + again.format(fmt) + " 再响（左滑可关闭）"
                slider.reset()
                // After snoozing, auto-close the screen after 60s of no action.
                autoFinishRunnable?.let { handler.removeCallbacks(it) }
                autoFinishRunnable = Runnable { finish() }
                autoFinishRunnable?.let { handler.postDelayed(it, 60 * 1000L) }
            }

            override fun onDismiss() {
                dismiss()
            }
        }
    }

    private fun stopService() {
        val intent = Intent(this, RingService::class.java).apply {
            action = RingService.ACTION_STOP
        }
        startService(intent)
    }

    /** Key of the auto-snooze counter for the occurrence chain this
     *  ring belongs to (alarm id + main trigger epoch). A new
     *  occurrence gets a new trigger, so its counter starts at 0. */
    private fun autoSnoozeCountKey(a: Alarm): String {
        val trigger = AlarmStore.prefs(this).getLong(
            RingStarter.KEY_AUTO_SNOOZE_TRIGGER_PREFIX + a.id, 0L
        )
        return RingStarter.KEY_AUTO_SNOOZE_COUNT_PREFIX + a.id + "_" + trigger
    }

    /** 10 minutes with no interaction: auto-snooze exactly like a
     *  manual right swipe (same snooze length, same scheduler, same
     *  stop-service call), up to 3 times per occurrence chain. On the
     *  4th unattended 10 minutes, stop like before. */
    private fun autoSnoozeOrDismiss() {
        val a = alarm
        if (a == null) {
            dismiss()
            return
        }
        val prefs = AlarmStore.prefs(this)
        val countKey = autoSnoozeCountKey(a)
        val count = prefs.getInt(countKey, 0)
        if (count >= RingStarter.MAX_AUTO_SNOOZES) {
            DiagLog.log(
                this, "贪睡",
                "自动贪睡已达 ${RingStarter.MAX_AUTO_SNOOZES} 次上限，停铃：${a.name}"
            )
            dismiss()
            return
        }
        prefs.edit().putInt(countKey, count + 1).apply()
        DiagLog.log(
            this, "贪睡",
            "10 分钟无人操作，自动贪睡 ${a.snoozeMinutes} 分钟" +
                "（第 ${count + 1} 次）：${a.name}"
        )
        autoFinishRunnable?.let { handler.removeCallbacks(it) }
        stopService()
        Scheduler.scheduleSnooze(this, a, a.snoozeMinutes)
        finish()
    }

    private fun dismiss() {
        val a = alarm
        if (a != null) {
            // Manual dismiss ends this chain: the next ring counts fresh.
            AlarmStore.prefs(this).edit()
                .remove(autoSnoozeCountKey(a)).apply()
        }
        if (snoozed && a != null) {
            Scheduler.cancelSnooze(this, a)
        }
        autoFinishRunnable?.let { handler.removeCallbacks(it) }
        stopService()
        finish()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        // Must use the slider to dismiss; back key does nothing.
    }

    override fun onDestroy() {
        trackReceiver?.let {
            try {
                unregisterReceiver(it)
            } catch (e: Exception) {
            }
            trackReceiver = null
        }
        autoFinishRunnable?.let { handler.removeCallbacks(it) }
        clockRunnable?.let { handler.removeCallbacks(it) }
        super.onDestroy()
    }
}
