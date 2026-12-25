package com.tyranor.next.ui.common

import android.content.Context
import com.tyranor.next.R
import com.tyranor.next.core.i18n.AppLocaleController

/** Format a positive duration for compact labels, with at least one minute below an hour. */
internal inline fun formatCompactPlaytime(millis: Long, formatMinutes: (Int) -> String): String {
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

/** 紧凑时长展示：不足 1 小时按分钟显示，≥ 1 小时复用全应用小时格式（如 `12h`、`12.5h`）。 */
internal fun formatPlaytimeMinutesCompact(context: Context, minutes: Int): String {
    val safe = minutes.coerceAtLeast(0)
    return if (safe < 60) {
        AppLocaleController.wrap(context).getString(R.string.game_shelf_minutes, safe)
    } else {
        formatPlaytimeHours(safe.toLong() * 60_000L)
    }
}

/** 精确时长展示：按本地化「X 小时 Y 分钟」折算，用于时长编辑弹窗实时预览。 */
internal fun formatPlaytimeMinutesExact(context: Context, minutes: Int): String {
    val safe = minutes.coerceAtLeast(0)
    val wrapped = AppLocaleController.wrap(context)
    val hours = safe / 60
    val remMinutes = safe % 60
    return when {
        hours == 0 -> wrapped.getString(R.string.game_shelf_minutes, remMinutes)
        remMinutes == 0 -> wrapped.getString(R.string.game_playtime_hours_exact, hours)
        else -> wrapped.getString(R.string.game_playtime_hours_minutes_exact, hours, remMinutes)
    }
}
