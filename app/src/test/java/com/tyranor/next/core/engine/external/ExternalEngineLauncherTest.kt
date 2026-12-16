package com.tyranor.next.core.engine.external

import com.tyranor.next.core.engine.EngineType
import com.tyranor.next.core.game.model.ScanGame
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.fail
import org.junit.Test

class ExternalEngineLauncherTest {
    @Test
    fun prepareRequestRunsPrepareBeforeCancellationCheckAndReturnsReady() {
        val events = mutableListOf<String>()
        val initialRequest = ExternalEngineLaunchRequest(
            game = ScanGame(
                title = "RPG Maker Test",
                uri = "file:///storage/emulated/0/Games/Rpg",
                engine = EngineType.RPGMAKER,
                launchTarget = "[游戏目录]",
            ),
            gameDirectoryPath = "/storage/emulated/0/Games/Rpg",
        )

        val prepared = ExternalEngineLauncher.prepareRequest(
            prepareStep = {
                events += "prepare"
                null
            },
            request = initialRequest,
            cancellationCheck = {
                events += "check"
            },
        )

        val ready = prepared as ExternalEngineLauncher.PreparedLaunchRequest.Ready
        assertEquals(listOf("prepare", "check"), events)
        assertSame(initialRequest, ready.request)
    }

    @Test
    fun prepareRequestSkipsCancellationCheckWhenPrepareFails() {
        val baseRequest = ExternalEngineLaunchRequest(
            game = ScanGame(
                title = "Ruffle Test",
                uri = "file:///storage/emulated/0/Games/Ruffle",
                engine = EngineType.RUFFLE,
                launchTarget = "game.swf",
            ),
            gameDirectoryPath = "/storage/emulated/0/Games/Ruffle",
        )

        var checkedAfterFailure = false
        val expectedFailure = ExternalEngineLaunchResult.failure(ExternalEngineErrorCode.INVALID_GAME_PATH)
        val failed = ExternalEngineLauncher.prepareRequest(
            prepareStep = { expectedFailure },
            request = baseRequest,
            cancellationCheck = { checkedAfterFailure = true },
        )

        val failedResult = failed as ExternalEngineLauncher.PreparedLaunchRequest.Failed
        assertEquals(expectedFailure, failedResult.failure)
        assertFalse(checkedAfterFailure)
    }

    @Test
    fun prepareRequestPropagatesCancellationAfterPrepare() {
        val baseRequest = ExternalEngineLaunchRequest(
            game = ScanGame(
                title = "RenPy Test",
                uri = "file:///storage/emulated/0/Games/RenPy",
                engine = EngineType.RENPY,
                launchTarget = "[游戏目录]",
            ),
            gameDirectoryPath = "/storage/emulated/0/Games/RenPy",
        )

        val expectedCancel = CancellationException("cancelled after prepare")
        try {
            ExternalEngineLauncher.prepareRequest(
                prepareStep = { null },
                request = baseRequest,
                cancellationCheck = { throw expectedCancel },
            )
            fail("Expected cancellation exception after prepare")
        } catch (caught: CancellationException) {
            assertSame(expectedCancel, caught)
        }
    }
}
