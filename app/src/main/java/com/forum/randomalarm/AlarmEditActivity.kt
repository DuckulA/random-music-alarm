package com.forum.randomalarm

import android.app.Activity
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.content.DialogInterface
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioGroup
import android.widget.SeekBar
import android.widget.TextView
import android.widget.TimePicker
import android.widget.Toast
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter

class AlarmEditActivity : Activity() {

    companion object {
        const val EXTRA_ALARM_ID = "alarm_id"
        const val EXTRA_TEMPLATE_ID = "template_id"
        private const val REQ_FOLDER = 2001
    }

    private lateinit var alarm: Alarm
    private var isNew = false

    /** Default-name tracking: while the user has not typed a name of their
     * own, the name follows the picked time ("闹钟-07:00"). */
    private var nameAuto = false
    private var lastAutoName = ""

    private fun defaultName(hour: Int, minute: Int): String =
        String.format("闹钟-%02d:%02d", hour, minute)

    private lateinit var timePicker: TimePicker
    private lateinit var nameEdit: EditText
    private lateinit var noteEdit: EditText
    private lateinit var folderNameView: TextView
    private lateinit var repeatGroup: RadioGroup
    private lateinit var onceRow: LinearLayout
    private lateinit var onceDateButton: Button
    private lateinit var weekdayRow: LinearLayout
    private lateinit var everyNDaysRow: LinearLayout
    private lateinit var everyNDaysEdit: EditText
    private lateinit var everyNStartButton: Button
    private lateinit var monthlyRow: LinearLayout
    private lateinit var monthlyCalGroup: RadioGroup
    private lateinit var monthlyDayLabel1: TextView
    private lateinit var monthlyDayLabel2: TextView
    private lateinit var monthlyDayEdit: EditText
    private lateinit var monthlyMissingGroup: RadioGroup
    private lateinit var workdayHint: TextView
    private lateinit var snoozeEdit: EditText
    private lateinit var volumeSeek: SeekBar
    private lateinit var volumeLabel: TextView
    private lateinit var skipCountEdit: EditText
    private lateinit var skipStatus: TextView

    private val weekdayBoxes = mutableListOf<CheckBox>()
    private val monthBoxes = mutableListOf<CheckBox>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Workday.load(this)
        setContentView(R.layout.activity_edit)

        val alarms = AlarmStore.load(this)
        val alarmId = intent.getStringExtra(EXTRA_ALARM_ID)
        val templateId = intent.getStringExtra(EXTRA_TEMPLATE_ID)
        when {
            alarmId != null -> {
                alarm = alarms.find { it.id == alarmId } ?: Alarm()
                isNew = alarms.none { it.id == alarmId }
            }
            templateId != null -> {
                val t = alarms.find { it.id == templateId }
                alarm = t?.copyAsTemplate() ?: Alarm()
                isNew = true
            }
            else -> {
                alarm = Alarm()
                isNew = true
            }
        }

        bindViews()
        fillFromAlarm()

        // Default name follows the time until the user types their own.
        timePicker.setOnTimeChangedListener { _, h, m ->
            if (nameAuto && nameEdit.text.toString() == lastAutoName) {
                lastAutoName = defaultName(h, m)
                nameEdit.setText(lastAutoName)
            }
        }
        nameEdit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (nameAuto && s.toString() != lastAutoName) nameAuto = false
            }
        })

        repeatGroup.setOnCheckedChangeListener { _, _ -> updateRepeatRows() }
        everyNStartButton.setOnClickListener { showStartDatePicker() }
        monthlyCalGroup.setOnCheckedChangeListener { _, _ -> onMonthlyCalChanged() }
        findViewById<Button>(R.id.monthsAllButton).setOnClickListener {
            applyMonthMask(0xFFF)
        }
        findViewById<Button>(R.id.monthsClearButton).setOnClickListener {
            applyMonthMask(0)
        }
        monthlyDayEdit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                updateMonthlyMissingVisibility()
            }
        })
        volumeSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                volumeLabel.text = "$progress%"
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        findViewById<Button>(R.id.pickFolderButton).setOnClickListener {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
            startActivityForResult(intent, REQ_FOLDER)
        }
        onceDateButton.setOnClickListener { showDatePicker() }
        findViewById<Button>(R.id.skipTodayButton).setOnClickListener {
            alarm.skipUntilDate = LocalDate.now().toString()
            updateSkipStatus()
            Toast.makeText(this, "已跳过今天", Toast.LENGTH_SHORT).show()
        }
        findViewById<Button>(R.id.skipNButton).setOnClickListener {
            val n = skipCountEdit.text.toString().toIntOrNull() ?: 0
            if (n > 0) {
                alarm.skipRemaining += n
                updateSkipStatus()
                Toast.makeText(this, "已跳过 $n 次", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "请输入大于 0 的次数", Toast.LENGTH_SHORT).show()
            }
        }
        findViewById<Button>(R.id.saveButton).setOnClickListener { save() }
        findViewById<Button>(R.id.cancelButton).setOnClickListener { finish() }
    }

    private fun bindViews() {
        timePicker = findViewById(R.id.timePicker)
        timePicker.setIs24HourView(true)
        nameEdit = findViewById(R.id.editName)
        noteEdit = findViewById(R.id.editNote)
        folderNameView = findViewById(R.id.folderName)
        repeatGroup = findViewById(R.id.repeatGroup)
        onceRow = findViewById(R.id.onceRow)
        onceDateButton = findViewById(R.id.onceDateButton)
        weekdayRow = findViewById(R.id.weekdayRow)
        everyNDaysRow = findViewById(R.id.everyNDaysRow)
        everyNDaysEdit = findViewById(R.id.everyNDaysEdit)
        everyNStartButton = findViewById(R.id.everyNStartButton)
        monthlyRow = findViewById(R.id.monthlyRow)
        monthlyCalGroup = findViewById(R.id.monthlyCalGroup)
        monthlyDayLabel1 = findViewById(R.id.monthlyDayLabel1)
        monthlyDayLabel2 = findViewById(R.id.monthlyDayLabel2)
        monthlyDayEdit = findViewById(R.id.monthlyDayEdit)
        monthlyMissingGroup = findViewById(R.id.monthlyMissingGroup)
        workdayHint = findViewById(R.id.workdayHint)
        snoozeEdit = findViewById(R.id.snoozeEdit)
        volumeSeek = findViewById(R.id.volumeSeek)
        volumeLabel = findViewById(R.id.volumeLabel)
        skipCountEdit = findViewById(R.id.skipCountEdit)
        skipStatus = findViewById(R.id.skipStatus)
        weekdayBoxes.clear()
        weekdayBoxes.add(findViewById(R.id.cbMon))
        weekdayBoxes.add(findViewById(R.id.cbTue))
        weekdayBoxes.add(findViewById(R.id.cbWed))
        weekdayBoxes.add(findViewById(R.id.cbThu))
        weekdayBoxes.add(findViewById(R.id.cbFri))
        weekdayBoxes.add(findViewById(R.id.cbSat))
        weekdayBoxes.add(findViewById(R.id.cbSun))
        monthBoxes.clear()
        monthBoxes.add(findViewById(R.id.cbMonth1))
        monthBoxes.add(findViewById(R.id.cbMonth2))
        monthBoxes.add(findViewById(R.id.cbMonth3))
        monthBoxes.add(findViewById(R.id.cbMonth4))
        monthBoxes.add(findViewById(R.id.cbMonth5))
        monthBoxes.add(findViewById(R.id.cbMonth6))
        monthBoxes.add(findViewById(R.id.cbMonth7))
        monthBoxes.add(findViewById(R.id.cbMonth8))
        monthBoxes.add(findViewById(R.id.cbMonth9))
        monthBoxes.add(findViewById(R.id.cbMonth10))
        monthBoxes.add(findViewById(R.id.cbMonth11))
        monthBoxes.add(findViewById(R.id.cbMonth12))
    }

    private fun fillFromAlarm() {
        findViewById<TextView>(R.id.editTitle).text = if (isNew) "新建闹钟" else "编辑闹钟"
        timePicker.hour = alarm.hour
        timePicker.minute = alarm.minute
        if (isNew && alarm.name.isEmpty()) {
            lastAutoName = defaultName(timePicker.hour, timePicker.minute)
            nameEdit.setText(lastAutoName)
            nameAuto = true
        } else {
            nameEdit.setText(alarm.name)
        }
        noteEdit.setText(alarm.note)
        updateFolderLabel()
        when (alarm.repeatType) {
            RepeatType.ONCE -> repeatGroup.check(R.id.repeatOnce)
            RepeatType.DAILY -> repeatGroup.check(R.id.repeatDaily)
            RepeatType.WEEKDAYS -> repeatGroup.check(R.id.repeatWeekdays)
            RepeatType.EVERY_N_DAYS -> repeatGroup.check(R.id.repeatEveryN)
            RepeatType.MONTHLY -> repeatGroup.check(R.id.repeatMonthly)
            RepeatType.WORKDAY -> repeatGroup.check(R.id.repeatWorkday)
            else -> repeatGroup.check(R.id.repeatDaily)
        }
        for (i in 0..6) {
            weekdayBoxes[i].isChecked = (alarm.weekdays and (1 shl i)) != 0
        }
        everyNDaysEdit.setText(alarm.everyNDays.toString())
        // Lunar days only go to 30; clamp a carried-over 31.
        if (alarm.monthlyLunar && alarm.monthlyDay > 30) alarm.monthlyDay = 30
        monthlyDayEdit.setText(alarm.monthlyDay.toString())
        if (alarm.monthlyMissing == MonthlyMissing.SKIP) {
            monthlyMissingGroup.check(R.id.missingSkip)
        } else {
            monthlyMissingGroup.check(R.id.missingLastDay)
        }
        monthlyCalGroup.check(
            if (alarm.monthlyLunar) R.id.monthlyLunar else R.id.monthlySolar
        )
        updateMonthLabels()
        applyMonthMask(
            if (alarm.monthlyLunar) alarm.lunarMonths else alarm.monthlyMonths
        )
        updateEveryNStartButton()
        updateOnceDateButton()
        snoozeEdit.setText(alarm.snoozeMinutes.toString())
        volumeSeek.progress = alarm.volumePercent.coerceIn(0, 100)
        volumeLabel.text = "${alarm.volumePercent}%"
        updateRepeatRows()
        updateSkipStatus()
    }

    private fun updateFolderLabel() {
        folderNameView.text = if (alarm.folderName.isNotEmpty()) {
            "已选：${alarm.folderName}"
        } else {
            "未选择：响铃时用系统默认铃声"
        }
    }

    private fun updateOnceDateButton() {
        onceDateButton.text = if (alarm.oneTimeDate.isNotEmpty()) {
            alarm.oneTimeDate
        } else {
            "选择日期"
        }
    }

    private fun updateEveryNStartButton() {
        everyNStartButton.text = if (alarm.anchorDate.isNotEmpty()) {
            alarm.anchorDate
        } else {
            "今天 " + LocalDate.now().toString()
        }
    }

    private fun showStartDatePicker() {
        val base = if (alarm.anchorDate.isNotEmpty()) {
            LocalDate.parse(alarm.anchorDate)
        } else {
            LocalDate.now()
        }
        val dialog = DatePickerDialog(
            this,
            { _, year, month, day ->
                alarm.anchorDate = LocalDate.of(year, month + 1, day).toString()
                updateEveryNStartButton()
            },
            base.year, base.monthValue - 1, base.dayOfMonth
        )
        // "今天" neutral button: jumps the picker to today WITHOUT closing
        // the dialog (setButton's own listener would dismiss it, so the
        // click listener is replaced after show()).
        dialog.setButton(AlertDialog.BUTTON_NEUTRAL, "今天", null as DialogInterface.OnClickListener?)
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            val today = LocalDate.now()
            dialog.datePicker.updateDate(today.year, today.monthValue - 1, today.dayOfMonth)
        }
    }

    /** Bitmask of the 12 month checkboxes (bit 0 = first month). */
    private fun readMonthMask(): Int {
        var mask = 0
        for (i in 0..11) {
            if (monthBoxes[i].isChecked) mask = mask or (1 shl i)
        }
        return mask
    }

    private fun applyMonthMask(mask: Int) {
        for (i in 0..11) {
            monthBoxes[i].isChecked = (mask and (1 shl i)) != 0
        }
    }

    /** Month checkbox labels + day label follow the solar/lunar toggle. */
    private fun updateMonthLabels() {
        if (alarm.monthlyLunar) {
            monthlyDayLabel1.text = "农历 "
            monthlyDayLabel2.text = " 日"
            for (i in 0..11) monthBoxes[i].text = LunarCalendar.monthName(i + 1)
        } else {
            monthlyDayLabel1.text = "每月 "
            monthlyDayLabel2.text = " 号"
            for (i in 0..11) monthBoxes[i].text = "${i + 1}月"
        }
    }

    /**
     * Solar/lunar toggle: stash the checkboxes into the calendar being
     * left, switch the flag, then load the other calendar's saved mask.
     * (Attached after fillFromAlarm, so the initial check() in fill
     * does not trigger a stash.)
     */
    private fun onMonthlyCalChanged() {
        val toLunar = monthlyCalGroup.checkedRadioButtonId == R.id.monthlyLunar
        if (toLunar == alarm.monthlyLunar) return
        if (alarm.monthlyLunar) alarm.lunarMonths = readMonthMask()
        else alarm.monthlyMonths = readMonthMask()
        alarm.monthlyLunar = toLunar
        if (toLunar) {
            val day = monthlyDayEdit.text.toString().toIntOrNull() ?: 0
            if (day > 30) monthlyDayEdit.setText("30")
        }
        updateMonthLabels()
        applyMonthMask(if (toLunar) alarm.lunarMonths else alarm.monthlyMonths)
        updateMonthlyMissingVisibility()
    }

    private fun updateRepeatRows() {
        val checked = repeatGroup.checkedRadioButtonId
        onceRow.visibility = if (checked == R.id.repeatOnce) View.VISIBLE else View.GONE
        weekdayRow.visibility = if (checked == R.id.repeatWeekdays) View.VISIBLE else View.GONE
        everyNDaysRow.visibility = if (checked == R.id.repeatEveryN) View.VISIBLE else View.GONE
        monthlyRow.visibility = if (checked == R.id.repeatMonthly) View.VISIBLE else View.GONE
        workdayHint.visibility = if (checked == R.id.repeatWorkday) View.VISIBLE else View.GONE
        updateMonthlyMissingVisibility()
    }

    private fun updateMonthlyMissingVisibility() {
        val day = monthlyDayEdit.text.toString().toIntOrNull() ?: 0
        monthlyMissingGroup.visibility =
            if (monthlyRow.visibility == View.VISIBLE && day >= 30) View.VISIBLE else View.GONE
    }

    private fun updateSkipStatus() {
        val parts = mutableListOf<String>()
        if (alarm.skipRemaining > 0) parts.add("还跳过 ${alarm.skipRemaining} 次")
        if (alarm.skipUntilDate.isNotEmpty() &&
            alarm.skipUntilDate == LocalDate.now().toString()
        ) {
            parts.add("今天已跳过")
        }
        skipStatus.text = if (parts.isEmpty()) "" else "当前跳过状态：" + parts.joinToString("，")
    }

    private fun showDatePicker() {
        val base = if (alarm.oneTimeDate.isNotEmpty()) {
            LocalDate.parse(alarm.oneTimeDate)
        } else {
            LocalDate.now()
        }
        val dialog = DatePickerDialog(
            this,
            { _, year, month, day ->
                alarm.oneTimeDate = LocalDate.of(year, month + 1, day).toString()
                updateOnceDateButton()
            },
            base.year, base.monthValue - 1, base.dayOfMonth
        )
        // "今天" neutral button: jumps the picker to today WITHOUT closing
        // the dialog (setButton's own listener would dismiss it, so the
        // click listener is replaced after show()).
        dialog.setButton(AlertDialog.BUTTON_NEUTRAL, "今天", null as DialogInterface.OnClickListener?)
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            val today = LocalDate.now()
            dialog.datePicker.updateDate(today.year, today.monthValue - 1, today.dayOfMonth)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_FOLDER && resultCode == RESULT_OK) {
            val uri: Uri? = data?.data
            if (uri != null) {
                try {
                    contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                } catch (e: Exception) {
                    Toast.makeText(this, "无法持久保存该文件夹授权", Toast.LENGTH_LONG).show()
                    return
                }
                alarm.folderUri = uri.toString()
                alarm.folderName = MusicPicker.displayName(this, uri)
                updateFolderLabel()
            }
        }
    }

    private fun save() {
        alarm.hour = timePicker.hour
        alarm.minute = timePicker.minute
        // Name is optional: an empty name falls back to the time-based
        // default ("闹钟-HH:mm") instead of blocking the save.
        val name = nameEdit.text.toString().trim()
        alarm.name = if (name.isEmpty()) {
            defaultName(alarm.hour, alarm.minute)
        } else {
            name
        }
        alarm.note = noteEdit.text.toString().trim()

        alarm.repeatType = when (repeatGroup.checkedRadioButtonId) {
            R.id.repeatOnce -> RepeatType.ONCE
            R.id.repeatDaily -> RepeatType.DAILY
            R.id.repeatWeekdays -> RepeatType.WEEKDAYS
            R.id.repeatEveryN -> RepeatType.EVERY_N_DAYS
            R.id.repeatMonthly -> RepeatType.MONTHLY
            R.id.repeatWorkday -> RepeatType.WORKDAY
            else -> RepeatType.DAILY
        }

        when (alarm.repeatType) {
            RepeatType.ONCE -> {
                if (alarm.oneTimeDate.isEmpty()) {
                    val today = LocalDate.now()
                    val now = java.time.LocalTime.now()
                    val t = java.time.LocalTime.of(alarm.hour, alarm.minute)
                    alarm.oneTimeDate =
                        if (t.isAfter(now)) today.toString() else today.plusDays(1).toString()
                }
            }
            RepeatType.WEEKDAYS -> {
                var mask = 0
                for (i in 0..6) {
                    if (weekdayBoxes[i].isChecked) mask = mask or (1 shl i)
                }
                if (mask == 0) {
                    Toast.makeText(this, "请至少选一个星期", Toast.LENGTH_SHORT).show()
                    return
                }
                alarm.weekdays = mask
            }
            RepeatType.EVERY_N_DAYS -> {
                val n = everyNDaysEdit.text.toString().toIntOrNull() ?: 0
                if (n < 1) {
                    Toast.makeText(this, "隔几天请输入大于 0 的数字", Toast.LENGTH_SHORT).show()
                    return
                }
                alarm.everyNDays = n
                if (alarm.anchorDate.isEmpty()) {
                    alarm.anchorDate = LocalDate.now().toString()
                }
            }
            RepeatType.MONTHLY -> {
                val isLunar = monthlyCalGroup.checkedRadioButtonId == R.id.monthlyLunar
                alarm.monthlyLunar = isLunar
                val mask = readMonthMask()
                if (isLunar) alarm.lunarMonths = mask else alarm.monthlyMonths = mask
                if (mask == 0) {
                    Toast.makeText(this, "请至少选一个月", Toast.LENGTH_SHORT).show()
                    return
                }
                val day = monthlyDayEdit.text.toString().toIntOrNull() ?: 0
                if (isLunar) {
                    if (day < 1 || day > 30) {
                        Toast.makeText(
                            this, "农历每月请输入初一到三十（1 到 30）",
                            Toast.LENGTH_SHORT
                        ).show()
                        return
                    }
                } else {
                    if (day < 1 || day > 31) {
                        Toast.makeText(this, "每月几号请输入 1 到 31", Toast.LENGTH_SHORT).show()
                        return
                    }
                }
                alarm.monthlyDay = day
                alarm.monthlyMissing =
                    if (monthlyMissingGroup.checkedRadioButtonId == R.id.missingSkip) {
                        MonthlyMissing.SKIP
                    } else {
                        MonthlyMissing.LAST_DAY
                    }
            }
        }

        val snooze = snoozeEdit.text.toString().toIntOrNull() ?: 5
        alarm.snoozeMinutes = snooze.coerceIn(1, 120)
        alarm.volumePercent = volumeSeek.progress.coerceIn(0, 100)

        AlarmStore.saveOne(this, alarm)
        Scheduler.cancel(this, alarm)
        var scheduleFailed = false
        if (alarm.enabled) {
            if (!Scheduler.schedule(this, alarm)) scheduleFailed = true
        }
        // Warn when the saved alarm will not ring: (a) no next ring can
        // be computed (e.g. a one-time alarm whose date/time has passed),
        // or (b) it is switched off while its next ring is still ahead.
        // An enabled alarm with a normal next ring saves quietly.
        val next = Scheduler.computeNext(alarm, System.currentTimeMillis())
        when {
            next == null -> showEnableReminder(past = true, next = null)
            !alarm.enabled -> showEnableReminder(past = false, next = next)
            else -> {
                if (scheduleFailed) {
                    Toast.makeText(
                        this, "已保存，但精确闹钟权限未开，闹钟可能不准时",
                        Toast.LENGTH_LONG
                    ).show()
                }
                Toast.makeText(this, "已保存", Toast.LENGTH_SHORT).show()
                finish()
            }
        }
    }

    /**
     * "提醒" dialog shown after saving when the alarm will not ring.
     * "取消" leaves everything as saved and exits the editor; "开启"
     * enables the alarm (and, for a past one-time alarm, moves it to
     * tomorrow at the same time), reschedules it and exits. The dialog
     * is async, so finish() only happens inside the button handlers.
     */
    private fun showEnableReminder(past: Boolean, next: LocalDateTime?) {
        val isOncePast = past && alarm.repeatType == RepeatType.ONCE
        val message = if (past) {
            "这个时间已经过了，这个闹钟不会再响。"
        } else {
            val sb = StringBuilder()
            sb.append("该闹钟当前未开启，到点不会响。\n")
            sb.append("下次响铃：").append(nextRingText(next!!))
            val todayTime = LocalTime.of(alarm.hour, alarm.minute)
            if (todayTime.isBefore(LocalTime.now())) {
                sb.append("\n今天 ")
                    .append(String.format("%02d:%02d", alarm.hour, alarm.minute))
                    .append(" 已过")
            }
            sb.toString()
        }
        AlertDialog.Builder(this)
            .setTitle("提醒")
            .setMessage(message)
            .setPositiveButton(if (isOncePast) "改到明天并开启" else "开启") { _, _ ->
                if (isOncePast) {
                    alarm.oneTimeDate = LocalDate.now().plusDays(1).toString()
                }
                alarm.enabled = true
                AlarmStore.saveOne(this, alarm)
                Scheduler.cancel(this, alarm)
                val ok = Scheduler.schedule(this, alarm)
                val nextAfter = Scheduler.computeNext(alarm, System.currentTimeMillis())
                if (!ok) {
                    Toast.makeText(
                        this, "已开启，但精确闹钟权限未开，闹钟可能不准时",
                        Toast.LENGTH_LONG
                    ).show()
                } else {
                    val whenText = if (nextAfter != null) {
                        "，下次 ${nextRingText(nextAfter)} 响"
                    } else {
                        ""
                    }
                    Toast.makeText(this, "已开启$whenText", Toast.LENGTH_SHORT).show()
                }
                finish()
            }
            .setNegativeButton("取消") { _, _ -> finish() }
            .show()
    }

    /** "今天 HH:mm" / "明天 HH:mm" / "M月d日 HH:mm" for a next-ring time. */
    private fun nextRingText(next: LocalDateTime): String {
        val today = LocalDate.now()
        val timeFmt = DateTimeFormatter.ofPattern("HH:mm")
        return when {
            next.toLocalDate() == today -> "今天 " + next.format(timeFmt)
            next.toLocalDate() == today.plusDays(1) -> "明天 " + next.format(timeFmt)
            else -> next.format(DateTimeFormatter.ofPattern("M月d日 HH:mm"))
        }
    }
}
