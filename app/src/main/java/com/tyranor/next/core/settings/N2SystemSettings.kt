package com.tyranor.next.core.settings

import org.json.JSONException
import org.json.JSONObject

/** 单游戏 null 表示跟随全局。只接受宿主 v1 支持的类型和值。 */
data class N2SystemSettings(
    val stretch: Boolean? = null,
    val fpsLimit: Int? = null,
    val swapConfirmCancel: Boolean? = null,
    val renderBackend: String? = null,
) {
    fun withFallback(fallback: N2SystemSettings) = N2SystemSettings(
        stretch = stretch ?: fallback.stretch,
        fpsLimit = fpsLimit?.takeIf { it in FPS } ?: fallback.fpsLimit,
        swapConfirmCancel = swapConfirmCancel ?: fallback.swapConfirmCancel,
        renderBackend = renderBackend?.takeIf { it in BACKENDS } ?: fallback.renderBackend,
    )

    fun toJson(): JSONObject = JSONObject()
        .put("stretch", stretch)
        .put("fpsLimit", fpsLimit?.takeIf { it in FPS })
        .put("swapConfirmCancel", swapConfirmCancel)
        .put("renderBackend", renderBackend?.takeIf { it in BACKENDS })

    companion object {
        val FPS = listOf(15, 30, 45, 60)
        const val AUTO = "auto"
        const val GLES = "gles"
        private val BACKENDS = setOf(AUTO, GLES)
        val Defaults = N2SystemSettings(false, 60, false, AUTO)

        internal fun fromStoredJson(raw: String?): N2SystemSettings = try {
            fromJson(raw?.let(::JSONObject))
        } catch (_: JSONException) {
            N2SystemSettings()
        }

        internal fun fromJson(json: JSONObject?) = N2SystemSettings(
            stretch = json?.opt("stretch") as? Boolean,
            fpsLimit = (json?.opt("fpsLimit") as? Int)?.takeIf { it in FPS },
            swapConfirmCancel = json?.opt("swapConfirmCancel") as? Boolean,
            renderBackend = (json?.opt("renderBackend") as? String)?.takeIf { it in BACKENDS },
        )
    }
}
