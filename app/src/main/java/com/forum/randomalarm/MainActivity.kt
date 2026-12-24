package com.forum.randomalarm

import android.app.Activity
import android.app.AlarmManager
import android.app.AlertDialog
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {

    private lateinit var adapter: AlarmAdapter
    private var alarms: MutableList<Alarm> = mutableListOf()

    // Permission card collapse state — session only, not persisted.
    // permUserToggled: once the user taps the banner in this session,
    // refreshes stop re-applying the permission-based default.
    private var permExpanded = false
    private var permUserToggled = false

    /** System folder-picker request code for re-granting a lost music
     *  folder (v2.6). Distinct from AlarmEditActivity's REQ_FOLDER. */
    private val reqFolderRepick = 2002
    /** Alarm ids whose folder grant was lost at the last check — only
     *  log when this set changes, so every onResume does not spam the
     *  diagnostic log with the same warning. */
    private var lastLostFolderIds: Set<String> = emptySet()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // One-time migration of alarms + diag log from the old
        // credential-protected storage to device-protected storage
        // (Direct Boot, v2.1). The app only runs after unlock, so the
        // old file is readable here; BootReceiver runs the same call on
        // its BOOT_COMPLETED pass as well.
        AlarmStore.ensureMigrated(this)
        Workday.load(this)
        setContentView(R.layout.activity_main)

        val listView = findViewById<ListView>(R.id.alarmList)
        adapter = AlarmAdapter(this, alarms)
        listView.adapter = adapter
        listView.setOnItemClickListener { _, _, position, _ ->
            openEditor(alarms[position].id, null)
        }
        listView.setOnItemLongClickListener { _, _, position, _ ->
            showItemMenu(alarms[position])
            true
        }
        findViewById<Button>(R.id.addButton).setOnClickListener {
            openEditor(null, null)
        }

        findViewById<Button>(R.id.exactAlarmButton).setOnClickListener {
            openExactAlarmSettings()
        }
        findViewById<Button>(R.id.notifButton).setOnClickListener {
            requestNotificationPermission()
        }
        findViewById<Button>(R.id.batteryButton).setOnClickListener {
            openBatterySettings()
        }
        findViewById<Button>(R.id.vivoButton).setOnClickListener {
            openVivoSettings()
        }
        findViewById<Button>(R.id.fullscreenButton).setOnClickListener {
            openFullscreenIntentSettings()
        }
        findViewById<Button>(R.id.diagButton).setOnClickListener {
            showDiagnostics()
        }
        findViewById<Button>(R.id.folderPermButton).setOnClickListener {
            repickFolder()
        }

        // Missed-alarm notice (v2.7): tap to dismiss it (records cleared).
        findViewById<TextView>(R.id.missedNotice).setOnClickListener {
            MissedNotice.clear(this)
            it.visibility = View.GONE
        }

        // Version line at the bottom of the screen (v2.7): read from the
        // package itself so it can never go stale.
        val version = appVersionText()
        findViewById<TextView>(R.id.versionText).text =
            if (version.isEmpty()) "随机音乐闹钟" else "随机音乐闹钟 $version"

        // Collapsible permission banner: tap the header to expand/collapse.
        findViewById<LinearLayout>(R.id.permHeader).setOnClickListener {
            permUserToggled = true
            setPermExpanded(!permExpanded)
        }

        // Holiday table notice for years without a built-in table.
        val notice = findViewById<TextView>(R.id.holidayNotice)
        if (!Workday.hasTableFor(LocalDate.now().year)) {
            notice.visibility = View.VISIBLE
        }

        // Lunar calendar self-check (v2.0): run once after the upgrade so
        // a bad conversion table can never fail silently. Results go to
        // the diagnostic log; the same dates were also verified with an
        // independent Python port before shipping (see build-notes v2.0).
        runLunarSelfCheckOnce()
    }

    private fun runLunarSelfCheckOnce() {
        val prefs = AlarmStore.prefs(this)
        if (prefs.getBoolean("lunar_selfcheck_done_v2", false)) return
        val results = LunarCalendar.selfCheck()
        val failed = results.filter { !it.second }
        if (failed.isEmpty()) {
            DiagLog.log(
                this, "农历自查",
                "农历换算自查 ${results.size} 项全部通过（春节/端午/中秋/闰月）"
            )
        } else {
            DiagLog.log(
                this, "农历自查",
                "农历换算自查未通过：" + failed.joinToString("、") { it.first }
            )
        }
        prefs.edit().putBoolean("lunar_selfcheck_done_v2", true).apply()
    }

    override fun onResume() {
        super.onResume()
        alarms = AlarmStore.load(this)
        adapter.setData(alarms)
        refreshPermissionCard()
        checkFolderPermissions()
        checkMissedAlarms()
        showMissedNotice()
        // If an alarm is ringing right now, go straight to the ring
        // screen (its slider is the only way to stop the current ring).
        // Runs after the missed-alarm check, so a just-fired 补响 also
        // lands on the ring screen instead of the list.
        jumpToRingIfRinging()
    }

    /** Version as shown on screen, e.g. "v2.7（18）": versionName +
     *  versionCode read from the package itself (PackageManager, not
     *  BuildConfig — the project does not enable BuildConfig). */
    private fun appVersionText(): String {
        return try {
            val pi = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                packageManager.getPackageInfo(
                    packageName, PackageManager.PackageInfoFlags.of(0)
                )
            } else {
                @Suppress("DEPRECATION")
                packageManager.getPackageInfo(packageName, 0)
            }
            val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                pi.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                pi.versionCode.toLong()
            }
            "v${pi.versionName}（$code）"
        } catch (e: Exception) {
            ""
        }
    }

    /**
     * Ringing right now? The markers: ring_active_since (set by the
     * service after startForeground, cleared on every stop path) +
     * ring_alarm_id (v2.2: also cleared on stop, so the pair is never
     * stale after a normal stop). A marker older than 10 minutes is
     * stale, not a live ring — a live ring lasts at most 10 minutes
     * before the ring screen auto-snoozes/dismisses and clears the
     * marker; the only way a marker gets older is the process being
     * killed without onDestroy, or the ring screen having been swiped
     * away while the service kept playing. In that case do NOT jump:
     * RingActivity would see the old marker and re-start a ring
     * ("响铃页补启") for an alarm that may already be over. The list
     * stays reachable then, and the long-press "停止" (v2.2) can still
     * stop the service. Stale markers are left alone — clearing them
     * would break the menu-stop check for a genuinely still-playing
     * swiped-away ring.
     */
    private fun jumpToRingIfRinging() {
        val prefs = AlarmStore.prefs(this)
        val activeSince = prefs.getLong(RingStarter.KEY_RING_ACTIVE_SINCE, 0L)
        if (activeSince <= 0L) return
        if (System.currentTimeMillis() - activeSince > 10 * 60 * 1000L) return
        val ringId = prefs.getString(RingService.KEY_RING_ALARM_ID, null)
        val alarm = alarms.find { it.id == ringId } ?: return
        val intent = Intent(this, RingActivity::class.java).apply {
            putExtra(Scheduler.EXTRA_ALARM_ID, alarm.id)
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
        }
        startActivity(intent)
    }

    /** Sends ACTION_STOP to the ring service (same call the ring screen
     *  uses). Harmless if the service is not running: it just starts,
     *  stops nothing and exits. */
    private fun stopRingService() {
        val intent = Intent(this, RingService::class.java).apply {
            action = RingService.ACTION_STOP
        }
        startService(intent)
    }

    /**
     * Safety net for the "alarm only rings when I open the app" case: if a
     * scheduled trigger time has passed and no playback was recorded for
     * it, the broadcast was lost or deferred by the system.
     *
     * v2.7: the catch-up window is 10 minutes (user decision 2026-12-24:
     * "时间如果过了，就别补响了"). Within 10 minutes the alarm rings
     * now, as before; beyond 10 minutes it is skipped — logged as
     * "已错过，不补响" (name, scheduled time, discovery time), rescheduled
     * to its next occurrence, and recorded so the main screen can show
     * it instead of dropping it silently.
     *
     * Logs one [补查] line on EVERY run, even with nothing missed: the
     * line proves the check ran, and its "已响" count shows whether the
     * receiver already got there first (observed 2026-11-23: the frozen
     * main broadcast was delivered the moment the app was opened, so the
     * receiver rang before this check ran — without this line the log
     * cannot tell whether the check ran at all).
     */
    private fun checkMissedAlarms() {
        val now = System.currentTimeMillis()
        val prefs = AlarmStore.prefs(this)
        val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())
        var checked = 0
        var rang = 0
        var missed = 0
        var skipped = 0
        for (alarm in alarms) {
            val trigger = prefs.getLong(
                Scheduler.KEY_NEXT_TRIGGER_PREFIX + alarm.id, 0L
            )
            if (trigger <= 0L) continue
            checked++
            val lastRing = prefs.getLong(
                RingStarter.KEY_LAST_RING_PREFIX + alarm.id, 0L
            )
            // This occurrence already rang (receiver ran before this
            // check) — nothing to do, but count it so the log shows the
            // receiver got there first.
            if (trigger < now && lastRing >= trigger) rang++
            if (!alarm.enabled) continue
            when (CatchUp.outcome(trigger, lastRing, now)) {
                CatchUp.Outcome.NOT_MISSED -> { /* nothing to do */ }
                CatchUp.Outcome.RING_NOW -> {
                    missed++
                    DiagLog.log(
                        this, "补响",
                        "打开 App 时发现错过闹钟「${alarm.name}」" +
                            "（应响 ${timeFmt.format(Date(trigger))}），现在补响"
                    )
                    if (alarm.repeatType == RepeatType.ONCE) {
                        alarm.enabled = false
                        AlarmStore.save(this, alarms)
                    } else {
                        Scheduler.schedule(this, alarm)
                    }
                    RingStarter.startRing(this, alarm, "打开App补响", trigger)
                }
                CatchUp.Outcome.SKIP_TOO_LATE -> {
                    skipped++
                    DiagLog.log(
                        this, "补查",
                        "已错过，不补响：闹钟「${alarm.name}」" +
                            "（应响 ${timeFmt.format(Date(trigger))}，" +
                            "发现时 ${timeFmt.format(Date(now))}，" +
                            "晚了 ${(now - trigger) / 60_000} 分钟）"
                    )
                    MissedNotice.record(this, alarm.name, trigger, now)
                    if (alarm.repeatType == RepeatType.ONCE) {
                        alarm.enabled = false
                        AlarmStore.save(this, alarms)
                    } else {
                        Scheduler.schedule(this, alarm)
                    }
                }
            }
        }
        DiagLog.log(
            this, "补查",
            "打开 App 检查了 $checked 个闹钟" +
                if (rang > 0) "（其中 $rang 个已响）" else "" +
                if (missed == 0 && skipped == 0) "，无错过"
                else if (skipped == 0) "，$missed 个错过已补响"
                else if (missed == 0) "，$skipped 个已错过不补响"
                else "，$missed 个错过已补响，$skipped 个已错过不补响"
        )
    }

    /**
     * Shows alarms that were missed and deliberately not rung (v2.7:
     * more than 10 minutes late). Records may come from this open
     * (checkMissedAlarms) or from a background receiver hours earlier,
     * so they persist until the user taps the notice to dismiss it.
     * When the phone rebooted since the last open, the notice adds the
     * likely cause — a system update can switch off vivo autostart —
     * and points at the existing i管家 guide in the permission card.
     */
    private fun showMissedNotice() {
        val notice = findViewById<TextView>(R.id.missedNotice)
        val pending = MissedNotice.pending(this)
        if (pending.isEmpty()) {
            notice.visibility = View.GONE
            return
        }
        val timeFmt = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
        val lines = pending.joinToString("\n") {
            "「${it.name}」应响 ${timeFmt.format(Date(it.scheduledMillis))}，没响，已跳过"
        }
        var text = "有闹钟到点没响，已跳过（超过 10 分钟不补响）：\n$lines"
        if (MissedNotice.rebootedSinceLastOpen(this)) {
            text += "\n可能是系统更新后自启动被关掉了，去 i管家重新开一下（权限设置里有路径）。"
        }
        text += "\n点这行可以消除这条提示。"
        notice.text = text
        notice.visibility = View.VISIBLE
    }

    /**
     * Music-folder grant check (v2.6): an alarm whose folder URI is
     * stored but whose persisted grant is gone rings the system sound
     * instead of its music, with nothing in the settings looking wrong.
     * The classic trigger is deleting an app clone that also held a
     * grant for the same folder — the system drops the shared grant.
     * Shows the re-pick banner (never a Toast: this must not be
     * missable) as long as at least one alarm is affected; hides it
     * again once every folder is readable.
     */
    private fun checkFolderPermissions() {
        val lost = alarms.filter { it.folderUri.isNotEmpty() &&
            !MusicPicker.hasFolderPermission(this, Uri.parse(it.folderUri)) }
        val banner = findViewById<LinearLayout>(R.id.folderPermBanner)
        if (lost.isEmpty()) {
            banner.visibility = View.GONE
            lastLostFolderIds = emptySet()
            return
        }
        findViewById<TextView>(R.id.folderPermText).text =
            "音乐文件夹授权已丢失（${lost.size} 个闹钟受影响）"
        banner.visibility = View.VISIBLE
        val ids = lost.map { it.id }.toSet()
        if (ids != lastLostFolderIds) {
            lastLostFolderIds = ids
            DiagLog.log(
                this, "授权检查",
                "音乐文件夹授权丢失：${lost.size} 个闹钟" +
                    "（${lost.joinToString("、") { it.name }}），" +
                    "已在主界面提示重新选择文件夹"
            )
        }
    }

    /** Opens the system folder picker so the user can re-grant the
     *  music folder once (see onActivityResult). */
    private fun repickFolder() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
        startActivityForResult(intent, reqFolderRepick)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != reqFolderRepick || resultCode != RESULT_OK) return
        val uri: Uri? = data?.data
        if (uri == null) {
            Toast.makeText(this, "没有选到文件夹", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            // Same flags as the folder pick in AlarmEditActivity (proven
            // by the user's own recovery on 2026-12-22): only
            // FLAG_GRANT_READ_URI_PERMISSION. The persistable bit belongs
            // on the picker's Intent, not on this call.
            contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        } catch (e: Exception) {
            Toast.makeText(this, "无法保存该文件夹授权，请重试", Toast.LENGTH_LONG).show()
            DiagLog.log(this, "授权恢复", "重新选择后保存授权失败：${e.javaClass.simpleName}")
            return
        }
        // The grant is back only if the user picked the same folder the
        // alarms use. A different folder leaves the banner up (and the
        // count in it updated) instead of pretending all is fixed.
        val stillLost = alarms.filter { it.folderUri.isNotEmpty() &&
            !MusicPicker.hasFolderPermission(this, Uri.parse(it.folderUri)) }
        if (stillLost.isEmpty()) {
            findViewById<LinearLayout>(R.id.folderPermBanner).visibility = View.GONE
            lastLostFolderIds = emptySet()
            DiagLog.log(this, "授权恢复", "重新选择文件夹后授权已恢复，全部闹钟恢复")
            Toast.makeText(this, "授权已恢复，所有闹钟恢复正常", Toast.LENGTH_SHORT).show()
        } else {
            checkFolderPermissions()
            Toast.makeText(
                this, "选的文件夹和闹钟用的不一样，请选择闹钟原来用的那个文件夹",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    /** Rings one specific alarm right now, end to end, so the whole
     * playback chain (service start, track pick, MediaPlayer, ring screen)
     * can be verified without waiting for a scheduled time. Works whether
     * the alarm is enabled or not — it only plays, it never toggles the
     * switch, never schedules, and never affects the next ring. */
    private fun testRing(alarm: Alarm) {
        val label = alarm.name.ifEmpty { "闹钟" }
        DiagLog.log(this, "测试", "手动测试响铃：闹钟「${alarm.name}」")
        RingStarter.startRing(this, alarm, "手动测试")
        Toast.makeText(this, "正在测试响铃：$label", Toast.LENGTH_SHORT).show()
    }

    private fun showDiagnostics() {
        val lines = DiagLog.recent(this)
        val versionLine = "随机音乐闹钟 " + appVersionText()
        val text = if (lines.isEmpty()) {
            "$versionLine\n\n暂无记录。\n\n排期、触发、响铃、失败都会记在这里；" +
                "下次闹钟没响时，先看这里最后几条写的是哪一步。"
        } else {
            "$versionLine\n\n" + lines.joinToString("\n")
        }
        val tv = TextView(this).apply {
            setText(text)
            setPadding(28, 20, 28, 20)
            textSize = 13f
        }
        val scroll = ScrollView(this).apply { addView(tv) }
        AlertDialog.Builder(this)
            .setTitle("响铃诊断记录（最近 ${lines.size} 条）")
            .setView(scroll)
            .setPositiveButton("关闭", null)
            .setNeutralButton("分享日志") { _, _ -> shareDiagnostics(lines) }
            .setNegativeButton("清空记录") { _, _ -> DiagLog.clear(this) }
            .show()
    }

    /** Sends the full diagnostic log as plain text, so the user can send
     * the complete history back for analysis. */
    private fun shareDiagnostics(lines: List<String>) {
        val versionLine = "随机音乐闹钟 " + appVersionText()
        val text = if (lines.isEmpty()) {
            "$versionLine 诊断日志：暂无记录。"
        } else {
            "$versionLine 诊断日志（最近 ${lines.size} 条）：\n" +
                lines.joinToString("\n")
        }
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "随机音乐闹钟诊断日志")
            putExtra(Intent.EXTRA_TEXT, text)
        }
        try {
            startActivity(Intent.createChooser(send, "分享诊断日志"))
        } catch (e: Exception) {
            Toast.makeText(this, "没有可分享的应用", Toast.LENGTH_SHORT).show()
        }
    }

    private fun openEditor(alarmId: String?, templateId: String?) {
        val intent = Intent(this, AlarmEditActivity::class.java)
        if (alarmId != null) intent.putExtra(AlarmEditActivity.EXTRA_ALARM_ID, alarmId)
        if (templateId != null) intent.putExtra(AlarmEditActivity.EXTRA_TEMPLATE_ID, templateId)
        startActivity(intent)
    }

    private fun showItemMenu(alarm: Alarm) {
        val toggleLabel = if (alarm.enabled) "停止" else "启用"
        val items = arrayOf(
            "编辑", "参考新建", toggleLabel, "测试响铃",
            "跳过今天", "跳过 1 次", "跳过 3 次", "删除"
        )
        AlertDialog.Builder(this)
            .setTitle(alarm.name.ifEmpty { "闹钟" })
            .setItems(items) { _, which ->
                when (which) {
                    0 -> openEditor(alarm.id, null)
                    1 -> {
                        val copy = alarm.copyAsTemplate()
                        AlarmStore.saveOne(this, copy)
                        openEditor(copy.id, null)
                    }
                    2 -> {
                        alarm.enabled = !alarm.enabled
                        AlarmStore.saveOne(this, alarm)
                        if (alarm.enabled) {
                            Scheduler.schedule(this, alarm)
                            Toast.makeText(this, "已启用", Toast.LENGTH_SHORT).show()
                        } else {
                            Scheduler.cancel(this, alarm)
                            // Stopping only cancels future triggers. If
                            // this is the alarm currently ringing, stop
                            // this ring too (observed 2026-12-02: the
                            // user opened the app four times while it
                            // rang and the list had no way to stop it).
                            // The marker check needs no freshness bound:
                            // sending ACTION_STOP when nothing runs is
                            // harmless (the service just exits).
                            val prefs = AlarmStore.prefs(this)
                            val ringId = prefs.getString(
                                RingService.KEY_RING_ALARM_ID, null
                            )
                            val activeSince = prefs.getLong(
                                RingStarter.KEY_RING_ACTIVE_SINCE, 0L
                            )
                            if (ringId == alarm.id && activeSince > 0L) {
                                stopRingService()
                                DiagLog.log(this, "停止", "已停止当前响铃：${alarm.name}")
                                Toast.makeText(
                                    this, "已停止当前响铃", Toast.LENGTH_SHORT
                                ).show()
                            } else {
                                Toast.makeText(this, "已停止", Toast.LENGTH_SHORT).show()
                            }
                        }
                        refreshList()
                    }
                    3 -> testRing(alarm)
                    4 -> {
                        alarm.skipUntilDate = LocalDate.now().toString()
                        AlarmStore.saveOne(this, alarm)
                        Scheduler.cancel(this, alarm)
                        if (alarm.enabled) Scheduler.schedule(this, alarm)
                        refreshList()
                        Toast.makeText(this, "已跳过今天", Toast.LENGTH_SHORT).show()
                    }
                    5 -> applySkip(alarm, 1)
                    6 -> applySkip(alarm, 3)
                    7 -> {
                        AlertDialog.Builder(this)
                            .setMessage("确定删除「${alarm.name}」吗？")
                            .setPositiveButton("删除") { _, _ ->
                                Scheduler.cancel(this, alarm)
                                alarms.removeAll { it.id == alarm.id }
                                AlarmStore.save(this, alarms)
                                refreshList()
                            }
                            .setNegativeButton("取消", null)
                            .show()
                    }
                }
            }
            .show()
    }

    private fun applySkip(alarm: Alarm, n: Int) {
        alarm.skipRemaining += n
        AlarmStore.saveOne(this, alarm)
        Scheduler.cancel(this, alarm)
        if (alarm.enabled) Scheduler.schedule(this, alarm)
        refreshList()
        Toast.makeText(this, "已跳过 $n 次", Toast.LENGTH_SHORT).show()
    }

    private fun refreshList() {
        alarms = AlarmStore.load(this)
        adapter.setData(alarms)
    }

    /** Shows or hides the permission card body. The header banner stays
     * visible either way; ▲ means expanded (tap to collapse),
     * ▼ means collapsed (tap to expand). */
    private fun setPermExpanded(expanded: Boolean) {
        permExpanded = expanded
        findViewById<LinearLayout>(R.id.permBody).visibility =
            if (expanded) View.VISIBLE else View.GONE
        findViewById<TextView>(R.id.permArrow).text = if (expanded) "▲" else "▼"
    }

    private fun refreshPermissionCard() {
        val exactView = findViewById<TextView>(R.id.exactAlarmStatus)
        val notifView = findViewById<TextView>(R.id.notifStatus)
        val batteryView = findViewById<TextView>(R.id.batteryStatus)

        val am = getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val exactOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            am.canScheduleExactAlarms()
        } else {
            true
        }
        exactView.text = "精确闹钟：" + if (exactOk) "已开启 ✓" else "未开启（闹钟可能不准时）"

        val notifOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        notifView.text = "通知权限：" + if (notifOk) "已开启 ✓" else "未开启"

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val batteryOk = pm.isIgnoringBatteryOptimizations(packageName)
        batteryView.text = "电池优化豁免：" + if (batteryOk) "已开启 ✓" else "未开启（后台可能被杀）"

        // vivo autostart / background whitelist cannot be read or switched
        // by the app; the row is a standing reminder with a shortcut.
        findViewById<TextView>(R.id.vivoStatus).text =
            "自启动/后台运行（vivo i管家）：需手动开启"

        // Full-screen intent permission (Android 14+): without it the ring
        // screen may not pop over the lock screen.
        val fsRow = findViewById<LinearLayout>(R.id.fullscreenRow)
        var fsOk = true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            fsOk = nm.canUseFullScreenIntent()
            fsRow.visibility = View.VISIBLE
            findViewById<TextView>(R.id.fullscreenStatus).text =
                "全屏响铃意图：" + if (fsOk) "已开启 ✓" else "未开启（锁屏可能弹不出响铃界面）"
        } else {
            fsRow.visibility = View.GONE
        }

        // Header banner summary + default collapse state. The vivo row is
        // not counted: the app cannot check it, and counting it would
        // keep the card expanded forever. Missing = checkable items only.
        val missing = listOf(exactOk, notifOk, batteryOk, fsOk).count { !it }
        findViewById<TextView>(R.id.permSummary).text =
            if (missing == 0) "权限：全部已开启 ✓" else "权限：还有 $missing 项未开启"
        if (!permUserToggled) setPermExpanded(missing > 0)
    }

    private fun openExactAlarmSettings() {
        try {
            val intent = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM)
            intent.data = Uri.parse("package:$packageName")
            startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(this, "请在系统设置中搜索“闹钟”手动开启", Toast.LENGTH_LONG).show()
        }
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            requestPermissions(
                arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1001
            )
        } else {
            Toast.makeText(this, "该系统版本不需要单独申请通知权限", Toast.LENGTH_SHORT).show()
        }
    }

    private fun openBatterySettings() {
        try {
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
            intent.data = Uri.parse("package:$packageName")
            startActivity(intent)
        } catch (e: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            } catch (e2: Exception) {
                Toast.makeText(this, "请在系统设置中手动关闭本 App 的电池优化", Toast.LENGTH_LONG).show()
            }
        }
    }

    /** vivo: the autostart / background-run whitelist lives in i管家 and
     * cannot be toggled by the app. Open the system app-info page and let
     * the user switch it on there (i管家 → 应用管理 → 本 App → 允许自启动、
     * 允许后台运行). */
    private fun openVivoSettings() {
        try {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
            intent.data = Uri.parse("package:$packageName")
            startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(
                this, "请在 i管家 → 应用管理里找到本 App，打开自启动和后台运行",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun openFullscreenIntentSettings() {
        try {
            val intent = Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT)
            intent.data = Uri.parse("package:$packageName")
            startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(this, "请在设置中搜索“全屏”手动开启", Toast.LENGTH_LONG).show()
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refreshPermissionCard()
    }

    companion object {
        fun repeatSummary(alarm: Alarm): String {
            return when (alarm.repeatType) {
                RepeatType.ONCE -> {
                    val d = alarm.oneTimeDate.ifEmpty { "未定日期" }
                    "只响一次 $d"
                }
                RepeatType.DAILY -> "每天"
                RepeatType.WEEKDAYS -> {
                    val names = arrayOf("一", "二", "三", "四", "五", "六", "日")
                    val picked = mutableListOf<String>()
                    for (i in 0..6) {
                        if ((alarm.weekdays and (1 shl i)) != 0) picked.add(names[i])
                    }
                    if (picked.isEmpty()) "每周（未选星期）" else "每周" + picked.joinToString("、")
                }
                RepeatType.EVERY_N_DAYS -> "每 ${alarm.everyNDays} 天"
                RepeatType.MONTHLY -> {
                    val extra = if (alarm.monthlyDay >= 30) {
                        if (alarm.monthlyMissing == MonthlyMissing.LAST_DAY) "（无此日时按月末最后一天）"
                        else "（无此日时该月不响）"
                    } else ""
                    if (alarm.monthlyLunar) {
                        val dayName = LunarCalendar.dayName(alarm.monthlyDay)
                        val months = if (alarm.lunarMonths == 0) 0xFFF else alarm.lunarMonths
                        val picked = (0..11).filter { (months and (1 shl it)) != 0 }
                        when {
                            picked.size == 12 -> "农历每月$dayName$extra"
                            picked.size == 1 -> "农历每年${LunarCalendar.monthName(picked[0] + 1)}$dayName$extra"
                            picked.isEmpty() -> "农历每月$dayName$extra"
                            else -> "农历" + picked.joinToString("/") {
                                LunarCalendar.monthName(it + 1)
                            } + dayName + extra
                        }
                    } else {
                        val months = if (alarm.monthlyMonths == 0) 0xFFF else alarm.monthlyMonths
                        val picked = (0..11).filter { (months and (1 shl it)) != 0 }
                        when {
                            picked.size == 12 -> "每月 ${alarm.monthlyDay} 日$extra"
                            picked.size == 1 -> "每年 ${picked[0] + 1} 月 ${alarm.monthlyDay} 日$extra"
                            picked.isEmpty() -> "每月 ${alarm.monthlyDay} 日$extra"
                            else -> picked.joinToString("/") { "${it + 1} 月" } +
                                " ${alarm.monthlyDay} 日$extra"
                        }
                    }
                }
                RepeatType.WORKDAY -> "工作日（法定节假日）"
                else -> ""
            }
        }

        fun nextRingText(alarm: Alarm): String {
            if (!alarm.enabled) return "已关闭"
            val next = Scheduler.computeNext(alarm, System.currentTimeMillis())
                ?: return "无下次（已过期）"
            val today = LocalDate.now()
            val timeFmt = DateTimeFormatter.ofPattern("HH:mm")
            return when {
                next.toLocalDate() == today -> "今天 " + next.format(timeFmt) + " 响"
                next.toLocalDate() == today.plusDays(1) -> "明天 " + next.format(timeFmt) + " 响"
                else -> {
                    val fmt = DateTimeFormatter.ofPattern("M月d日 HH:mm")
                    next.format(fmt) + " 响"
                }
            }
        }
    }

    private inner class AlarmAdapter(
        context: Context, private var data: MutableList<Alarm>
    ) : BaseAdapter() {
        private val inflater = LayoutInflater.from(context)

        fun setData(newData: MutableList<Alarm>) {
            data = newData
            notifyDataSetChanged()
        }

        override fun getCount(): Int = data.size
        override fun getItem(position: Int): Any = data[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val view = convertView
                ?: inflater.inflate(R.layout.alarm_list_item, parent, false)
            val alarm = data[position]
            val timeView = view.findViewById<TextView>(R.id.itemTime)
            val nameView = view.findViewById<TextView>(R.id.itemName)
            val infoView = view.findViewById<TextView>(R.id.itemInfo)
            val noteView = view.findViewById<TextView>(R.id.itemNote)
            val nextView = view.findViewById<TextView>(R.id.itemNext)
            val switch = view.findViewById<Switch>(R.id.itemSwitch)

            timeView.text = String.format("%02d:%02d", alarm.hour, alarm.minute)
            nameView.text = if (alarm.name.isEmpty()) "未命名闹钟" else alarm.name
            var info = repeatSummary(alarm)
            if (alarm.folderName.isNotEmpty()) info += " ｜ " + alarm.folderName
            if (alarm.skipRemaining > 0) info += " ｜ 还跳过 ${alarm.skipRemaining} 次"
            if (alarm.skipUntilDate.isNotEmpty() &&
                alarm.skipUntilDate == LocalDate.now().toString()
            ) {
                info += " ｜ 今天已跳过"
            }
            infoView.text = info
            noteView.text = alarm.note
            noteView.visibility = if (alarm.note.isEmpty()) View.GONE else View.VISIBLE
            nextView.text = nextRingText(alarm)

            switch.setOnCheckedChangeListener(null)
            switch.isChecked = alarm.enabled
            switch.setOnCheckedChangeListener { _, checked ->
                alarm.enabled = checked
                AlarmStore.saveOne(this@MainActivity, alarm)
                if (checked) {
                    Scheduler.schedule(this@MainActivity, alarm)
                } else {
                    Scheduler.cancel(this@MainActivity, alarm)
                }
                notifyDataSetChanged()
            }
            return view
        }
    }
}
