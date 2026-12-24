package com.tyranor.next.core.game.scan

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.Locale

/**
 * AI5WIN（elf AI5 引擎）目录识别与 ai5-sdl2 `--game` 档案推断。
 *
 * 指纹同步自 ai5-sdl2 `src/main.c`：根目录优先按 AI5ENG.INI → AI5WIN.INI → syuusaku.ini → aiwin.ini
 * 读取配置，并由 `TITLE`（必要时按 Shift_JIS / CP932 解码）映射到 release 宿主实现了运行档案的 `--game` 值。
 */
internal object Ai5WinGameCatalog {
    /** ai5-sdl2 查找配置文件的顺序（优先级从高到低）。 */
    private val INI_PRIORITY = listOf("ai5eng.ini", "ai5win.ini", "syuusaku.ini", "aiwin.ini")
    private val AI5_EXE_NAME = Regex("""^(?:ai5win|ai5eng|ai5chs|syuusaku|aiwin).*\.exe$""")
    private val ARCHIVE_EXTENSIONS = listOf(".arc", ".awd")

    /** `--game` 中当前 release 宿主有运行档案实现的取值（见 ai5-sdl2 main.c 的 `set_game` 分支）。 */
    val SUPPORTED_PROFILES: Set<String> = setOf(
        "aishimai", "doukyuusei", "doukyuusei2", "isaku", "kakyuusei", "shuusaku", "yuno", "yuno-eng",
    )

    /** 识别 ai5-sdl2 会读取的根目录配置文件名，返回优先级序号（越小越优先）；非配置文件返回 null。 */
    fun iniRank(lowerName: String): Int? = INI_PRIORITY.indexOf(lowerName).takeIf { it >= 0 }

    /** 与 AI5 配置同目录出现的封包 / 可执行文件 / 启动剧本佐证。 */
    fun isCompanionFile(lowerName: String): Boolean =
        ARCHIVE_EXTENSIONS.any(lowerName::endsWith) || lowerName == "start.mes" || AI5_EXE_NAME.matches(lowerName)

    /**
     * 由优先级最高的配置文件名与内容推断 `--game` 档案；无法确定时返回 null，
     * 启动 Intent 不下发 `GAME`，由宿主按配置标题自行识别。
     */
    fun profileFor(iniName: String, head: ByteArray?): String? {
        val title = parseTitle(head)
        if (title != null) return profileForTitle(title)?.takeIf { it in SUPPORTED_PROFILES }
        return when (iniName.lowercase(Locale.ROOT)) {
            "ai5eng.ini" -> "yuno-eng"
            "syuusaku.ini", "aiwin.ini" -> "shuusaku"
            else -> null
        }
    }

    internal fun profileForTitle(rawTitle: String): String? {
        val normalized = normalizeTitle(rawTitle)
        TITLE_PROFILES.entries.firstOrNull { normalizeTitle(it.key) == normalized }?.let { return it.value }
        if (normalized.contains("YU-NO", ignoreCase = true)) {
            return if (normalized.contains("Girl that Chants Love", ignoreCase = true)) "yuno-eng" else "yuno"
        }
        return null
    }

    private fun normalizeTitle(title: String): String =
        title.trim().replace('～', '~').replace('〜', '~').replace('\u00a0', ' ')

    /**
     * 从 INI 头部 `[CONFIG]` 节提取 `TITLE=` 值；与 ai5-sdl2 的 inih 回调一致，
     * 只认 `[CONFIG]` 节内的 TITLE，多个 TITLE 取最后一个；UTF-8 非法时依次尝试 CP932 / Shift_JIS。
     * 返回 null 表示 `[CONFIG]` 中没有 TITLE 键；空字符串表示键存在但值为空。
     */
    internal fun parseTitle(head: ByteArray?): String? {
        if (head == null || head.isEmpty()) return null
        // 跳过 UTF-8 BOM 后再按 ISO_8859_1 一行行读（每字节一一映射，便于之后还原原始字节）。
        val offset = if (head.size >= 3 && head[0] == 0xEF.toByte() && head[1] == 0xBB.toByte() && head[2] == 0xBF.toByte()) 3 else 0
        val text = String(head, offset, head.size - offset, Charsets.ISO_8859_1)
        var section: String? = null
        var titleBytes: ByteArray? = null
        for (raw in text.lineSequence()) {
            val line = raw.trimStart(' ', '\t').trimEnd('\r')
            if (line.isEmpty() || line.startsWith(';') || line.startsWith('#')) continue
            if (line.startsWith('[')) {
                val close = line.indexOf(']')
                if (close > 1) section = line.substring(1, close).trim()
                continue
            }
            if (!section.equals("CONFIG", ignoreCase = true)) continue
            val equals = line.indexOf('=')
            if (equals <= 0 || !line.substring(0, equals).trim().equals("TITLE", ignoreCase = true)) continue
            val rawValue = line.substring(equals + 1)
            titleBytes = trimAsciiSpaces(ByteArray(rawValue.length) { rawValue[it].code.toByte() })
        }
        val bytes = titleBytes ?: return null
        if (bytes.isEmpty()) return ""
        for (charset in TITLE_CHARSETS) {
            decodeStrict(bytes, charset)?.let { return it }
        }
        return String(bytes, Charsets.UTF_8).trim()
    }

    private fun trimAsciiSpaces(bytes: ByteArray): ByteArray {
        var start = 0
        var end = bytes.size
        while (start < end && (bytes[start] == 0x20.toByte() || bytes[start] == 0x09.toByte())) start++
        while (end > start && (bytes[end - 1] == 0x20.toByte() || bytes[end - 1] == 0x09.toByte())) end--
        return bytes.copyOfRange(start, end)
    }

    private fun decodeStrict(bytes: ByteArray, charset: Charset): String? = try {
        charset.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
            .trim()
    } catch (_: CharacterCodingException) {
        null
    }

    private val TITLE_CHARSETS: List<Charset> = listOfNotNull(
        Charsets.UTF_8,
        runCatching { Charset.forName("windows-31j") }.getOrNull(),
        runCatching { Charset.forName("Shift_JIS") }.getOrNull(),
    ).distinct()

    /** 与 ai5-sdl2 `set_game_from_config` 对应的受支持标题表（键在比较前做波浪线归一化）。 */
    private val TITLE_PROFILES: Map<String, String> = mapOf(
        "～この世の果てで恋を唄う少女～" to "yuno",
        "この世の果てで恋を唄う少女YU-NO" to "yuno",
        "YU-NO - The Girl that Chants Love at the Edge of the World" to "yuno-eng",
        "遺作９８" to "isaku",
        "Isaku98" to "isaku",
        "臭作" to "shuusaku",
        "同級生２" to "doukyuusei2",
        "下級生" to "kakyuusei",
        "DOUKYUSEI" to "doukyuusei",
        "AISHIMAI" to "aishimai",
        "愛姉妹 ～二人の果実～" to "aishimai",
    )
}
