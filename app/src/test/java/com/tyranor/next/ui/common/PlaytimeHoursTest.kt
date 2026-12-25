package com.tyranor.next.ui.common

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class PlaytimeHoursTest {
    @Test
    fun compactLabelsShowMinutesBelowOneHour() {
        val formatMinutes: (Int) -> String = { "$it min" }
        assertEquals("0 min", formatCompactPlaytime(0L, formatMinutes))
        assertEquals("0 min", formatCompactPlaytime(-1L, formatMinutes))
        assertEquals("0 min", formatCompactPlaytime(-60_000L, formatMinutes))
        assertEquals("1 min", formatCompactPlaytime(1L, formatMinutes))
        assertEquals("1 min", formatCompactPlaytime(59_999L, formatMinutes))
        assertEquals("2 min", formatCompactPlaytime(120_000L, formatMinutes))
        assertEquals("59 min", formatCompactPlaytime(3_599_999L, formatMinutes))
        assertEquals("1h", formatCompactPlaytime(3_600_000L, formatMinutes))
    }

    @Test
    fun hoursUseAtMostOneDecimalWithoutTrailingZero() {
        assertEquals("0h", formatPlaytimeHours(0L))
        assertEquals("0h", formatPlaytimeHours(-1L))
        assertEquals("0.1h", formatPlaytimeHours(360_000L))
        assertEquals("1h", formatPlaytimeHours(3_600_000L))
        assertEquals("100h", formatPlaytimeHours(360_000_000L))
    }

    @Test
    fun hoursAlwaysUseAsciiDotUnderGermanLocale() {
        val previous = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMAN)
            assertEquals("0.1h", formatPlaytimeHours(360_000L))
            assertEquals("1.5h", formatPlaytimeHours(5_400_000L))
        } finally {
            Locale.setDefault(previous)
        }
    }

    @Test
    fun roundingHandlesBoundariesAndLargeDurations() {
        assertEquals("0h", formatPlaytimeHours(179_999L))
        assertEquals("0.1h", formatPlaytimeHours(180_000L))
        assertEquals("1h", formatPlaytimeHours(3_420_000L))
        assertEquals("2562047788015.2h", formatPlaytimeHours(Long.MAX_VALUE))
    }

    @Test
    fun compactMinutesSwitchToHoursAtSixtyMinutes() {
        val fmtMin: (Int) -> String = { "$it 分钟" }
        assertEquals("0 分钟", formatCompactPlaytimeMinutes(-10, fmtMin))
        assertEquals("0 分钟", formatCompactPlaytimeMinutes(0, fmtMin))
        assertEquals("45 分钟", formatCompactPlaytimeMinutes(45, fmtMin))
        assertEquals("59 分钟", formatCompactPlaytimeMinutes(59, fmtMin))
        assertEquals("1h", formatCompactPlaytimeMinutes(60, fmtMin))
        assertEquals("1.5h", formatCompactPlaytimeMinutes(90, fmtMin))
        assertEquals("15h", formatCompactPlaytimeMinutes(900, fmtMin))
        assertEquals("35791394.1h", formatCompactPlaytimeMinutes(Int.MAX_VALUE, fmtMin))
    }

    @Test
    fun exactAndWithTotalMinutesAvoidDuplicateUnitsBelowSixty() {
        val fmtMin: (Int) -> String = { "$it 分钟" }
        val fmtHr: (Int) -> String = { "$it 小时" }
        val fmtHrMin: (Int, Int) -> String = { h, m -> "$h 小时 $m 分钟" }
        val fmtTotal: (String, Int) -> String = { exact, total -> "$exact（$total 分钟）" }

        assertEquals("0 分钟", formatExactPlaytimeMinutes(-5, fmtMin, fmtHr, fmtHrMin))
        assertEquals("45 分钟", formatExactPlaytimeMinutes(45, fmtMin, fmtHr, fmtHrMin))
        assertEquals("1 小时", formatExactPlaytimeMinutes(60, fmtMin, fmtHr, fmtHrMin))
        assertEquals("1 小时 30 分钟", formatExactPlaytimeMinutes(90, fmtMin, fmtHr, fmtHrMin))
        assertEquals("15 小时", formatExactPlaytimeMinutes(900, fmtMin, fmtHr, fmtHrMin))
        assertEquals("35791394 小时 7 分钟", formatExactPlaytimeMinutes(Int.MAX_VALUE, fmtMin, fmtHr, fmtHrMin))

        // 不足 60 分钟省略重复括号，>= 60 分钟附带总分钟数
        assertEquals("0 分钟", formatPlaytimeMinutesWithTotal(0, fmtMin, fmtHr, fmtHrMin, fmtTotal))
        assertEquals("45 分钟", formatPlaytimeMinutesWithTotal(45, fmtMin, fmtHr, fmtHrMin, fmtTotal))
        assertEquals("59 分钟", formatPlaytimeMinutesWithTotal(59, fmtMin, fmtHr, fmtHrMin, fmtTotal))
        assertEquals("1 小时（60 分钟）", formatPlaytimeMinutesWithTotal(60, fmtMin, fmtHr, fmtHrMin, fmtTotal))
        assertEquals("1 小时 30 分钟（90 分钟）", formatPlaytimeMinutesWithTotal(90, fmtMin, fmtHr, fmtHrMin, fmtTotal))
        assertEquals("1000 小时（60000 分钟）", formatPlaytimeMinutesWithTotal(60_000, fmtMin, fmtHr, fmtHrMin, fmtTotal))
    }
}
