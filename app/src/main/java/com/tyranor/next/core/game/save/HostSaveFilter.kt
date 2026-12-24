package com.tyranor.next.core.game.save

import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.engine.external.ShiinaRioHostContract
import java.io.File
import java.util.Locale

/**
 * 外置宿主存档目录的范围规则：按相对位置和文件名判断哪些是宿主写的存档。
 *
 * 列表、导出、同步、导入核对、清空和移回都用同一份规则，因此主 App 导出的包一定能导回；不认识的文件
 * 不进备份，导入和清空时留在原处。宿主新增存档文件时须同步更新这里。
 *
 * 作为排除规则使用（返回 true 表示不是存档）。只有文件名时只能判断宿主自用文件，遍历目录须用 [skips] 与 [inside]。
 */
internal class HostSaveFilter private constructor(
    private val hostEntry: (String) -> Boolean,
    private val kept: (String) -> Boolean,
    private val prefix: String,
    private val accepts: (path: String, directory: Boolean) -> Boolean,
) : (String) -> Boolean {
    override fun invoke(name: String): Boolean = isHostEntry(name)

    /** 宿主自用文件、冲突副本和临时文件：允许出现在包里，但不会导入。 */
    fun isHostEntry(name: String): Boolean = isTransient(name) || hostEntry(name)

    fun skips(file: File): Boolean = !kept(file.name) &&
        (isHostEntry(file.name) || !accepts(prefix + file.name, file.isDirectory))

    fun inside(directory: String) = HostSaveFilter(hostEntry, kept, "$prefix$directory/", accepts)

    /** 只选出需要从备份移回的文件：事务标记和半成品除外。 */
    fun recoverable() = HostSaveFilter(hostEntry, ::isTransient, prefix, accepts)

    companion object {
        private val MINORI_SAVE = Regex(
            """(eden(PM)?\d{4}|quicksave)\.(sav|png)|system\.dat|readflags\.bin|(cgseen|settings|quickbar)\.tsv""",
            RegexOption.IGNORE_CASE,
        )

        /** 这些名称不会是 ShiinaRio 的方案目录。 */
        private val SHIINARIO_RESERVED =
            setOf("savedata", ShiinaRioHostContract.SAVE_HOST_DIRECTORY.lowercase(Locale.ROOT), "mages", "minori")
        private val SHIINARIO_WRAPPERS = setOf("scn", ".tyranor", "openshiina")

        fun isShiinaRioReserved(name: String): Boolean = name.lowercase(Locale.ROOT) in SHIINARIO_RESERVED

        fun of(engine: EngineType, profile: String): HostSaveFilter? = when (engine) {
            EngineType.IMPACTO -> {
                val known = impactoSaves(profile)
                filter(GameSaveManager.Companion::isImpactoHostEntry) { path, directory ->
                    val lower = path.lowercase(Locale.ROOT)
                    when {
                        known == null -> if (directory) lower == "jpn" else '/' !in lower.removePrefix("jpn/")
                        directory -> known.any { it.startsWith("$lower/") }
                        else -> lower in known
                    }
                }
            }
            EngineType.MINORI -> filter(GameSaveManager.Companion::isMinoriHostEntry) { path, directory ->
                !directory && MINORI_SAVE.matches(path)
            }
            // 方案目录名由宿主决定，只能确认存档都在某个方案目录里。
            EngineType.SHIINARIO -> filter(GameSaveManager.Companion::isShiinaRioHostEntry) { path, directory ->
                '/' in path || (directory && !isShiinaRioReserved(path) && path !in SHIINARIO_WRAPPERS)
            }
            else -> null
        }

        private fun filter(hostEntry: (String) -> Boolean, accepts: (String, Boolean) -> Boolean) =
            HostSaveFilter(hostEntry, { false }, "", accepts)

        private fun isTransient(name: String): Boolean =
            name.equals(SaveImportTransaction.MARKER, ignoreCase = true) ||
                GameSaveManager.isTransientTmpName(name.lowercase(Locale.ROOT))

        /**
         * 与宿主各 profile 的 `savedata.lua` 对应；调试状态与存档同目录。
         * 宿主清单新增的 profile 在这里未知，返回 null，只核对目录结构。
         */
        private fun impactoSaves(profile: String): Set<String>? = when (profile) {
            "cclcc" -> setOf("jpn/savedata.dat", "jpn/debug-states.bin")
            "cclcc-switch" ->
                setOf("jpn/savedata_cc.dat", "jpn/systemdata_cc.dat", "jpn/mdata_cc.dat", "jpn/debug-states.bin")
            // 宿主的缩略图文件名就是 THUMNAIL。
            "chlcc" -> setOf("jpn/system.dat", "jpn/thumnail.dat", "jpn/debug-states.bin")
            "darling", "dash", "rne" -> setOf("jpn/system.dat", "jpn/debug-states.bin")
            "mo6tw", "mo6tw-pc", "mo6tw-pc-zhs", "mo6tw-pc-zht", "sg-pc", "sg0-pc" ->
                setOf("system.dat", "debug-states.bin")
            "chn-pc", "chn-pc-zhs" -> setOf("system", "debug-states.bin")
            else -> null
        }
    }
}

/** 普通规则只看文件名；[HostSaveFilter] 还看相对位置和类型。 */
internal fun ((String) -> Boolean).skips(file: File): Boolean =
    if (this is HostSaveFilter) skips(file) else this(file.name)

internal fun ((String) -> Boolean).inside(directory: File): (String) -> Boolean =
    if (this is HostSaveFilter) inside(directory.name) else this
