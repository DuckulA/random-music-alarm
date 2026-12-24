package com.forum.randomalarm

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.UserManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.Settings

/**
 * Foreground service that plays the alarm sound at full volume on
 * STREAM_ALARM and keeps the ring screen alive. If the picked track cannot
 * be played (file deleted, moved or corrupt), it falls back to the system
 * default alarm sound, then to the notification sound, then to vibration —
 * it must never fail silently.
 */
class RingService : Service() {
    companion object {
        const val ACTION_START = "com.forum.randomalarm.START_RING"
        const val ACTION_STOP = "com.forum.randomalarm.STOP_RING"
        /** Broadcast when the currently playing track changes mid-ring. */
        const val ACTION_TRACK_CHANGED = "com.forum.randomalarm.TRACK_CHANGED"
        const val CHANNEL_ID = "ring_channel"
        const val NOTIF_ID = 1001
        /** Notification id for the "music-folder grant lost" warning
         *  (v2.6). Separate from NOTIF_ID so it never replaces the
         *  foreground ring notification. */
        const val NOTIF_ID_FOLDER_LOST = 1002
        const val KEY_PREV_VOLUME = "prev_alarm_volume"
        const val KEY_RING_TRACK = "ring_track_name"
        const val KEY_RING_ALARM_ID = "ring_alarm_id"
    }

    private var player: MediaPlayer? = null
    private var vibrator: Vibrator? = null
    private var alarmId: String? = null
    /** True while a ring is in progress. Guards the completion listener
     *  against firing after the user dismissed or snoozed. */
    private var ringing = false
    /** Scheduled trigger epoch of the occurrence currently ringing (0 when
     * unknown, e.g. manual test ring). */
    private var ringTrigger: Long = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopRinging()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START -> {
                alarmId = intent.getStringExtra(Scheduler.EXTRA_ALARM_ID)
                ringTrigger = intent.getLongExtra(Scheduler.EXTRA_TRIGGER, 0L)
                val alarms = AlarmStore.load(this)
                val alarm = alarms.find { it.id == alarmId }
                if (alarm == null) {
                    DiagLog.log(this, "响铃失败", "服务启动时找不到闹钟 id=$alarmId")
                    stopSelf()
                    return START_NOT_STICKY
                }
                DiagLog.log(
                    this, "响铃",
                    "服务启动：${alarm.name}，音量 ${alarm.volumePercent}%"
                )
                try {
                    startForeground(NOTIF_ID, buildNotification(alarm))
                    // Only now is the service really alive: mark it so
                    // RingActivity does not try to start it a second time.
                    AlarmStore.prefs(this).edit()
                        .putLong(
                            RingStarter.KEY_RING_ACTIVE_SINCE,
                            System.currentTimeMillis()
                        ).apply()
                    DiagLog.log(this, "响铃", "前台通知已建立")
                } catch (e: Exception) {
                    DiagLog.log(
                        this, "响铃失败",
                        "startForeground 失败：${e.javaClass.simpleName}，改发全屏通知"
                    )
                    RingStarter.postFallbackNotification(this, alarm, ringTrigger)
                }
                startRinging(alarm)
                return START_STICKY
            }
        }
        return START_NOT_STICKY
    }

    private fun buildNotification(alarm: Alarm): Notification {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID, "闹钟响铃", NotificationManager.IMPORTANCE_HIGH
            )
            ch.description = "闹钟响铃时的前台通知"
            nm.createNotificationChannel(ch)
        }
        val openIntent = Intent(this, RingActivity::class.java).apply {
            putExtra(Scheduler.EXTRA_ALARM_ID, alarm.id)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val fullScreen = PendingIntent.getActivity(
            this, alarm.id.hashCode(), openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder
            .setContentTitle("闹钟：" + alarm.name)
            .setContentText("点击打开响铃界面")
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentIntent(fullScreen)
            .setFullScreenIntent(fullScreen, true)
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_ALARM)
            .build()
    }

    /**
     * Tells the user the music-folder grant is gone (v2.6). Tapping the
     * notification opens MainActivity, whose onResume shows the re-pick
     * banner. Posted on the existing ring channel; a separate id so it
     * never replaces the foreground ring notification. If notifications
     * are switched off it simply does not appear — the diagnostic log
     * line written next to it still records the fallback.
     */
    private fun postFolderPermissionLostNotification() {
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val ch = NotificationChannel(
                    CHANNEL_ID, "闹钟响铃", NotificationManager.IMPORTANCE_HIGH
                )
                ch.description = "闹钟响铃时的前台通知"
                nm.createNotificationChannel(ch)
            }
            val openIntent = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            val pi = PendingIntent.getActivity(
                this, NOTIF_ID_FOLDER_LOST, openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Notification.Builder(this, CHANNEL_ID)
            } else {
                @Suppress("DEPRECATION")
                Notification.Builder(this)
            }
            val notif = builder
                .setContentTitle("闹钟音乐授权丢失，请重新选择文件夹")
                .setContentText("音乐文件夹读不到了，这次只响了系统铃声。点我打开 App 重新选择。")
                .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .setContentIntent(pi)
                .setAutoCancel(true)
                .setCategory(Notification.CATEGORY_ALARM)
                .build()
            nm.notify(NOTIF_ID_FOLDER_LOST, notif)
        } catch (e: Exception) {
            DiagLog.log(this, "响铃", "授权丢失通知发不出去：${e.javaClass.simpleName}")
        }
    }

    private fun startRinging(alarm: Alarm) {
        stopPlayerOnly()
        ringing = false
        // Volume: straight to the alarm's configured percent (default 100%).
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val prev = am.getStreamVolume(AudioManager.STREAM_ALARM)
        AlarmStore.prefs(this).edit().putInt(KEY_PREV_VOLUME, prev).apply()
        val max = am.getStreamMaxVolume(AudioManager.STREAM_ALARM)
        val vol = (max * alarm.volumePercent / 100).coerceIn(0, max)
        am.setStreamVolume(AudioManager.STREAM_ALARM, vol, 0)

        // Pick a random track (persist the updated played-list right away).
        // Before the first unlock after a reboot (Direct Boot), SAF files
        // live in credential-encrypted storage and cannot be read — do not
        // even try; go straight to the system-sound fallback and say so in
        // the log. The existing try/catch below would also catch a failed
        // pick, this just makes the locked-boot case explicit.
        val um = getSystemService(Context.USER_SERVICE) as? UserManager
        val unlocked = um?.isUserUnlocked ?: true
        var track: Uri? = null
        var trackName = ""
        // Grant-lost check (v2.6): the folder string is still stored,
        // but the persisted grant may be gone (e.g. an app clone holding
        // the same grant was deleted). pickNext would then return null
        // and the ring would silently fall back to the system sound —
        // say so in the log and notify the user now, so it is fixed
        // before the next morning instead of discovered after another
        // silent ring. The fallback itself stays untouched.
        val folderLost = alarm.folderUri.isNotEmpty() &&
            !MusicPicker.hasFolderPermission(this, Uri.parse(alarm.folderUri))
        if (folderLost) {
            DiagLog.log(this, "响铃", "音乐文件夹不可读：授权可能已丢失，已用系统铃声兜底")
            postFolderPermissionLostNotification()
        }
        if (!unlocked) {
            DiagLog.log(this, "响铃", "锁屏下音乐不可读，走系统铃声兜底")
        } else try {
            track = MusicPicker.pickNext(this, alarm)
            if (track != null) {
                trackName = MusicPicker.displayName(this, track)
                AlarmStore.saveOne(this, alarm)
                DiagLog.log(this, "响铃", "随机抽到：$trackName")
            } else if (!folderLost) {
                // folderLost already logged its own (specific) line above.
                DiagLog.log(this, "响铃", "文件夹里没歌或未选文件夹，走系统铃声兜底")
            }
        } catch (e: Exception) {
            track = null
            DiagLog.log(this, "响铃", "选歌失败（${e.javaClass.simpleName}），走系统铃声兜底")
        }
        AlarmStore.prefs(this).edit()
            .putString(KEY_RING_ALARM_ID, alarm.id)
            .apply()
        updateTrackName(trackName)

        // Open the ring screen on top of the lock screen.
        val activityIntent = Intent(this, RingActivity::class.java).apply {
            putExtra(Scheduler.EXTRA_ALARM_ID, alarm.id)
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
        }
        startActivity(activityIntent)

        // Play: picked track (no loop — advance to the next random track
        // when it finishes) -> system alarm sound -> notification sound
        // (short tones, looping is fine) -> vibrate.
        if (track != null && playRandomTrack(alarm, track, trackName)) return
        playFallbackSounds(alarm)
    }

    /** Writes the current track name (empty = system fallback sound) and
     *  tells the ring screen to refresh what it shows. */
    private fun updateTrackName(name: String) {
        AlarmStore.prefs(this).edit().putString(KEY_RING_TRACK, name).apply()
        try {
            sendBroadcast(
                Intent(ACTION_TRACK_CHANGED).setPackage(packageName)
                    .putExtra(KEY_RING_TRACK, name)
            )
        } catch (e: Exception) {
            // the ring screen just keeps showing the first track
        }
    }

    /** Plays one randomly picked track without looping. When it finishes,
     *  the completion listener picks the next track from the same
     *  no-repeat rotation. Returns true if playback started. */
    private fun playRandomTrack(alarm: Alarm, track: Uri, trackName: String): Boolean {
        val mp = MediaPlayer()
        try {
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            mp.setDataSource(this, track)
            mp.isLooping = false
            mp.setOnCompletionListener { finished ->
                // Ignore callbacks from a player that is no longer current
                // (e.g. the user dismissed while this track was playing).
                if (ringing && finished === player) onTrackFinished(alarm)
            }
            mp.prepare()
            mp.start()
            player = mp
            ringing = true
            markRang(alarm)
            DiagLog.log(this, "响铃", "正在播放：随机歌曲（$trackName）")
            return true
        } catch (e: Exception) {
            try {
                mp.release()
            } catch (ignored: Exception) {
            }
            DiagLog.log(
                this, "响铃",
                "放不出随机歌曲：${e.javaClass.simpleName}，改系统铃声兜底"
            )
            return false
        }
    }

    /** A random track finished playing: pick the next one from the same
     *  rotation and keep playing. The 10-minute unattended stop lives in
     *  RingActivity and is untouched by track changes. */
    private fun onTrackFinished(alarm: Alarm) {
        stopPlayerOnly()
        var next: Uri? = null
        var nextName = ""
        try {
            next = MusicPicker.pickNext(this, alarm)
            if (next != null) {
                nextName = MusicPicker.displayName(this, next)
                AlarmStore.saveOne(this, alarm)
            }
        } catch (e: Exception) {
            next = null
        }
        if (next == null) {
            DiagLog.log(this, "响铃", "播完换歌：文件夹里没歌了，改系统铃声兜底")
            updateTrackName("")
            playFallbackSounds(alarm)
            return
        }
        updateTrackName(nextName)
        DiagLog.log(this, "响铃", "播完换歌：下一首 $nextName")
        if (!playRandomTrack(alarm, next, nextName)) {
            playFallbackSounds(alarm)
        }
    }

    /** System default alarm sound -> notification sound (both short tones,
     *  kept looping as before) -> vibration. Never fails silently. */
    private fun playFallbackSounds(alarm: Alarm) {
        val candidates = mutableListOf<Pair<String, Uri>>()
        Settings.System.DEFAULT_ALARM_ALERT_URI?.let {
            candidates.add("系统默认闹钟铃声" to it)
        }
        Settings.System.DEFAULT_NOTIFICATION_URI?.let {
            candidates.add("通知铃声" to it)
        }
        var started = false
        for ((label, uri) in candidates) {
            try {
                val mp = MediaPlayer()
                mp.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                mp.setDataSource(this, uri)
                mp.isLooping = true
                mp.prepare()
                mp.start()
                player = mp
                ringing = true
                started = true
                // Playback really started: this is the marker the backup
                // trigger and the missed-alarm check use to know we rang.
                markRang(alarm)
                DiagLog.log(this, "响铃", "正在播放：$label")
                break
            } catch (e: Exception) {
                DiagLog.log(this, "响铃", "放不出 $label：${e.javaClass.simpleName}，试下一个")
            }
        }
        if (!started) {
            DiagLog.log(this, "响铃失败", "三种声音都放不出来，改震动")
            markRang(alarm)
            ringing = true
            vibrator = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator?
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    vibrator?.vibrate(
                        VibrationEffect.createWaveform(longArrayOf(0, 1000, 500, 1000), 0)
                    )
                } else {
                    @Suppress("DEPRECATION")
                    vibrator?.vibrate(longArrayOf(0, 1000, 500, 1000), 0)
                }
            } catch (e: Exception) {
                // nothing more we can do
            }
        }
    }

    /** Marks this occurrence as rung: wall-clock time (used by the
     * missed-alarm check) and, when known, the exact scheduled trigger
     * (used by backup triggers to skip an occurrence that already rang). */
    private fun markRang(alarm: Alarm) {
        val e = AlarmStore.prefs(this).edit()
            .putLong(
                RingStarter.KEY_LAST_RING_PREFIX + alarm.id,
                System.currentTimeMillis()
            )
        if (ringTrigger > 0L) {
            e.putLong(
                RingStarter.KEY_LAST_RING_TRIGGER_PREFIX + alarm.id,
                ringTrigger
            )
        }
        e.apply()
    }

    private fun stopPlayerOnly() {
        try {
            player?.stop()
        } catch (e: Exception) {
        }
        try {
            player?.release()
        } catch (e: Exception) {
        }
        player = null
        try {
            vibrator?.cancel()
        } catch (e: Exception) {
        }
        vibrator = null
    }

    private fun stopRinging() {
        // Clear first so a completion callback racing in from the old
        // player is ignored instead of starting a new track.
        ringing = false
        stopPlayerOnly()
        // No longer ringing: clear the "service alive" marker so a later
        // RingActivity (e.g. from the fallback notification) can restart us.
        // Clear the ringing alarm id too: it was never removed anywhere,
        // so after a stop it kept pointing at the last alarm that rang
        // (audit 2026-12-02, v2.2 — the pair must be cleared together or
        // "which alarm is ringing" checks read a stale id).
        try {
            AlarmStore.prefs(this).edit()
                .remove(RingStarter.KEY_RING_ACTIVE_SINCE)
                .remove(KEY_RING_ALARM_ID).apply()
        } catch (e: Exception) {
        }
        // Restore the previous alarm-stream volume.
        try {
            val prefs = AlarmStore.prefs(this)
            if (prefs.contains(KEY_PREV_VOLUME)) {
                val prev = prefs.getInt(KEY_PREV_VOLUME, -1)
                if (prev >= 0) {
                    val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                    am.setStreamVolume(AudioManager.STREAM_ALARM, prev, 0)
                }
                prefs.edit().remove(KEY_PREV_VOLUME).apply()
            }
        } catch (e: Exception) {
        }
        try {
            stopForeground(true)
        } catch (e: Exception) {
        }
    }

    override fun onDestroy() {
        stopPlayerOnly()
        try {
            AlarmStore.prefs(this).edit()
                .remove(RingStarter.KEY_RING_ACTIVE_SINCE)
                .remove(KEY_RING_ALARM_ID).apply()
        } catch (e: Exception) {
        }
        super.onDestroy()
    }
}
