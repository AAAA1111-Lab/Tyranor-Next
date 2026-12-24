package com.tyranor.next.core.game.scan

import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.engine.runtime.RuntimeModuleSnapshot
import com.tyranor.next.core.game.model.ScanGame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 重扫合并：手动添加的条目（PC 游戏 / 安卓应用）不参与扫描，重扫时必须保留；
 * 同 uri 被扫描命中则以扫描结果为准。
 */
class EngineScannerManualGameTest {

    private fun game(uri: String, engine: EngineType, title: String = uri) = ScanGame(
        title = title,
        uri = uri,
        engine = engine,
        launchTarget = "DIR",
    )

    @Test
    fun reclassifiedRuffleUsesNewEngineAliasEvenWhenAbsent() {
        val saved = game("/games/one", EngineType.RUFFLE).copy(externalModuleAlias = "internal.flash")
        val n2 = game(saved.uri, EngineType.N2SYSTEM).copy(externalModuleAlias = "internal.n2system")
        val merged = EngineScanner.mergeScannedGame(n2, saved, emptySet(), true)
        assertEquals(EngineType.N2SYSTEM, merged.engine)
        assertEquals("internal.n2system", merged.externalModuleAlias)
        val web = game(saved.uri, EngineType.WEB_OTHER)
        assertEquals(null, EngineScanner.mergeScannedGame(web, saved, emptySet(), true).externalModuleAlias)
    }

    @Test
    fun sameEngineKeepsSavedAliasOrFallsBackToScannedAlias() {
        val current = game("/games/one", EngineType.RUFFLE).copy(externalModuleAlias = "internal.flash")
        val saved = current.copy(externalModuleAlias = "custom.flash")
        assertEquals("custom.flash", EngineScanner.mergeScannedGame(current, saved, emptySet(), true).externalModuleAlias)
        val unbound = saved.copy(externalModuleAlias = null)
        assertEquals("internal.flash", EngineScanner.mergeScannedGame(current, unbound, emptySet(), true).externalModuleAlias)
    }

    @Test
    fun switchingBetweenSafAndFilePreservesHistoryAndDoesNotDuplicateGames() {
        val saf = "content://com.android.externalstorage.documents/tree/primary%3AGames/document/primary%3AGames%2FN2"
        val path = "/storage/emulated/0/Games/N2"
        val other = "content://other/document/primary%3AGames%2FN2"
        val key: (String) -> String = { if (it == saf) path else it }
        for ((old, current) in listOf(saf to path, path to saf)) {
            for (engine in listOf(EngineType.WEB_OTHER, EngineType.RUFFLE, EngineType.N2SYSTEM)) {
                val saved = listOf(game(old, engine))
                val history = EngineScanner.ScanHistory(saved, key)
                assertEquals(engine, history[current])
                assertEquals(null, history[other])
                val replacement = game(current, engine)
                val child = game("$path/child", EngineType.KIRIKIRI)
                assertEquals(listOf(child), history.additions(listOf(replacement, child)))
                assertEquals(
                    listOf(replacement),
                    EngineScanner.retainUnconfirmedN2Games(saved, listOf(replacement), listOf(old), emptySet(), key) {
                        error("already matched")
                    },
                )
            }
        }
    }

    @Test
    fun n2PathFallbackKeepsLibraryIdentityButUsesCurrentDetection() {
        val path = "/storage/emulated/0/Games/N2"
        val saf = "content://com.android.externalstorage.documents/tree/primary%3AGames/document/primary%3AGames%2FN2"
        for ((old, current) in listOf(saf to path, path to saf)) {
            val saved = game(old, EngineType.N2SYSTEM).copy(
                coverUri = "cover", vndbId = "v1", openTime = 123L, externalModuleAlias = "internal.n2system",
            )
            for (type in listOf(EngineType.N2SYSTEM, EngineType.MAJIRO)) {
                val found = game(current, type).copy(externalModuleAlias = "internal.majiro".takeIf { type == EngineType.MAJIRO })
                val merged = EngineScanner.mergeRescanResults(
                    listOf(saved), listOf(found, found.copy(uri = old)), RuntimeModuleSnapshot(emptyList()), emptySet(),
                ) { if (it == saf) path else it }.single()
                val again = EngineScanner.mergeRescanResults(
                    listOf(merged), listOf(found), RuntimeModuleSnapshot(emptyList()), emptySet(),
                ) { if (it == saf) path else it }.single()
                assertEquals(merged, again)
                assertEquals(old, merged.uri)
                assertEquals("cover", merged.coverUri)
                assertEquals("v1", merged.vndbId)
                assertEquals(123L, merged.openTime)
                assertEquals(type, merged.engine)
                assertEquals(if (type == EngineType.N2SYSTEM) "internal.n2system" else "internal.majiro", merged.externalModuleAlias)
            }
        }
    }

    @Test
    fun directoryFallbackDoesNotAdoptManualRecordsOrOtherSafTrees() {
        val scanned = game("/games/one", EngineType.N2SYSTEM)
        val manual = game("content://tree/manual", EngineType.PC)
        val modules = RuntimeModuleSnapshot(emptyList())
        val result = EngineScanner.mergeRescanResults(listOf(manual), listOf(scanned), modules, emptySet()) { scanned.uri }
        assertEquals(listOf(manual, scanned), result)
        val old = scanned.copy(uri = "content://tree/old", openTime = 12L)
        val fresh = scanned.copy(uri = "content://tree/new")
        val replaced = EngineScanner.mergeRescanResults(listOf(old), listOf(fresh), modules, emptySet()) { scanned.uri }
        assertEquals(listOf(fresh), replaced)
    }

    @Test
    fun magesLanguageChoiceFollowsTheSameDirectoryAsTheLibraryRecord() {
        val path = "/storage/emulated/0/Games/MO6"
        val saf = "content://com.android.externalstorage.documents/tree/primary%3AGames/document/primary%3AGames%2FMO6"
        val key: (String) -> String = { if (it == saf) path else it }
        val ja = "mo6tw-pc"
        val zh = "mo6tw-pc-zhs"
        val choices = EngineScanner.Detection(EngineType.IMPACTO, 95, ja, launchTargetChoices = listOf(ja, zh))
        for ((old, current) in listOf(saf to path, path to saf)) {
            val saved = game(old, EngineType.IMPACTO).copy(launchTarget = ja)
            val index = EngineScanner.SavedDirectoryIndex(listOf(saved), key)
            val target = index.find(current, directory = true)?.launchTarget
            assertEquals(ja, EngineScanner.selectLaunchTarget(choices, target, "zh-CN"))
            val remaining = choices.copy(launchTarget = zh, launchTargetChoices = listOf(zh))
            assertEquals(zh, EngineScanner.selectLaunchTarget(remaining, target, "ja"))
            val exact = saved.copy(uri = current, launchTarget = zh)
            assertEquals(exact, EngineScanner.SavedDirectoryIndex(listOf(exact, saved), key).find(current, true))
        }
    }

    @Test
    fun catalogChangesKeepOnlyExistingN2GamesUnderActiveRoots() {
        val n2 = game("/games/one", EngineType.N2SYSTEM)
        val other = game("/games/other", EngineType.MAJIRO)
        val removed = game("/games-old/two", EngineType.N2SYSTEM)
        val saved = listOf(n2, other, removed)
        val roots = listOf("/games")
        assertEquals(setOf(other.uri), EngineScanner.incrementalPruneUris(saved))
        assertEquals(listOf(n2), EngineScanner.retainUnconfirmedN2Games(saved, emptyList(), roots, emptySet()) { false })
        assertTrue(EngineScanner.retainUnconfirmedN2Games(saved, emptyList(), roots, emptySet()) { true }.isEmpty())
        val replacement = listOf(n2.copy(engine = EngineType.MAJIRO))
        assertEquals(replacement, EngineScanner.retainUnconfirmedN2Games(saved, replacement, roots, emptySet()) { false })
    }

    @Test
    fun keepsManualPcGamesMissingFromScan() {
        val manual = game("content://tree/pc1", EngineType.PC)
        val scanned = listOf(game("content://tree/krkr", EngineType.KIRIKIRI))

        val merged = EngineScanner.mergeScannedWithManual(listOf(manual, scanned[0].copy(engine = EngineType.KIRIKIRI)), scanned)

        assertTrue(merged.contains(manual))
        assertEquals(2, merged.size)
    }

    @Test
    fun keepsManualAndroidAppsMissingFromScan() {
        val androidApp = game("androidapp://com.example.game", EngineType.ANDROID_APP)
        val scanned = listOf(game("content://tree/krkr", EngineType.KIRIKIRI))

        val merged = EngineScanner.mergeScannedWithManual(listOf(androidApp, scanned[0]), scanned)

        assertTrue(merged.contains(androidApp))
        assertEquals(2, merged.size)
    }

    @Test
    fun keepsAndroidAppWhenEngineFieldCorrupted() {
        // engine 字段损坏回退 UNKNOWN 时，仍按 androidapp:// uri 前缀识别并保留
        val corrupted = game("androidapp://com.example.game", EngineType.UNKNOWN)

        val merged = EngineScanner.mergeScannedWithManual(listOf(corrupted), emptyList())

        assertTrue(merged.contains(corrupted))
    }

    @Test
    fun catSystemRescanDropsLegacyPcExecutableButKeepsCatSystemSelection() {
        val cs2 = game("content://tree/game", EngineType.CATSYSTEM2)
        val old = cs2.copy(engine = EngineType.PC, launchFile = "other.exe")
        val selected = cs2.copy(launchFile = "custom.bin")
        assertEquals(null, EngineScanner.mergeScannedGame(cs2, old, emptySet(), true).launchFile)
        assertEquals("custom.bin", EngineScanner.mergeScannedGame(cs2, selected, emptySet(), true).launchFile)
    }

    @Test
    fun scannedEntryWinsWhenSameUri() {
        val manual = game("content://tree/pc1", EngineType.PC, title = "旧标题")
        val scannedSameUri = game("content://tree/pc1", EngineType.KIRIKIRI, title = "扫描标题")

        val merged = EngineScanner.mergeScannedWithManual(listOf(manual), listOf(scannedSameUri))

        assertEquals(1, merged.size)
        assertEquals("扫描标题", merged.first().title)
    }

    @Test
    fun nonPcManualEntriesFollowScanResult() {
        // 非 PC 的历史条目（例如从扫描根移除后的残留）不在保护范围，按原语义由扫描结果重建
        val stale = game("content://tree/stale", EngineType.ONS)

        val merged = EngineScanner.mergeScannedWithManual(listOf(stale), emptyList())

        assertTrue(merged.isEmpty())
    }
}
