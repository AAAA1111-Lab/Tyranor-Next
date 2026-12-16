package com.tyranor.next.core.settings

import android.content.pm.ActivityInfo

/**
 * 应用设置「播放器启动方向」三档：
 * - [AUTO]：自动（默认），启动前按显示或握持倾角判定单向横屏并在会话期锁定；
 * - [LANDSCAPE]：标准横屏，始终锁定 [ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE]（`0`）；
 * - [REVERSE_LANDSCAPE]：反向横屏，始终锁定 [ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE]（`8`）。
 */
enum class PlayerLaunchOrientation(
    val storageValue: String,
    val fixedActivityOrientation: Int?,
) {
    AUTO("auto", null),
    LANDSCAPE("landscape", ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE),
    REVERSE_LANDSCAPE("reverse_landscape", ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE),
    ;

    companion object {
        fun fromStorage(value: String?): PlayerLaunchOrientation =
            entries.firstOrNull { it.storageValue == value } ?: AUTO
    }
}
