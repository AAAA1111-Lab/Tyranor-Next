package com.tyranor.next.core.settings

import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.util.Locale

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
        const val MAX_RESOURCE_FILE_BYTES = 32L * 1024L * 1024L
        private const val SYSTEM_DATA_HEADER_LEN = 28
        private val SYSTEM_DATA_TAG = byteArrayOf(0x4e, 0x4d, 0x32, 0xfd.toByte())
        private val SYSTEM_DATA_SIGNATURE = "IMOSYSDATA12".toByteArray(Charsets.US_ASCII)

        val Defaults = QlieSettings(
            externalSaveRedirect = true,
            unlockGalleryLogs = false,
            pcSystemDataFile = "",
            audio = true,
            floatingControls = true,
            fontFile = "",
        )

        /**
         * 校验并规范化 QLIE 共享存储资源文件路径（自定义字体 / PC 版 `SystemData.dat`）：
         * 须位于 `/storage/` 共享存储（排除卷根与 `Android/data`/`Android/obb`）、无控制字符与 `.`/`..`。
         */
        fun normalizePath(raw: String?): String {
            if (raw == null) return ""
            if (raw.any { it == '\u0000' || it.isISOControl() }) return ""
            val trimmed = raw.trim(' ')
            if (trimmed.isEmpty() || trimmed.length > MAX_PATH_LENGTH) return ""
            if (!isAllowedSharedStoragePath(trimmed)) return ""
            return trimmed
        }

        internal fun isAllowedSharedStoragePath(path: String): Boolean {
            if (!path.startsWith("/storage/")) return false
            val segments = path.split('/', '\\')
            if (segments.any { it == "." || it == ".." }) return false
            val normalizedSegments = segments.filter { it.isNotEmpty() }.map { it.lowercase(Locale.ROOT) }
            if (normalizedSegments.size < 3 || normalizedSegments[0] != "storage") return false
            if (normalizedSegments.size == 3 &&
                ((normalizedSegments[1] == "emulated" && normalizedSegments[2].all(Char::isDigit)) ||
                    (normalizedSegments[1] == "self" && normalizedSegments[2] == "primary"))
            ) {
                return false
            }
            for (i in 0 until normalizedSegments.size - 1) {
                if (normalizedSegments[i] == "android" &&
                    (normalizedSegments[i + 1] == "data" || normalizedSegments[i + 1] == "obb")
                ) {
                    return false
                }
            }
            return true
        }

        /**
         * 校验共享存储中的自定义字体文件（SFNT/TTC 魔数、≤ 32 MiB）并返回规范化路径；
         * 与宿主 `QlieFontStore` 保持同一门槛，避免选择无效文件后启动时被宿主静默回退。
         */
        fun validateFontFile(rawPath: String?): String? =
            validateSharedStorageFile(rawPath, minBytes = 1L, headerLen = 4) { head ->
                isSupportedFontHeader(head)
            }

        /**
         * 校验共享存储中的 PC 版 `SystemData.dat`（`IMOSYSDATA12` 封包头、28 B..32 MiB）并返回规范化路径；
         * 与宿主 `QlieOverlayStore` 对齐。
         */
        fun validateSystemDataFile(rawPath: String?): String? =
            validateSharedStorageFile(rawPath, minBytes = SYSTEM_DATA_HEADER_LEN.toLong(), headerLen = SYSTEM_DATA_HEADER_LEN) { head ->
                isNativeSystemDataHeader(head)
            }

        private fun validateSharedStorageFile(
            rawPath: String?,
            minBytes: Long,
            headerLen: Int,
            checkHeader: (ByteArray) -> Boolean,
        ): String? {
            val normalized = normalizePath(rawPath)
            if (normalized.isEmpty()) return null
            val canonical = try {
                File(normalized).canonicalFile
            } catch (_: IOException) {
                return null
            } catch (_: SecurityException) {
                return null
            }
            val canonicalPath = normalizePath(canonical.path)
            if (canonicalPath.isEmpty()) return null
            val readable = try {
                canonical.isFile && canonical.canRead()
            } catch (_: SecurityException) {
                return null
            }
            if (!readable) return null
            val size = try {
                canonical.length()
            } catch (_: SecurityException) {
                return null
            }
            if (size < minBytes || size > MAX_RESOURCE_FILE_BYTES) return null
            val head = readFileHeader(canonical, headerLen) ?: return null
            return if (checkHeader(head)) canonicalPath else null
        }

        internal fun isNativeSystemDataHeader(head: ByteArray, length: Int = head.size): Boolean {
            if (length < SYSTEM_DATA_HEADER_LEN || head.size < SYSTEM_DATA_HEADER_LEN) return false
            for (i in SYSTEM_DATA_TAG.indices) {
                if (head[i] != SYSTEM_DATA_TAG[i]) return false
            }
            var sigEnd = 12
            while (sigEnd < SYSTEM_DATA_HEADER_LEN && head[sigEnd] != 0.toByte()) sigEnd++
            if (sigEnd - 12 != SYSTEM_DATA_SIGNATURE.size) return false
            for (i in SYSTEM_DATA_SIGNATURE.indices) {
                if (head[12 + i] != SYSTEM_DATA_SIGNATURE[i]) return false
            }
            return true
        }

        internal fun isSupportedFontHeader(head: ByteArray): Boolean {
            if (head.size < 4) return false
            if (head[0].toInt() == 0 && head[1].toInt() == 1 && head[2].toInt() == 0 && head[3].toInt() == 0) return true
            val tag = String(head, 0, 4, Charsets.ISO_8859_1)
            return tag == "true" || tag == "OTTO" || tag == "ttcf"
        }

        private fun readFileHeader(file: File, count: Int): ByteArray? = try {
            val head = ByteArray(count)
            FileInputStream(file).use { stream ->
                var offset = 0
                while (offset < count) {
                    val n = stream.read(head, offset, count - offset)
                    if (n < 0) break
                    offset += n
                }
                if (offset < count) null else head
            }
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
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
