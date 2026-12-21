package com.forum.randomalarm

import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * Lunar (Chinese agricultural) calendar, pure Kotlin, no dependencies.
 *
 * Data: the classic 1900-2100 lunarInfo table (same encoding as the
 * long-circulated yearInfo table; entries 1900-2049 cross-checked
 * against the Debian `lunar` package tables.h, entries 2050-2100 from
 * the solarlunar library's const/lunarInfo.js on GitHub).
 * Encoding per year: bits 0-3 = leap month (0 = none); bits 4-15 =
 * month lengths, month m is bit (16-m), 1 = 30 days; bit 16 = leap
 * month length, 1 = 30 days.
 *
 * Base: 1900-01-31 (solar) = lunar 1900-01-01.
 *
 * Leap months are NOT treated as separate months for alarm matching:
 * a date inside a leap month never matches a normal-month rule (see
 * Scheduler.matchesDate). So "六月十五" always means the normal
 * sixth month, never 闰六月十五.
 *
 * Range: lunar years 1900-2100. fromSolar() returns null outside it;
 * alarms only ever look ~800 days ahead, so that never matters in
 * practice.
 */
object LunarCalendar {
    const val FIRST_YEAR = 1900
    const val LAST_YEAR = 2100

    private val BASE_DATE: LocalDate = LocalDate.of(1900, 1, 31)

    private val INFO = intArrayOf(
        0x04bd8, 0x04ae0, 0x0a570, 0x054d5, 0x0d260, 0x0d950, 0x16554, 0x056a0, 0x09ad0, 0x055d2, // 1900-1909
        0x04ae0, 0x0a5b6, 0x0a4d0, 0x0d250, 0x1d255, 0x0b540, 0x0d6a0, 0x0ada2, 0x095b0, 0x14977, // 1910-1919
        0x04970, 0x0a4b0, 0x0b4b5, 0x06a50, 0x06d40, 0x1ab54, 0x02b60, 0x09570, 0x052f2, 0x04970, // 1920-1929
        0x06566, 0x0d4a0, 0x0ea50, 0x06e95, 0x05ad0, 0x02b60, 0x186e3, 0x092e0, 0x1c8d7, 0x0c950, // 1930-1939
        0x0d4a0, 0x1d8a6, 0x0b550, 0x056a0, 0x1a5b4, 0x025d0, 0x092d0, 0x0d2b2, 0x0a950, 0x0b557, // 1940-1949
        0x06ca0, 0x0b550, 0x15355, 0x04da0, 0x0a5b0, 0x14573, 0x052b0, 0x0a9a8, 0x0e950, 0x06aa0, // 1950-1959
        0x0aea6, 0x0ab50, 0x04b60, 0x0aae4, 0x0a570, 0x05260, 0x0f263, 0x0d950, 0x05b57, 0x056a0, // 1960-1969
        0x096d0, 0x04dd5, 0x04ad0, 0x0a4d0, 0x0d4d4, 0x0d250, 0x0d558, 0x0b540, 0x0b6a0, 0x195a6, // 1970-1979
        0x095b0, 0x049b0, 0x0a974, 0x0a4b0, 0x0b27a, 0x06a50, 0x06d40, 0x0af46, 0x0ab60, 0x09570, // 1980-1989
        0x04af5, 0x04970, 0x064b0, 0x074a3, 0x0ea50, 0x06b58, 0x05ac0, 0x0ab60, 0x096d5, 0x092e0, // 1990-1999
        0x0c960, 0x0d954, 0x0d4a0, 0x0da50, 0x07552, 0x056a0, 0x0abb7, 0x025d0, 0x092d0, 0x0cab5, // 2000-2009
        0x0a950, 0x0b4a0, 0x0baa4, 0x0ad50, 0x055d9, 0x04ba0, 0x0a5b0, 0x15176, 0x052b0, 0x0a930, // 2010-2019
        0x07954, 0x06aa0, 0x0ad50, 0x05b52, 0x04b60, 0x0a6e6, 0x0a4e0, 0x0d260, 0x0ea65, 0x0d530, // 2020-2029
        0x05aa0, 0x076a3, 0x096d0, 0x04afb, 0x04ad0, 0x0a4d0, 0x1d0b6, 0x0d250, 0x0d520, 0x0dd45, // 2030-2039
        0x0b5a0, 0x056d0, 0x055b2, 0x049b0, 0x0a577, 0x0a4b0, 0x0aa50, 0x1b255, 0x06d20, 0x0ada0, // 2040-2049
        0x14b63, 0x09370, 0x049f8, 0x04970, 0x064b0, 0x168a6, 0x0ea50, 0x06b20, 0x1a6c4, 0x0aae0, // 2050-2059
        0x092e0, 0x0d2e3, 0x0c960, 0x0d557, 0x0d4a0, 0x0da50, 0x05d55, 0x056a0, 0x0a6d0, 0x055d4, // 2060-2069
        0x052d0, 0x0a9b8, 0x0a950, 0x0b4a0, 0x0b6a6, 0x0ad50, 0x055a0, 0x0aba4, 0x0a5b0, 0x052b0, // 2070-2079
        0x0b273, 0x06930, 0x07337, 0x06aa0, 0x0ad50, 0x14b55, 0x04b60, 0x0a570, 0x054e4, 0x0d160, // 2080-2089
        0x0e968, 0x0d520, 0x0daa0, 0x16aa6, 0x056d0, 0x04ae0, 0x0a9d4, 0x0a4d0, 0x0d150, 0x0f252, // 2090-2099
        0x0d520 // 2100
    )

    data class LunarDate(
        val year: Int,
        val month: Int,
        val day: Int,
        val isLeap: Boolean
    )

    /** Which month is the leap month of this lunar year (0 = none). */
    fun leapMonth(lunarYear: Int): Int {
        if (lunarYear < FIRST_YEAR || lunarYear > LAST_YEAR) return 0
        return INFO[lunarYear - FIRST_YEAR] and 0xF
    }

    /** Days in the leap month (0 when there is none). */
    fun leapMonthDays(lunarYear: Int): Int {
        if (leapMonth(lunarYear) == 0) return 0
        return if ((INFO[lunarYear - FIRST_YEAR] and 0x10000) != 0) 30 else 29
    }

    /** Days in a normal lunar month (1-12). */
    fun monthDays(lunarYear: Int, lunarMonth: Int): Int {
        if (lunarYear < FIRST_YEAR || lunarYear > LAST_YEAR) return 30
        return if ((INFO[lunarYear - FIRST_YEAR] and (0x10000 shr lunarMonth)) != 0) 30 else 29
    }

    /** Total days in a lunar year (12 or 13 months). */
    fun yearDays(lunarYear: Int): Int {
        var sum = 348 // 12 x 29
        var bit = 0x8000
        while (bit > 0x8) {
            if ((INFO[lunarYear - FIRST_YEAR] and bit) != 0) sum++
            bit = bit shr 1
        }
        return sum + leapMonthDays(lunarYear)
    }

    /** Solar date -> lunar date. Null when outside the table's range. */
    fun fromSolar(date: LocalDate): LunarDate? {
        var offset = ChronoUnit.DAYS.between(BASE_DATE, date)
        if (offset < 0) return null
        var year = FIRST_YEAR
        while (year <= LAST_YEAR) {
            val yd = yearDays(year)
            if (offset < yd) break
            offset -= yd
            year++
        }
        if (year > LAST_YEAR) return null
        val leap = leapMonth(year)
        var month = 1
        var isLeap = false
        while (month <= 12) {
            val days = if (isLeap) leapMonthDays(year) else monthDays(year, month)
            if (offset < days) break
            offset -= days
            if (!isLeap && leap == month) {
                isLeap = true
            } else {
                month++
                isLeap = false
            }
        }
        if (month > 12) return null
        return LunarDate(year, month, (offset + 1).toInt(), isLeap)
    }

    /** "正月".."腊月" for lunar months 1-12. */
    fun monthName(lunarMonth: Int): String {
        val names = arrayOf(
            "正月", "二月", "三月", "四月", "五月", "六月",
            "七月", "八月", "九月", "十月", "冬月", "腊月"
        )
        return names.getOrElse(lunarMonth - 1) { "${lunarMonth}月" }
    }

    /** "初一".."三十" for lunar days 1-30. */
    fun dayName(lunarDay: Int): String {
        val digits = arrayOf("", "一", "二", "三", "四", "五", "六", "七", "八", "九")
        return when {
            lunarDay <= 0 -> ""
            lunarDay <= 10 -> "初" + if (lunarDay == 10) "十" else digits[lunarDay]
            lunarDay < 20 -> "十" + digits[lunarDay - 10]
            lunarDay == 20 -> "二十"
            lunarDay < 30 -> "廿" + digits[lunarDay - 20]
            lunarDay == 30 -> "三十"
            else -> "${lunarDay}日"
        }
    }

    /**
     * Self-check: solar -> lunar conversion against known festival dates.
     * Returns (label, passed) pairs. Run once at first launch after the
     * v2.0 upgrade and log the result to the diagnostic log; the same
     * four required dates were also verified with an independent Python
     * port of this table + algorithm (79 known dates, 0 failures — see
     * build-notes v2.0).
     */
    fun selfCheck(): List<Pair<String, Boolean>> {
        val checks = listOf(
            Triple(LocalDate.of(2026, 2, 17), LunarDate(2026, 1, 1, false), "2026春节"),
            Triple(LocalDate.of(2026, 6, 19), LunarDate(2026, 5, 5, false), "2026端午"),
            Triple(LocalDate.of(2026, 9, 25), LunarDate(2026, 8, 15, false), "2026中秋"),
            Triple(LocalDate.of(2025, 1, 29), LunarDate(2025, 1, 1, false), "2025春节"),
            Triple(LocalDate.of(2023, 3, 22), LunarDate(2023, 2, 1, true), "2023闰二月初一"),
            Triple(LocalDate.of(2025, 7, 25), LunarDate(2025, 6, 1, true), "2025闰六月初一"),
            Triple(LocalDate.of(1978, 9, 17), LunarDate(1978, 8, 15, false), "1978中秋")
        )
        return checks.map { (solar, expected, label) ->
            label to (fromSolar(solar) == expected)
        }
    }
}
