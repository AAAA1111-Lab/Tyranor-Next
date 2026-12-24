package com.tyranor.next.core.game.scan

import android.content.Context

/** 内置表同步自宿主 v0.1.0 的 engine/nitrosharp/profiles.json。与 MAGES. 共用清单格式，但独立缓存，只匹配文件。 */
internal object N2SystemGameCatalog {
    const val HOST_PACKAGE = "com.tyranor.next.n2system"

    private val builtIn = ImpactoGameCatalog.Rules(
        games = listOf(
            ImpactoGameCatalog.Game(
                profileId = "ch-noah",
                title = "CHAOS;HEAD NOAH",
                requiredEntries = setOf("nss/boot.nss", "cg.npa", "system.npa", "bgm.afs", "voice.afs"),
                excludedEntries = setOf("script.mpk"),
            ),
            ImpactoGameCatalog.Game(
                profileId = "muramasa",
                title = "Full Metal Daemon: Muramasa",
                requiredEntries = setOf("nss.npa", "cg.npa", "system.npa", "sound.npa", "voice.npa"),
                excludedEntries = setOf("bgm.afs", "script.mpk", "dx/mv_ex01.ngs", "nss-1.npa", "dx/DEMON_DEMO.ngs"),
            ),
            ImpactoGameCatalog.Game(
                profileId = "muramasa-jyanen",
                title = "Full Metal Daemon: Muramasa Jyanen-hen",
                requiredEntries = setOf("nss.npa", "cg.npa", "system.npa", "sound.npa", "voice.npa", "dx/mv_ex01.ngs"),
                excludedEntries = setOf("bgm.afs", "script.mpk", "nss-1.npa", "dx/DEMON_DEMO.ngs"),
            ),
            ImpactoGameCatalog.Game(
                profileId = "kikokugai-2002",
                title = "Kikokugai: The Cyber Slayer",
                requiredEntries = setOf("IMAGE.PK2", "KIKOKUGAI.exe", "SCRIPT.PK2", "SOUND.PK2"),
                excludedEntries = setOf("cg.npa"),
            ),
            ImpactoGameCatalog.Game(
                profileId = "kikokugai",
                title = "Kikokugai - The Cyber Slayer",
                requiredEntries = setOf(
                    "nss.npa", "nss-1.npa", "cg.npa", "cg-1.npa", "system.npa",
                    "sound.npa", "voice.npa", "dx/mv_pv.ngs",
                ),
                excludedEntries = setOf("bgm.afs", "script.mpk", "dx/DEMON_DEMO.ngs"),
            ),
            ImpactoGameCatalog.Game(
                profileId = "demonbane",
                title = "Demonbane",
                requiredEntries = setOf(
                    "nss.npa", "cg.npa", "system.npa", "sound.npa", "voice.npa",
                    "dx/DEMON_DEMO.ngs", "db_cn.exe",
                ),
                excludedEntries = setOf("bgm.afs", "script.mpk", "nss-1.npa"),
            ),
        ),
        unsupportedLayouts = emptyList(),
    )

    @Volatile
    var rules = builtIn
        private set

    fun refresh(context: Context): ImpactoGameCatalog.Rules {
        val snapshot = resolveRules(ImpactoHostProfiles.load(context, HOST_PACKAGE), rules)
        rules = snapshot
        return snapshot
    }

    // 完整替换，不与内置表合并，否则宿主移除的旧规则会继续命中。
    internal fun resolveRules(
        result: ImpactoHostProfiles.Load,
        previous: ImpactoGameCatalog.Rules,
    ): ImpactoGameCatalog.Rules = when (result) {
        is ImpactoHostProfiles.Load.Loaded -> result.rules
        ImpactoHostProfiles.Load.Unavailable -> builtIn
        ImpactoHostProfiles.Load.Failed -> previous
    }

    fun matches(files: Set<String>, snapshot: ImpactoGameCatalog.Rules = rules): Boolean =
        snapshot.games.any { game ->
            files.containsAll(game.requiredEntries) && game.excludedEntries.none { it in files }
        }

    /** 仅在精确规则和其他引擎均未命中时尝试；表外布局不推断具体作品。 */
    fun looksLikeUnverifiedGame(files: Set<String>): Boolean {
        fun has(path: String) = files.any { it.equals(path, ignoreCase = true) }
        return (has("nss.npa") || has("nss/boot.nss")) &&
            has("cg.npa") && has("system.npa") && !has("script.mpk")
    }
}
