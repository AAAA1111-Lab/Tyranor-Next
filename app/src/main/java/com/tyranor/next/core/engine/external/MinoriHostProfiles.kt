package com.tyranor.next.core.engine.external

import com.tyranor.next.core.game.scan.EthornellArchiveProbe
import com.tyranor.next.core.game.scan.MinoriPazProbe
import java.io.File
import java.util.Locale

/**
 * Minori 外置宿主当前支持的作品 profile 注册表。
 *
 * 与扫描层的通用 Minori（PAZ）引擎识别分离：扫描层识别所有 Minori 作品，
 * 启动前由此处做结构化校验决定对应的 `PROFILE`；宿主未来新增支持作品时，
 * 只需在 [PROFILES] 中追加一条 [ProfileRule]。
 */
internal object MinoriHostProfiles {
    data class ProfileRule(
        val profileId: String,
        val requiredArchives: Set<String>,
        val scriptArchivePrefixes: Set<String>,
    )

    val PROFILES: List<ProfileRule> = listOf(
        ProfileRule(
            profileId = MinoriHostContract.PROFILE_EDEN,
            requiredArchives = setOf(
                "scr.paz",
                "bg.paz",
                "sys.paz",
                "bgm.paz",
                "voice.paz",
                "se.paz",
                "mov.paz",
            ),
            scriptArchivePrefixes = setOf(
                "eden_main",
                "eden_PlusMosaic",
            ),
        ),
    )

    fun resolveSupportedProfile(gameDir: File): String? {
        if (!gameDir.isDirectory) return null
        val rootFiles = gameDir.listFiles()?.filter { it.isFile }.orEmpty()
        if (rootFiles.isEmpty()) return null
        val filesByLowerName = rootFiles.groupBy { it.name.lowercase(Locale.ROOT) }
        val scrFiles = filesByLowerName[MinoriPazProbe.SCRIPT_ARCHIVE_NAME].orEmpty()
        if (scrFiles.isEmpty()) return null

        val scrPrefixes = scrFiles.mapNotNull { file ->
            val head = readPazHead(file)
            val size = file.length().takeIf { it > 0L }
            MinoriPazProbe.parseV1Header(head, size, headBufferLimit = MinoriPazProbe.PAZ_V1_HEADER_LEN)?.prefix
        }.toSet()
        if (scrPrefixes.isEmpty()) return null

        return PROFILES.firstOrNull { rule ->
            rule.requiredArchives.all { it in filesByLowerName } &&
                scrPrefixes.any { it in rule.scriptArchivePrefixes }
        }?.profileId
    }

    private fun readPazHead(file: File): ByteArray? =
        runCatching {
            file.inputStream().use { input ->
                EthornellArchiveProbe.readHead(input, MinoriPazProbe.PAZ_V1_HEADER_LEN)
            }
        }.getOrNull()
}
