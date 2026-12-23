package com.tyranor.next.core.game.model

import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.model.GameTitleLanguage.*
import com.tyranor.next.core.game.scan.GameRecordCodec
import com.tyranor.next.core.game.scan.GameTitleMigration
import com.tyranor.next.core.game.storage.GameEntity
import com.tyranor.next.core.game.storage.GameWithTitles
import com.tyranor.next.core.game.storage.rows
import java.util.Locale
import org.junit.Assert.*
import org.junit.Test

class GameTitlesTest {
    private val old = ScanGame("魔女的夜宴", "/games/サノバウィッチ", EngineType.ONS, "0.txt",
        titles = GameTitles(legacy = "魔女的夜宴"))
    private val online = mapOf(
        SIMPLIFIED to GameLocalizedTitle("魔女的夜宴", source = "vndb"),
        ENGLISH to GameLocalizedTitle("Sabbat of the Witch", source = "vndb"),
    )

    @Test fun upgradeDoesNotLockTheDisplayLanguageOrGuessCustomNames() {
        val game = GameTitleMigration.restoreOriginal(old, "サノバウィッチ")
        assertNull(game.titles.custom)
        assertNull(game.titles.language)
        assertEquals(old.title, game.displayTitle(null))
        assertEquals(old.title, game.displayTitle(ENGLISH))
        assertEquals("サノバウィッチ", game.displayTitle(ORIGINAL))
        val matched = game.copy(titles = game.titles.withScraped(online))
        assertTrue(matched.titles.localized.getValue(SIMPLIFIED).migrated)
        assertEquals("Sabbat of the Witch", matched.displayTitle(ENGLISH))
        assertEquals(old.title, matched.displayTitle(null))
        assertNull(matched.titles.custom)
        assertNull(matched.titles.language)
        val pc = old.copy(engine = EngineType.PC)
        assertSame(pc, GameTitleMigration.restoreOriginal(pc, "dir"))
    }

    @Test fun unresolvedNamesSurviveAnotherScanAndAreNeverCustomUnlessExplicitlyAssigned() {
        val v6 = listOf("我的收藏01", "/games/Original", "ONS", "0.txt") + List(12) { "" }
        val saved = GameRecordCodec.parse(v6.joinToString("\u0001")).single()
        val game = GameTitleMigration.restoreOriginal(saved, "Original")
        assertEquals("我的收藏01", game.displayTitle(null))
        assertEquals("我的收藏01", game.displayTitle(JAPANESE))
        assertEquals("Original", game.displayTitle(ORIGINAL))
        assertNull(game.titles.custom)
        assertNull(game.titles.language)
        assertEquals(game, GameTitleMigration.restoreOriginal(game, "Original"))
        val named = GameTitleEdit(null, null, mapOf(SIMPLIFIED to saved.title), consumeLegacy = true).applyTo(game)
        assertNull(named.titles.legacy)
        assertEquals(saved.title, named.displayTitle(SIMPLIFIED))
        assertEquals("Original", named.displayTitle(JAPANESE))
        assertEquals(saved.title, GameTitleEdit(null, saved.title, emptyMap()).applyTo(game).displayTitle(ORIGINAL))
    }

    @Test fun rollbackMirrorOnlyRestoresMatchingGamesAndNeverOverridesARecentExplicitClear() {
        val v7 = old.copy(titles = GameTitles(custom = "Player", localized = online))
        val backup = mapOf(v7.uri to v7)
        val cleared = GameRecordCodec.serializeGame(old.copy(titles = GameTitles.Empty))
        val downgraded = cleared.substringBeforeLast('\u0001')
        assertEquals(v7.titles, GameRecordCodec.parse(downgraded, backup).single().titles)
        assertEquals(GameTitles.Empty, GameRecordCodec.parse(cleared, backup).single().titles)
        val replaced = downgraded.replace("0.txt", "other.txt")
        assertNull(GameRecordCodec.parse(replaced, backup).single().titles.custom)
        val rebound = GameRecordCodec.serializeGame(old.copy(vndbId = "v123")).substringBeforeLast('\u0001')
        val previous = mapOf(v7.uri to v7.copy(vndbId = "v456"))
        assertNull(GameRecordCodec.parse(rebound, previous).single().titles.custom)
    }

    @Test fun ambiguousLegacyIsNotClassifiedAndRescanRemovesOnlyFalseAutomaticOverrides() {
        val ambiguous = old.titles.withScraped(online + (TRADITIONAL to online.getValue(SIMPLIFIED)))
        assertTrue(ambiguous.localized.values.none { it.migrated })
        val confirmedOriginal = old.titles.withScraped(online).afterScan(old.title)
        assertNull(confirmedOriginal.legacy)
        assertNull(confirmedOriginal.localized.getValue(SIMPLIFIED).manual)
        assertEquals(old.title, confirmedOriginal.localized.getValue(SIMPLIFIED).scraped)
    }

    @Test fun manualOverrideAndRefreshAreIndependentAndResetRevealsLatestValue() {
        val game = old.copy(titles = GameTitles(localized = online))
        val edited = GameTitleEdit(ENGLISH, null, mapOf(ENGLISH to "Personal")).applyTo(game)
        val newer = edited.copy(titles = edited.titles.withScraped(mapOf(ENGLISH to GameLocalizedTitle("Updated"))))
        assertEquals("Personal", newer.displayTitle(SIMPLIFIED))
        val reset = GameTitleEdit(ENGLISH, null, mapOf(ENGLISH to null)).applyTo(newer)
        assertEquals("Updated", reset.displayTitle(SIMPLIFIED))
        assertEquals(old.title, GameTitleEdit(null, null, emptyMap()).applyTo(reset).displayTitle(SIMPLIFIED))
        assertEquals("Pinned", GameTitleEdit(ENGLISH, "Pinned", emptyMap()).applyTo(newer).displayTitle(ORIGINAL))
        assertEquals(old.title, reset.title)
    }

    @Test fun mirrorAndJoinedRoomRowsPreserveOverridesAndSortByDisplayName() {
        val edited = old.copy(titles = old.titles.copy(language = LATIN,
            custom = "Zephyr", localized = online + (LATIN to GameLocalizedTitle("Sanoba Witch", "Uno"))))
        assertEquals(edited, GameRecordCodec.parse(GameRecordCodec.serialize(listOf(edited))).single())
        val entity = GameEntity.from(edited, 1, 2)
        assertEquals(edited, GameWithTitles(entity, edited.titles.rows(old.uri)).toModel())
        assertTrue(entity.titleAliasKeys!!.contains("sanoba witch"))
        val other = ScanGame("Zero", "other", EngineType.ONS, "0.txt")
        assertEquals(listOf(edited, other), sortGames(listOf(other, edited), GameFilterOptions.GAME_SORT_ALPHA, ENGLISH))
        assertEquals(TRADITIONAL, GameTitleLanguage.forLocale(Locale.forLanguageTag("zh-HK")))
        assertEquals(SIMPLIFIED, GameTitleLanguage.forLocale(Locale.forLanguageTag("zh-Hans-TW")))
    }

    @Test fun oldNextMoeCompoundsAndNewPreferredAliasesSurviveRoomAndRollbackMirror() {
        val game = old.copy(titles = GameTitles(localized = mapOf(
            SIMPLIFIED to GameLocalizedTitle("CLANNAD | 克兰纳德", source = "nextmoe"),
            TRADITIONAL to GameLocalizedTitle("甲 / 乙", manual = "手动 | 不拆分", source = "nextmoe"),
        )))
        fun fromRoom(g: ScanGame) = GameWithTitles(GameEntity.from(g, 1, 2), g.titles.rows(g.uri)).toModel()
        fun fromMirror(g: ScanGame) = GameRecordCodec.parse(GameRecordCodec.serialize(listOf(g))).single()
        val restored = fromRoom(game)
        assertEquals(restored, fromMirror(game))
        assertEquals("克兰纳德", restored.displayTitle(SIMPLIFIED))
        assertEquals("手动 | 不拆分", restored.displayTitle(TRADITIONAL))
        val selected = restored.copy(titles = restored.titles.withScraped(mapOf(
            SIMPLIFIED to GameLocalizedTitle("CLANNAD", source = "nextmoe", alternatives = listOf("克兰纳德")),
        )))
        assertEquals(selected, fromRoom(selected))
        assertEquals(selected, fromMirror(selected))
        assertTrue(GameEntity.from(selected, 1, 2).titleAliasKeys!!.contains("克兰纳德"))
    }
}
