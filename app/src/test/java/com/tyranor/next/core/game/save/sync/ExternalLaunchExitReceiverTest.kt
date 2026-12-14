package com.tyranor.next.core.game.save.sync

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class ExternalLaunchExitReceiverTest {
    @Test
    fun broadcastTimeoutFinishesPendingResultWithoutCancellingInFlightAck() = runBlocking {
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val ackStarted = CompletableDeferred<Unit>()
            val releaseLock = CompletableDeferred<Unit>()
            val ackCompleted = CompletableDeferred<Unit>()
            val broadcastFinished = CompletableDeferred<Unit>()
            val errors = AtomicInteger(0)

            val job = ExternalLaunchExitReceiver.dispatchExitAck(
                scope = testScope,
                broadcastTimeoutMs = 40L,
                acknowledge = {
                    ackStarted.complete(Unit)
                    releaseLock.await()
                    ackCompleted.complete(Unit)
                    true
                },
                onError = { errors.incrementAndGet() },
                onBroadcastFinished = { broadcastFinished.complete(Unit) },
            )

            withTimeout(2_000L) {
                ackStarted.await()
                broadcastFinished.await()
            }
            // Broadcast wait ended, but ACK job must remain active waiting on the lock.
            assertFalse(ackCompleted.isCompleted)
            assertTrue(job.isActive)

            releaseLock.complete(Unit)
            withTimeout(2_000L) {
                ackCompleted.await()
                job.join()
            }
            assertEquals(0, errors.get())
        } finally {
            testScope.cancel()
        }
    }

    @Test
    fun nonCancellationFailureReportsErrorAndFinishesBroadcast() = runBlocking {
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val broadcastFinished = CompletableDeferred<Unit>()
            val errorRecorded = CompletableDeferred<Exception>()

            val job = ExternalLaunchExitReceiver.dispatchExitAck(
                scope = testScope,
                broadcastTimeoutMs = 2_000L,
                acknowledge = { throw IllegalStateException("disk busy") },
                onError = { errorRecorded.complete(it) },
                onBroadcastFinished = { broadcastFinished.complete(Unit) },
            )

            withTimeout(2_000L) {
                val failure = errorRecorded.await()
                assertTrue(failure is IllegalStateException)
                broadcastFinished.await()
                job.join()
            }
        } finally {
            testScope.cancel()
        }
    }

    @Test
    fun cancellationPropagatesWithoutRecordingErrorAndStillFinishesBroadcast() = runBlocking {
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val broadcastFinished = CompletableDeferred<Unit>()
            val errors = AtomicInteger(0)

            val job = ExternalLaunchExitReceiver.dispatchExitAck(
                scope = testScope,
                broadcastTimeoutMs = 2_000L,
                acknowledge = { throw CancellationException("cancelled") },
                onError = { errors.incrementAndGet() },
                onBroadcastFinished = { broadcastFinished.complete(Unit) },
            )

            withTimeout(2_000L) {
                broadcastFinished.await()
                job.join()
            }
            assertTrue(job.isCancelled)
            assertEquals(0, errors.get())
        } finally {
            testScope.cancel()
        }
    }
}
