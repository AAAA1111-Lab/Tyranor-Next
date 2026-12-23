package com.tyranor.next.core.game.dossier

import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.model.GameTitles
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.core.game.storage.GameDossierEntity
import com.tyranor.next.core.game.storage.GameKeys
import com.tyranor.next.core.game.storage.dossierDataKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DossierLinkPlanTest {
    private val saved = ScanGame(
        title = "旧标题", uri = "/old/game", engine = EngineType.ONS, launchTarget = "arc.nsa",
        coverUri = "file:///covers/saved.jpg", vndbId = "v1", launchFile = "old.exe", openTime = 50L,
    )
    private val live = ScanGame(
        title = "game", uri = "/new/game", engine = EngineType.ONS, launchTarget = "arc.nsa",
        coverUri = "file:///covers/live.jpg", vndbId = "v2", launchFile = "new.exe", openTime = 80L,
    )
    private val dossier =
        GameDossierEntity.create("saved", saved, now = 1L, boundUri = null, reattachUri = saved.uri, detachedAt = 2L)

    private fun plan(presence: DossierPresence, side: DossierSide? = null) = DossierLinkPlan(
        DossierField.entries.associateWith { presence },
        if (side == null) emptyMap() else DossierField.entries.associateWith { side },
    )

    private val current = GameDossierEntity.create("current", live, now = 3L)

    private fun DossierLinkPlan.steps() = moves(dossier, current, live)

    private fun keys(key: String) = GameKeys.of(key)

    /** 与真实执行方同样的约束：目标有内容就拒绝，源为空视为已完成。 */
    private class FakeStores(initial: Map<Pair<DossierStore, String>, String>) {
        val data = initial.toMutableMap()

        fun run(moves: List<DossierMove>) = moves.forEach { move ->
            val value = data[move.store to move.from] ?: return@forEach
            if (move.store == DossierStore.PLAYTIME) {
                data.merge(move.store to move.to, value) { a, b -> "$a+$b" }
            } else {
                val target = data[move.store to move.to]
                check(target == null || target == value) { "overwrote ${move.store} at ${move.to}" }
                data[move.store to move.to] = value
            }
            data.remove(move.store to move.from)
        }

        fun at(key: String, store: DossierStore) = data[store to key]
    }

    private fun bothSides() = FakeStores(
        mapOf(
            (DossierStore.PLAYTIME to saved.uri) to "dossier",
            (DossierStore.PLAYTIME to live.uri) to "game",
            (DossierStore.SAVES to saved.uri) to "dossier",
            (DossierStore.SAVES to live.uri) to "game",
        ),
    )

    @Test
    fun conflictsRequireAnExplicitChoice() {
        assertFalse(plan(DossierPresence.CONFLICT).complete)
        assertTrue(plan(DossierPresence.CONFLICT, DossierSide.GAME).complete)
        assertTrue(plan(DossierPresence.DOSSIER_ONLY).complete)
        // 冲突没有选择时不会默认使用档案。
        assertFalse(plan(DossierPresence.CONFLICT).takesDossier(DossierField.SETTINGS))
    }

    @Test
    fun choosingWhichSideToKeepOnlyRepointsKeys() {
        val take = plan(DossierPresence.CONFLICT, DossierSide.DOSSIER)
        assertEquals(dossier.keys, take.linkedKeys(dossier.keys, current.keys))
        assertEquals(current.keys, take.replacedKeys(dossier.keys, current.keys))

        val keep = plan(DossierPresence.CONFLICT, DossierSide.GAME)
        assertEquals(keys(live.uri).copy(playtime = saved.uri), keep.linkedKeys(dossier.keys, current.keys))
        assertEquals(keys(saved.uri).copy(playtime = live.uri), keep.replacedKeys(dossier.keys, current.keys))
    }

    @Test
    fun everyKeyEndsUpWithExactlyOneDossier() {
        for (presence in DossierPresence.entries) {
            for (side in DossierSide.entries) {
                val plan = plan(presence, side)
                val linked = plan.linkedKeys(dossier.keys, current.keys)
                val replaced = plan.replacedKeys(dossier.keys, current.keys)
                for (pick in listOf<(GameKeys) -> String>({ it.playtime }, { it.settings }, { it.notes }, { it.guide })) {
                    assertEquals("$presence $side", setOf(saved.uri, live.uri), setOf(pick(linked), pick(replaced)))
                }
            }
        }
    }

    @Test
    fun choosingTheDossierKeepsTheReplacedSavesAndMergesPlaytimeOnce() {
        val stores = bothSides()
        stores.run(plan(DossierPresence.CONFLICT, DossierSide.DOSSIER).steps())
        assertEquals("dossier", stores.at(live.uri, DossierStore.SAVES))
        assertEquals("game", stores.at(dossierDataKey("current"), DossierStore.SAVES))
        assertTrue(
            plan(DossierPresence.CONFLICT, DossierSide.DOSSIER).steps().any {
                it.store == DossierStore.SAVE_VERSIONS && it.from == live.uri && it.to == dossierDataKey("current")
            },
        )
        assertNull(stores.at(saved.uri, DossierStore.SAVES))
        assertEquals("dossier+game", stores.at(saved.uri, DossierStore.PLAYTIME))
        assertNull(stores.at(live.uri, DossierStore.PLAYTIME))
    }

    @Test
    fun keepingTheGameLeavesItsSavesUntouched() {
        val stores = bothSides()
        stores.run(plan(DossierPresence.CONFLICT, DossierSide.GAME).steps())
        assertEquals("game", stores.at(live.uri, DossierStore.SAVES))
        assertEquals("dossier", stores.at(dossierDataKey("saved"), DossierStore.SAVES))
    }

    @Test
    fun interruptedMovesCanBeReplayedFromAnyStep() {
        for (side in DossierSide.entries) {
            val moves = plan(DossierPresence.CONFLICT, side).steps()
            val expected = bothSides().apply { run(moves) }.data
            for (executed in moves.indices) {
                // 第 executed 步已经生效但还没记进日志：续做时会重复这一步。
                val stores = bothSides()
                stores.run(moves.take(executed + 1))
                stores.run(DossierMove.decode(DossierMove.encode(moves.drop(executed))))
                assertEquals("$side after step $executed", expected, stores.data)
            }
        }
    }

    @Test
    fun heldSavesStayInTheDossier() {
        val presence = DossierField.entries.associateWith {
            if (it == DossierField.SAVES) DossierPresence.NEITHER else DossierPresence.DOSSIER_ONLY
        }
        val moves = DossierLinkPlan(presence, emptyMap()).steps()
        assertTrue(moves.none { it.store == DossierStore.SAVES && it.to == live.uri })
    }

    @Test
    fun sameFolderNameDoesNotMoveSharedSaves() {
        val presence = DossierField.entries.associateWith { DossierPresence.NEITHER }
        val moves = DossierLinkPlan(presence, emptyMap()).moves(dossier, current, live, sameSaveDirectory = true)
        assertTrue(moves.none { it.store == DossierStore.SAVES })
    }

    @Test
    fun choosingDossierDoesNotBorrowCoverOrBindingsFromRejectedWork() {
        val source = dossier.copy(coverUri = null, bangumiId = null)
        val target = live.copy(bangumiId = "b2")
        val plan = DossierLinkPlan(
            mapOf(DossierField.PROFILE to DossierPresence.CONFLICT),
            mapOf(DossierField.PROFILE to DossierSide.DOSSIER),
        )
        val selected = plan.mergedProfile(source, target) { true }
        assertEquals("v1", selected.vndbId)
        assertNull(selected.bangumiId)
        assertNull(selected.coverUri)
        assertEquals(target, plan.replacedProfile(source, target))
    }

    @Test
    fun profileAndLaunchFileFollowTheirOwnChoices() {
        val choices = mapOf(DossierField.PROFILE to DossierSide.DOSSIER, DossierField.SETTINGS to DossierSide.GAME)
        val plan = DossierLinkPlan(choices.mapValues { DossierPresence.CONFLICT }, choices)
        val linked = plan.mergedProfile(dossier, live) { true }
        assertEquals(live.uri, linked.uri)
        assertEquals("旧标题", linked.title)
        assertEquals("v1", linked.vndbId)
        assertEquals("file:///covers/saved.jpg", linked.coverUri)
        assertEquals("new.exe", linked.launchFile)
        assertEquals(80L, linked.openTime)

        val replaced = plan.replacedProfile(dossier, live)
        assertEquals("game", replaced.title)
        assertEquals("v2", replaced.vndbId)
        assertEquals("old.exe", replaced.launchFile)
        assertTrue(plan.keepsReplaced)
    }

    @Test
    fun linkingAFreshGameRestoresEverythingWithoutLeftovers() {
        val plan = plan(DossierPresence.DOSSIER_ONLY)
        val fresh = live.copy(coverUri = null, vndbId = null, launchFile = null, openTime = 0L)
        assertEquals(DossierPresence.DOSSIER_ONLY, profiles(saved, fresh.copy(titles = GameTitles(legacy = fresh.title))))
        val linked = plan.mergedProfile(dossier, fresh) { true }
        assertEquals("old.exe", linked.launchFile)
        assertEquals(50L, linked.openTime)
        assertFalse(plan.keepsReplaced)
        assertTrue(plan.steps().none { it.to == dossierDataKey("current") })
    }

    @Test
    fun matchingOnlyRanksCandidates() {
        val folder = { uri: String -> uri.substringAfterLast('/') }
        assertEquals(DossierMatch.SAME_WORK, matchDossier(live, live.copy(uri = "/x", title = "y"), folder))
        assertEquals(DossierMatch.SAME_NAME, matchDossier(live, saved, folder))
        val unrelated = ScanGame("其他", "/other", EngineType.ONS, "arc.nsa")
        assertEquals(DossierMatch.NONE, matchDossier(live, unrelated, folder))
        // 两边都没有绑定时不能因为空值相等而算作同一部作品。
        assertEquals(DossierMatch.NONE, matchDossier(unrelated, unrelated.copy(title = "z", uri = "/z"), folder))
    }

    private fun profiles(dossier: ScanGame, game: ScanGame) =
        compareProfiles(dossier, game, { it.startsWith("file:///covers/") }) { it.substringAfterLast('/') }

    @Test
    fun aRenamedGameIsNotSilentlyOverwrittenByTheDossier() {
        val renamed = live.copy(title = "我起的名字", coverUri = null, vndbId = null)
        assertEquals(DossierPresence.CONFLICT, profiles(saved, renamed))
        // 绑定和封面都相同，只有名称不同，也要由用户选择。
        assertEquals(DossierPresence.CONFLICT, profiles(saved, saved.copy(uri = live.uri, title = "我起的名字")))

        val presence = DossierField.entries.associateWith { DossierPresence.NEITHER } +
            (DossierField.PROFILE to DossierPresence.CONFLICT)
        val keep = DossierLinkPlan(presence, mapOf(DossierField.PROFILE to DossierSide.GAME))
        assertEquals("我起的名字", keep.mergedProfile(dossier, renamed) { true }.title)
        assertEquals("旧标题", keep.replacedProfile(dossier, renamed).title)
        val take = DossierLinkPlan(presence, mapOf(DossierField.PROFILE to DossierSide.DOSSIER))
        assertEquals("旧标题", take.mergedProfile(dossier, renamed) { true }.title)
        assertEquals("我起的名字", take.replacedProfile(dossier, renamed).title)
        assertTrue(take.keepsReplaced)
    }

    @Test
    fun defaultFolderNamesNeverAskForAChoice() {
        val fresh = live.copy(coverUri = null, vndbId = null)
        assertEquals(DossierPresence.DOSSIER_ONLY, profiles(saved, fresh))
        assertEquals(DossierPresence.SAME, profiles(saved, saved.copy(uri = live.uri, title = "game")))
        // 档案只有默认名称、没有绑定时，当前改过的名称直接保留。
        val plain = saved.copy(coverUri = null, vndbId = null, title = "game")
        assertEquals(DossierPresence.GAME_ONLY, profiles(plain, fresh.copy(title = "我起的名字")))
        assertEquals(DossierPresence.DOSSIER_ONLY, profiles(plain, fresh))
        assertEquals(DossierPresence.NEITHER, profiles(plain.copy(engine = EngineType.UNKNOWN), fresh))
    }

    @Test
    fun theSameCustomNameIsNotAConflict() {
        val named = saved.copy(coverUri = null, vndbId = null)
        assertEquals(DossierPresence.GAME_ONLY, profiles(named, live.copy(title = named.title)))
        assertEquals(DossierPresence.SAME, profiles(saved, saved.copy(uri = live.uri)))
    }

    @Test
    fun profileChangedInTheBackgroundIsDetected() {
        assertTrue(sameDossierProfile(live, live.copy(openTime = 999L)))
        assertTrue(sameDossierProfile(live.copy(coverSource = null), live.copy(coverSource = "")))
        assertFalse(sameDossierProfile(live, live.copy(coverUri = "file:///covers/new.jpg")))
        assertFalse(sameDossierProfile(live, live.copy(bangumiId = "9")))
    }
}
