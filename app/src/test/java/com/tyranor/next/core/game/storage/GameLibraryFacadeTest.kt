package com.tyranor.next.core.game.storage

import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.model.ScanGame
import com.tyranor.next.testing.InMemoryPreferencesContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Before
import org.junit.Test

/**
 * GameLibraryFacade 逐源绑定修订号生命周期回归（ROB-4）：游戏行移除后其修订号条目同步
 * 清理；重加同一 URI 时逐源修订号重新计数，条目代次单独区分。
 */
class GameLibraryFacadeTest {

    private lateinit var context: InMemoryPreferencesContext

    @Before
    fun setUp() {
        context = InMemoryPreferencesContext()
        GameLibraryFacade.resetCachesForTest()
        GameLibraryFacade.skipPersistForTest = true
    }

    @After
    fun tearDown() {
        GameLibraryFacade.resetCachesForTest()
        GameLibraryFacade.skipPersistForTest = false
    }

    private fun game(uri: String) = ScanGame(
        title = "ROB4",
        uri = uri,
        engine = EngineType.KIRIKIRI,
        launchTarget = "data.xp3",
    )

    private fun bumpVndbBinding(uri: String) {
        GameLibraryFacade.updateGameCoverMetadata(context, uri) { it.copy(vndbId = "v17") }
    }

    @Test
    fun removeGameClearsBindingRevisionEntry() {
        val target = game("file:///games/rob4_target")
        val kept = game("file:///games/rob4_keep")
        GameLibraryFacade.seedGamesForTest(listOf(target, kept))
        bumpVndbBinding(target.uri)
        bumpVndbBinding(kept.uri)
        assertNotEquals(
            GameLibraryFacade.BindingRevisionSnapshot(),
            GameLibraryFacade.bindingRevision(target.uri),
        )

        GameLibraryFacade.removeGame(context, target.uri)

        // 条目已移除：修订号回到零代次快照（清空条目），未触碰其他游戏的修订号
        assertEquals(GameLibraryFacade.BindingRevisionSnapshot(), GameLibraryFacade.bindingRevision(target.uri))
        assertNotEquals(GameLibraryFacade.BindingRevisionSnapshot(), GameLibraryFacade.bindingRevision(kept.uri))
    }

    @Test
    fun reAddedGameGetsANewGenerationEvenWithIdenticalSourceRevisions() {
        val target = game("file:///games/rob4_readd")
        GameLibraryFacade.seedGamesForTest(emptyList())
        GameLibraryFacade.updateGames(context) { listOf(target) }
        val staleSnapshot = GameLibraryFacade.bindingRevision(target.uri)

        GameLibraryFacade.removeGame(context, target.uri)
        assertEquals(GameLibraryFacade.BindingRevisionSnapshot(), GameLibraryFacade.bindingRevision(target.uri))

        GameLibraryFacade.updateGames(context) { listOf(target) }
        val current = GameLibraryFacade.bindingRevision(target.uri)
        assertEquals(staleSnapshot.vndb, current.vndb)
        assertNotEquals(staleSnapshot.entryGeneration, current.entryGeneration)
    }
}
