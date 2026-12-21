package com.forum.randomalarm

import android.content.Context
import org.json.JSONObject
import java.time.LocalDate

/**
 * Workday rules come ONLY from the built-in statutory-holiday table
 * (assets/holidays.json, 2026 + 2027). The device calendar is never read:
 * vendor calendars disagree and many do not mark make-up workdays.
 * Rule: Mon-Fri, minus holidays, plus make-up workdays (even on Sat/Sun).
 * Years without a table fall back to plain Mon-Fri.
 */
object Workday {
    private val holidays = mutableSetOf<LocalDate>()
    private val makeup = mutableSetOf<LocalDate>()
    private val years = mutableSetOf<Int>()
    private var loaded = false

    fun load(context: Context) {
        if (loaded) return
        loaded = true
        try {
            val text = context.assets.open("holidays.json").bufferedReader().readText()
            val root = JSONObject(text)
            val yearsObj = root.getJSONObject("years")
            val keys = yearsObj.keys()
            while (keys.hasNext()) {
                val y = keys.next()
                years.add(y.toInt())
                val yo = yearsObj.getJSONObject(y)
                val hol = yo.getJSONArray("holidays")
                for (i in 0 until hol.length()) {
                    val o = hol.getJSONObject(i)
                    var d = LocalDate.parse(o.getString("start"))
                    val end = LocalDate.parse(o.getString("end"))
                    while (!d.isAfter(end)) {
                        holidays.add(d)
                        d = d.plusDays(1)
                    }
                }
                val mk = yo.getJSONArray("makeup_workdays")
                for (i in 0 until mk.length()) {
                    makeup.add(LocalDate.parse(mk.getJSONObject(i).getString("date")))
                }
            }
        } catch (e: Exception) {
            // table missing/unreadable: isWorkday falls back to Mon-Fri
        }
    }

    fun hasTableFor(year: Int): Boolean = years.contains(year)

    fun isWorkday(date: LocalDate): Boolean {
        if (makeup.contains(date)) return true
        if (holidays.contains(date)) return false
        val dow = date.dayOfWeek.value
        return dow in 1..5
    }
}
