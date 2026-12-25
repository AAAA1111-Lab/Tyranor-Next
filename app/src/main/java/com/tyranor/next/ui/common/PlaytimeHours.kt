package com.tyranor.next.ui.common

import android.content.Context
import com.tyranor.next.R
import com.tyranor.next.core.i18n.AppLocaleController

/** Format a duration for compact labels; non-positive returns 0, positive below an hour clamps to 1 minute. */
internal inline fun formatCompactPlaytime(millis: Long, formatMinutes: (Int) -> String): String {
    if (millis <= 0L) return formatMinutes(0)
    val minutes = millis / 60_000L
    return if (minutes < 60L) {
        formatMinutes(minutes.coerceAtLeast(1L).toInt())
    } else {
        formatPlaytimeHours(millis)
    }
}

/** Round to tenths of an hour without floating-point error or overflowing a millisecond value. */
internal fun formatPlaytimeHours(millis: Long): String {
    val positive = millis.coerceAtLeast(0L)
    val tenths = positive / 360_000L + if (positive % 360_000L >= 180_000L) 1L else 0L
    val hours = tenths / 10L
    val fraction = tenths % 10L
    return if (fraction == 0L) "${hours}h" else "$hours.${fraction}h"
}

/** 纯映射（JVM 可测）：紧凑分钟格式化，不足 1 小时按分钟展示，≥ 1 小时复用小时格式。 */
internal inline fun formatCompactPlaytimeMinutes(
    minutes: Int,
    formatMinutes: (Int) -> String,
): String {
    val safe = minutes.coerceAtLeast(0)
    return if (safe < 60) {
        formatMinutes(safe)
    } else {
        formatPlaytimeHours(safe.toLong() * 60_000L)
    }
}

/** 紧凑时长展示：不足 1 小时按分钟显示，≥ 1 小时复用全应用小时格式（如 `12h`、`12.5h`）。 */
internal fun formatPlaytimeMinutesCompact(context: Context, minutes: Int): String {
    val wrapped = AppLocaleController.wrap(context)
    return formatCompactPlaytimeMinutes(minutes) { value ->
        wrapped.getString(R.string.game_shelf_minutes, value)
    }
}

/** 纯映射（JVM 可测）：精确时长折算（不足 1 小时仅分钟、整小时仅小时、其余小时+分钟）。 */
internal inline fun formatExactPlaytimeMinutes(
    minutes: Int,
    formatMinutes: (Int) -> String,
    formatHours: (Int) -> String,
    formatHoursMinutes: (Int, Int) -> String,
): String {
    val safe = minutes.coerceAtLeast(0)
    val hours = safe / 60
    val remMinutes = safe % 60
    return when {
        hours == 0 -> formatMinutes(remMinutes)
        remMinutes == 0 -> formatHours(hours)
        else -> formatHoursMinutes(hours, remMinutes)
    }
}

/** 精确时长展示：按本地化「X 小时 Y 分钟」折算，用于时长编辑弹窗实时预览。 */
internal fun formatPlaytimeMinutesExact(context: Context, minutes: Int): String {
    val wrapped = AppLocaleController.wrap(context)
    return formatExactPlaytimeMinutes(
        minutes = minutes,
        formatMinutes = { rem -> wrapped.getString(R.string.game_shelf_minutes, rem) },
        formatHours = { hours -> wrapped.getString(R.string.game_playtime_hours_exact, hours) },
        formatHoursMinutes = { hours, rem ->
            wrapped.getString(R.string.game_playtime_hours_minutes_exact, hours, rem)
        },
    )
}

/**
 * 纯映射（JVM 可测）：精确时长附带总分钟说明。
 * 不足 60 分钟直接返回分钟文案（避免出现 `45 分钟（45 分钟）` 重复拼接）；
 * ≥ 60 分钟再附加总分钟数（如 `15 小时（900 分钟）`）。
 */
internal inline fun formatPlaytimeMinutesWithTotal(
    minutes: Int,
    formatMinutes: (Int) -> String,
    formatHours: (Int) -> String,
    formatHoursMinutes: (Int, Int) -> String,
    formatWithTotal: (String, Int) -> String,
): String {
    val safe = minutes.coerceAtLeast(0)
    val exact = formatExactPlaytimeMinutes(safe, formatMinutes, formatHours, formatHoursMinutes)
    return if (safe < 60) exact else formatWithTotal(exact, safe)
}

/** 精确时长（≥ 60 分钟时附带括号内总分钟数，不足 60 分钟省略重复括号）。 */
internal fun formatPlaytimeMinutesWithTotal(context: Context, minutes: Int): String {
    val wrapped = AppLocaleController.wrap(context)
    return formatPlaytimeMinutesWithTotal(
        minutes = minutes,
        formatMinutes = { rem -> wrapped.getString(R.string.game_shelf_minutes, rem) },
        formatHours = { hours -> wrapped.getString(R.string.game_playtime_hours_exact, hours) },
        formatHoursMinutes = { hours, rem ->
            wrapped.getString(R.string.game_playtime_hours_minutes_exact, hours, rem)
        },
        formatWithTotal = { exact, total ->
            wrapped.getString(R.string.game_playtime_fill_local_summary, exact, total)
        },
    )
}
