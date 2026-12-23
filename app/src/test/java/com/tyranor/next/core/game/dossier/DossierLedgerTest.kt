package com.tyranor.next.core.game.dossier

import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.model.GameLocalizedTitle
import com.tyranor.next.core.game.model.GameTitleLanguage
import com.tyranor.next.core.game.model.GameTitles
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.game.storage.DossierAssignment
import com.tyranor.next.core.game.storage.GameDossierEntity
import com.tyranor.next.core.game.storage.GameKeys
import com.tyranor.next.core.game.storage.dossierDataKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DossierLedgerTest {
    private var nextId = 0
    private fun ids(): String = "id-${++nextId}"

    private fun game(uri: String, engine: EngineType = EngineType.KIRIKIRI, title: String = "Title") = ScanGame(
        title = title, uri = uri, engine = engine, launchTarget = "data.xp3",
    )

    private fun register(game: ScanGame, vararg existing: GameDossierEntity) =
        DossierLedger.register(listOf(game), existing.toList(), now = 10L, newId = ::ids)

    @Test
    fun sameGameKeepsItsIdAcrossRemovalAndReimport() {
        val original = register(game("/games/a")).single()
        val detached = DossierLedger.detach(
            original, game("/games/a").copy(vndbId = "v1", launchFile = "start.exe", openTime = 99L), now = 20L,
        )
        assertNull(detached.boundUri)
        assertEquals(20L, detached.detachedAt)

        val returned = register(game("/games/a"), detached).single()
        assertEquals(original.dossierId, returned.dossierId)
        assertEquals("/games/a", returned.boundUri)
        assertNull(returned.detachedAt)

        val restored = DossierLedger.restoreProfile(game("/games/a", title = "folder"), detached) { true }
        assertEquals("Title", restored.title)
        assertEquals("v1", restored.vndbId)
        assertEquals("start.exe", restored.launchFile)
        assertEquals(99L, restored.openTime)
    }

    @Test
    fun movedOrRenamedGameIsNeverMatchedAutomatically() {
        val detached = DossierLedger.detach(register(game("/games/a")).single(), game("/games/a"), now = 20L)
        val moved = register(game("/other/a"), detached).single()
        assertNotEquals(detached.dossierId, moved.dossierId)
        assertEquals(GameKeys.of("/other/a"), moved.keys)
    }

    @Test
    fun differentEngineAtTheSamePathGetsItsOwnKeysAndOnlyMovesSaves() {
        val detached = DossierLedger.detach(register(game("/games/a")).single(), game("/games/a"), now = 20L)
        val (released, claimed) = register(game("/games/a", EngineType.ONS), detached)

        // 旧档案的时长、设置、书笺、攻略原地不动，只是不再能按路径接回。
        assertEquals(detached.dossierId, released.dossierId)
        assertEquals(GameKeys.of("/games/a"), released.keys)
        assertNull(released.boundUri)
        assertNull(released.reattachUri)
        val moves = DossierMove.decode(released.pendingMoves)
        assertEquals(listOf(DossierStore.SAVES, DossierStore.SAVE_VERSIONS), moves.map { it.store })
        assertTrue(moves.all { it.from == "/games/a" && it.to == dossierDataKey(released.dossierId) && it.engine == "KIRIKIRI" })

        assertNotEquals(detached.dossierId, claimed.dossierId)
        assertEquals("/games/a", claimed.boundUri)
        assertEquals(GameKeys.of(dossierDataKey(claimed.dossierId)), claimed.keys)
        assertNull(claimed.pendingMoves)
    }

    @Test
    fun unlinkedDossierIsNotReattachedByItsOldPathAndItsDataStaysPrivate() {
        val row = register(game("/games/a")).single()
        val unlinked = row.copy(boundUri = null, reattachUri = null)
        assertFalse(DossierLedger.canReattach(unlinked, game("/games/a")))
        val fresh = register(game("/games/a"), unlinked).single()
        assertNotEquals(row.dossierId, fresh.dossierId)
        assertEquals(GameKeys.of(dossierDataKey(fresh.dossierId)), fresh.keys)
    }

    @Test
    fun assignmentMadeBeforeSavingIsKeptUnlessItWouldShareData() {
        val promised = DossierAssignment("promised", GameKeys.of("/games/a"))
        val row = DossierLedger.register(
            listOf(game("/games/a")), emptyList(), 10L, mapOf("/games/a" to promised), ::ids,
        ).single()
        assertEquals("promised", row.dossierId)
        assertEquals(promised.keys, row.keys)

        // 发布之后别的档案占了这些键：重新分配，不能两份档案共用。
        val owner = register(game("/games/a")).single().copy(boundUri = null)
        val reassigned = DossierLedger.register(
            listOf(game("/games/a")), listOf(owner), 10L, mapOf("/games/a" to promised), ::ids,
        ).single()
        assertNotEquals("promised", reassigned.dossierId)
        assertEquals(GameKeys.of(dossierDataKey(reassigned.dossierId)), reassigned.keys)
    }

    @Test
    fun registeredGamesAreLeftAlone() {
        val row = register(game("/games/a")).single()
        assertTrue(register(game("/games/a"), row).isEmpty())
    }

    @Test
    fun orphanedDataFromOlderVersionsGetsADetachedDossierOnlyOnce() {
        val known = register(game("/games/a")).single()
        val keys = listOf("/games/a", "/games/lost", "/games/lost", "", "dossier:id-9")
        val orphan = orphanDossiers(keys, listOf(known), 30L, { it.substringAfterLast('/') }, ::ids).single()
        assertEquals("lost", orphan.title)
        assertEquals(GameKeys.of("/games/lost"), orphan.keys)
        assertEquals("/games/lost", orphan.reattachUri)
        assertNull(orphan.boundUri)
        assertTrue(orphanDossiers(keys, listOf(known, orphan), 30L, { it }, ::ids).isEmpty())

        // 引擎未知的历史档案按原路径接回，但只有文件夹名，不覆盖扫描得到的标题。
        val returned = register(game("/games/lost", EngineType.ONS), orphan).single()
        assertEquals(orphan.dossierId, returned.dossierId)
        assertEquals("Title", DossierLedger.restoreProfile(game("/games/lost"), orphan) { true }.title)
        val placeholder = orphan.copy(titleSnapshot = GameTitles(legacy = "lost").encode())
        val scanned = game("/games/lost", title = "Confirmed")
        val restored = DossierLedger.restoreProfile(scanned, placeholder) { true }
        assertEquals("Confirmed", restored.titles.primary(restored.title, null))
        val edited = placeholder.copy(titleSnapshot = GameTitles(custom = "Mine", legacy = "lost").encode())
        assertEquals("Mine", DossierLedger.restoreProfile(scanned, edited) { true }.titles.custom)
        val disabledModule = placeholder.copy(runtimeModulePackage = "org.example.engine")
        assertEquals("lost", DossierLedger.restoreProfile(scanned, disabledModule) { true }.titles.legacy)
    }

    @Test
    fun coverMissingFromAppStorageFallsBackToTheScannedOne() {
        val row = register(game("/games/a").copy(coverUri = "file:///games/a/cover.png")).single()
        val scanned = game("/new/a").copy(coverUri = "file:///new/a/cover.png")
        assertEquals("file:///new/a/cover.png", DossierLedger.restoreProfile(scanned, row) { false }.coverUri)
    }

    @Test
    fun dataLeftUnderAPathNowUsedByAnotherGameIsNotAutoAttached() {
        val other = register(game("/games/a")).single().copy(
            playtimeKey = "/x", settingsKey = "/x", notesKey = "/x", guideKey = "/x",
        )
        val orphan = orphanDossiers(listOf("/games/a"), listOf(other), 30L, { it }, ::ids).single()
        assertNull(orphan.reattachUri)
        assertEquals(GameKeys.of("/games/a"), orphan.keys)
    }

    @Test
    fun offlineMirrorKeepsChosenVariantsAndRejectsStaleProfileComparisons() {
        val names = GameTitles(
            language = GameTitleLanguage.ENGLISH,
            localized = mapOf(GameTitleLanguage.ENGLISH to GameLocalizedTitle(
                "Chosen", "My edit", "nextmoe", alternatives = listOf("Alternative"),
            )),
        )
        val game = game("/games/title").copy(titles = names)
        val offline = DossierLedger.detach(register(game).single(), game, now = 11L)
        val restored = DossierBackupCodec.decode(DossierBackupCodec.encode(listOf(offline))).single().toModel()
        assertEquals(names, restored.titles)
        val edited = game.copy(titles = names.copy(language = GameTitleLanguage.ORIGINAL))
        assertFalse(sameDossierProfile(restored, edited))
        assertEquals(DossierPresence.CONFLICT, compareProfiles(restored, edited, { false }, { "title" }))
        assertEquals(DossierMatch.SAME_NAME, matchDossier(game("/new/Alternative", title = "Alternative"), restored) { it })
    }

    @Test
    fun mirrorKeepsPermanentIdsAndDetachesGamesThatLeftTheLibrary() {
        val linked = register(game("/games/a", title = "A")).single().copy(createdAt = 7L)
        val parked = register(game("/games/b", title = "B")).single().let {
            it.copy(
                boundUri = null, detachedAt = 9L, replacedBy = linked.dossierId, notesKey = "/games/a-old",
                pendingMoves = DossierMove.encode(DossierMove.parkSaves("/games/b", it.dossierId, it.toModel())),
            )
        }
        val text = DossierBackupCodec.encode(listOf(linked, parked))
        assertEquals(listOf(linked, parked), DossierBackupCodec.decode(text))

        val restored = DossierBackupCodec.decode(text).map { DossierBackupCodec.reconcile(it, games = emptyList()) }
        assertEquals(listOf(linked.dossierId, parked.dossierId), restored.map { it.dossierId })
        assertTrue(restored.all { it.boundUri == null && it.detachedAt != null })
        assertEquals("/games/a", restored.first().reattachUri)
        assertEquals(linked, DossierBackupCodec.reconcile(linked, listOf(game("/games/a"))))
        assertNull(DossierBackupCodec.reconcile(linked, listOf(game("/games/a", EngineType.ONS))).boundUri)
    }

    @Test
    fun mirrorWrittenByTheSingleKeyTestBuildStillRestores() {
        val row = register(game("/games/a")).single()
        fun legacy(change: (org.json.JSONObject) -> Unit) = org.json.JSONArray(DossierBackupCodec.encode(listOf(row))).let {
            val item = it.getJSONObject(0)
            listOf("reattach", "playtime", "settings", "notes", "guide").forEach(item::remove)
            change(item)
            DossierBackupCodec.decode(it.toString()).single()
        }
        val linked = legacy { it.put("key", "/games/a") }
        assertEquals(GameKeys.of("/games/a"), linked.keys)
        assertNull(linked.reattachUri)
        val detached = legacy { it.put("key", "/games/a").remove("bound") }
        assertEquals("/games/a", detached.reattachUri)
        val parked = legacy { it.put("key", "dossier:x").remove("bound") }
        assertNull(parked.reattachUri)
        val unfinished = legacy {
            it.put("key", "dossier:x").remove("bound")
            it.put("moves", """[{"store":"NOTES","from":"/games/a","to":"dossier:x"}]""")
        }
        assertEquals("/games/a", unfinished.notesKey)
        assertNull(unfinished.pendingMoves)
    }

    @Test
    fun damagedMirrorNeverBlocksStartup() {
        assertTrue(DossierBackupCodec.decode(null).isEmpty())
        assertTrue(DossierBackupCodec.decode("not json").isEmpty())
        val row = register(game("/games/a")).single()
        val text = DossierBackupCodec.encode(listOf(row, row.copy(dossierId = "other")))
        // 同一时长键只能属于一份档案，否则写回时会违反唯一约束。
        assertEquals(listOf(row), DossierBackupCodec.decode(text))
    }

    @Test
    fun finishingAMoveKeepsStepsAppendedWhileItRan() {
        // 搬动途中同一路径又扫到了另一种引擎的游戏：登记流程在日志末尾追加收走存档的步骤。
        val running = DossierMove(DossierStore.SAVES, dossierDataKey("id-1"), "/games/a", "KIRIKIRI")
        val row = register(game("/games/a")).single().copy(pendingMoves = DossierMove.encode(listOf(running)))
        val detached = DossierLedger.detach(row, game("/games/a"), now = 20L)
        val released = register(game("/games/a", EngineType.ONS), detached).first()

        val left = DossierMove.decode(DossierMove.complete(released.pendingMoves, running))
        assertEquals(DossierMove.parkSaves("/games/a", released.dossierId, detached.toModel()), left)
        assertNull(DossierMove.complete(DossierMove.encode(listOf(running)), running))
        assertNull(DossierMove.complete(null, running))
        // 同一步排了两次时只划掉一次。
        val twice = DossierMove.encode(listOf(running, running))
        assertEquals(listOf(running), DossierMove.decode(DossierMove.complete(twice, running)))
    }

    @Test
    fun stepsOfAnUnknownKindAreSkipped() {
        val text = """[{"store":"NOTES","from":"a","to":"b"},{"store":"PLAYTIME","from":"a","to":"b"}]"""
        assertEquals(listOf(DossierStore.PLAYTIME), DossierMove.decode(text).map { it.store })
    }

    @Test
    fun pendingStepsOfAnotherDossierAlsoBlockTheReplacedOne() {
        val main = register(game("/games/new")).single()
        val replaced = register(game("/games/x")).single().copy(boundUri = null)
        val other = register(game("/games/other")).single()
        val waiting = main.copy(
            pendingMoves = DossierMove.encode(listOf(DossierMove(DossierStore.PLAYTIME, "/games/x", "/games/new"))),
        )
        assertTrue(DossierMove.touches(replaced, listOf(waiting)))
        assertTrue(DossierMove.touches(waiting, listOf(waiting)))
        assertFalse(DossierMove.touches(other, listOf(waiting)))
        assertFalse(DossierMove.touches(replaced, emptyList()))
    }

    @Test
    fun playtimeWaitingToBeMergedIsNotAnOrphan() {
        val row = register(game("/games/b")).single().copy(
            pendingMoves = DossierMove.encode(listOf(DossierMove(DossierStore.PLAYTIME, "/games/a", "/games/b"))),
        )
        assertTrue(orphanDossiers(listOf("/games/a"), listOf(row), 30L, { it }, ::ids).isEmpty())
        assertEquals(1, orphanDossiers(listOf("/games/a"), listOf(row.copy(pendingMoves = null)), 30L, { it }, ::ids).size)
    }
}
