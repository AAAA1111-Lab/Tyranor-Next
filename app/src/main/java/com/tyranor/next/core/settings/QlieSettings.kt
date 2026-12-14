package com.tyranor.next.core.settings

import org.json.JSONException
import org.json.JSONObject

/**
 * QLIE 外置宿主（CrySirror QLIE 宿主 APK）的引擎设置，协议见 `docs/QLIE宿主启动协议.md`。
 *
 * 字段为 null 时表示单游戏覆盖场景下跟随全局配置；全局页保存后各项均有明确取值。
 * 触控/模拟鼠标与虚拟手柄开关在开启「显示悬浮球」（`floatingControls`）后于局内悬浮球面板切换。
 */
data class QlieSettings(
    val externalSaveRedirect: Boolean? = null,
    val unlockGalleryLogs: Boolean? = null,
    val pcSystemDataFile: String? = null,
    val audio: Boolean? = null,
    val floatingControls: Boolean? = null,
    val fontFile: String? = null,
) {
    fun withFallback(fallback: QlieSettings): QlieSettings = QlieSettings(
        externalSaveRedirect = externalSaveRedirect ?: fallback.externalSaveRedirect,
        unlockGalleryLogs = unlockGalleryLogs ?: fallback.unlockGalleryLogs,
        pcSystemDataFile = pcSystemDataFile ?: fallback.pcSystemDataFile,
        audio = audio ?: fallback.audio,
        floatingControls = floatingControls ?: fallback.floatingControls,
        fontFile = fontFile ?: fallback.fontFile,
    )

    /** 仅在开启「临时解锁鉴赏」时返回规范化后的 PC 版 `SystemData.dat` 路径，否则返回空串。 */
    fun effectivePcSystemDataFile(): String =
        if (unlockGalleryLogs == true) normalizePath(pcSystemDataFile) else ""

    /** null 字段不写入键（`JSONObject.put` 对 null 值即删键）。 */
    fun toJson(): JSONObject = JSONObject()
        .put("externalSaveRedirect", externalSaveRedirect)
        .put("unlockGalleryLogs", unlockGalleryLogs)
        .put("pcSystemDataFile", pcSystemDataFile?.let(::normalizePath))
        .put("audio", audio)
        .put("floatingControls", floatingControls)
        .put("fontFile", fontFile?.let(::normalizePath))

    /** 构造下发给外置宿主的规范化 JSON：关闭临时解锁鉴赏时不携带 `pcSystemDataFile`。 */
    fun toLaunchJson(): JSONObject {
        val resolved = withFallback(Defaults)
        return JSONObject()
            .put("externalSaveRedirect", resolved.externalSaveRedirect == true)
            .put("unlockGalleryLogs", resolved.unlockGalleryLogs == true)
            .put("pcSystemDataFile", resolved.effectivePcSystemDataFile())
            .put("audio", resolved.audio != false)
            .put("floatingControls", resolved.floatingControls != false)
            .put("fontFile", normalizePath(resolved.fontFile))
    }

    companion object {
        const val MAX_PATH_LENGTH = 4096

        val Defaults = QlieSettings(
            externalSaveRedirect = true,
            unlockGalleryLogs = false,
            pcSystemDataFile = "",
            audio = true,
            floatingControls = true,
            fontFile = "",
        )

        fun normalizePath(raw: String?): String {
            if (raw == null) return ""
            if (raw.any { it == '\u0000' || it.isISOControl() }) return ""
            val trimmed = raw.trim(' ')
            if (trimmed.isEmpty() || trimmed.length > MAX_PATH_LENGTH) return ""
            val segments = trimmed.split('/', '\\')
            if (segments.any { it == "." || it == ".." }) return ""
            return trimmed
        }

        internal fun fromStoredJson(raw: String?): QlieSettings = try {
            fromJson(raw?.let(::JSONObject))
        } catch (_: JSONException) {
            QlieSettings()
        }

        internal fun fromJson(json: JSONObject?): QlieSettings {
            if (json == null) return QlieSettings()
            val rawSystemData = json.opt("pcSystemDataFile") as? String
            val rawFont = json.opt("fontFile") as? String
            return QlieSettings(
                externalSaveRedirect = json.opt("externalSaveRedirect") as? Boolean,
                unlockGalleryLogs = json.opt("unlockGalleryLogs") as? Boolean,
                pcSystemDataFile = rawSystemData?.let(::normalizePath),
                audio = json.opt("audio") as? Boolean,
                floatingControls = json.opt("floatingControls") as? Boolean,
                fontFile = rawFont?.let(::normalizePath),
            )
        }
    }
}
