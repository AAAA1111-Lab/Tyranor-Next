package com.tyranor.next.ui.game

import com.tyranor.next.core.cover.CoverErrorCode
import com.tyranor.next.core.cover.CoverSearchException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ManualCoverBindsTest {
    @Test fun failedCommitIsNotTreatedAsAnImageDownloadError() = runBlocking {
        val binds = ManualCoverBinds()
        val result = binds.run("game", 42L) { throw CoverSearchException(CoverErrorCode.SAVE_FAILED) }
        assertEquals(null, result)
        assertEquals(42L, binds.failedSession)
        assertEquals(CoverErrorCode.SAVE_FAILED, binds.failure)
        binds.run("game", 43L) { null }
        assertEquals(null, binds.failure)
    }

    @Test fun cancelledScreenKeepsTheGameBusyUntilItsBlockingWriteReturns() = runBlocking {
        val binds = ManualCoverBinds()
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val job = launch {
            binds.run("first", 1L) {
                started.complete(Unit)
                check(release.await(10, TimeUnit.SECONDS))
                null
            }
        }
        try {
            withTimeout(5_000) { started.await() }
            job.cancel()
            assertTrue(binds.isBinding("first"))
            assertFalse(binds.isBinding("second"))
            binds.run("first", 2L) { error("overlapping write after recreation") }
        } finally {
            release.countDown()
            job.join()
        }
        assertFalse(binds.isBinding("first"))
        assertEquals(1L, binds.failedSession)
    }
}
