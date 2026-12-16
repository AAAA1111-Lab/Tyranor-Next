package com.tyranor.next.core.game.launch

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class LaunchFailureBusTest {
    @Before
    fun setUp() {
        LaunchFailureBus.clear()
        while (LaunchFailureBus.hasObserver()) {
            LaunchFailureBus.detachObserver()
        }
    }

    @After
    fun tearDown() {
        LaunchFailureBus.clear()
        while (LaunchFailureBus.hasObserver()) {
            LaunchFailureBus.detachObserver()
        }
    }

    @Test
    fun publishIfObservedSkipsBusWhenNoMainScreenObserverIsAttached() {
        val failure = LaunchResult.Failure.StartFailed("boom")
        assertFalse(LaunchFailureBus.hasObserver())
        assertFalse(LaunchFailureBus.publishIfObserved(failure))
        assertNull(LaunchFailureBus.failure.value)
    }

    @Test
    fun publishIfObservedPublishesWhenObserverIsAttached() {
        val failure = LaunchResult.Failure.StartFailed("boom")
        LaunchFailureBus.attachObserver()
        assertTrue(LaunchFailureBus.hasObserver())
        assertTrue(LaunchFailureBus.publishIfObserved(failure))
        assertEquals(failure, LaunchFailureBus.failure.value)

        LaunchFailureBus.detachObserver()
        LaunchFailureBus.detachObserver() // extra detach clamps cleanly at zero
        assertFalse(LaunchFailureBus.hasObserver())
    }

    @Test
    fun dispatchOrFallbackUsesNoticeAndSkipsBusWhenUnlockedAndUnobserved() {
        val failure = LaunchResult.Failure.StartFailed("shortcut-boom")
        var noticeCalls = 0
        LaunchFailureBus.dispatchOrFallback(
            value = failure,
            isLocked = { false },
            showNotice = { _ -> noticeCalls++ },
        )

        assertEquals(1, noticeCalls)
        assertNull(LaunchFailureBus.failure.value)
        assertNull(LaunchFailureBus.consumePending())
    }

    @Test
    fun dispatchOrFallbackPublishesToBusWithoutNoticeWhenObserved() {
        val failure = LaunchResult.Failure.StartFailed("foreground-boom")
        var noticeCalls = 0
        LaunchFailureBus.attachObserver()

        LaunchFailureBus.dispatchOrFallback(
            value = failure,
            isLocked = { false },
            showNotice = { _ -> noticeCalls++ },
        )

        assertEquals(0, noticeCalls)
        assertEquals(failure, LaunchFailureBus.failure.value)
        assertEquals(failure, LaunchFailureBus.consumePending())
        assertNull(LaunchFailureBus.failure.value)
        assertNull(LaunchFailureBus.consumePending())
    }

    @Test
    fun dispatchOrFallbackRetainsFailureWhileLockedAndUnobservedUntilConsumedOnce() {
        val failure = LaunchResult.Failure.StartFailed("locked-shortcut-boom")
        var noticeCalls = 0

        LaunchFailureBus.dispatchOrFallback(
            value = failure,
            isLocked = { true },
            showNotice = { _ -> noticeCalls++ },
        )

        assertEquals(0, noticeCalls)
        assertEquals(failure, LaunchFailureBus.failure.value)
        assertEquals(failure, LaunchFailureBus.consumePending())
        assertNull(LaunchFailureBus.failure.value)
        assertNull(LaunchFailureBus.consumePending())
    }

    @Test
    fun dispatchOrFallbackRetainsFailureWhenNoticeIsSuppressedByLockRace() {
        val failure = LaunchResult.Failure.StartFailed("race-locked-boom")
        var noticeCalls = 0

        LaunchFailureBus.dispatchOrFallback(
            value = failure,
            isLocked = { false },
            showNotice = { onSuppressedWhileLocked ->
                noticeCalls++
                onSuppressedWhileLocked()
            },
        )

        assertEquals(1, noticeCalls)
        assertEquals(failure, LaunchFailureBus.failure.value)
        assertEquals(failure, LaunchFailureBus.consumePending())
        assertNull(LaunchFailureBus.failure.value)
        assertNull(LaunchFailureBus.consumePending())
    }

    @Test
    fun nestedObserversStayActiveUntilLastObserverDetaches() {
        LaunchFailureBus.attachObserver()
        LaunchFailureBus.attachObserver()
        assertTrue(LaunchFailureBus.hasObserver())

        LaunchFailureBus.detachObserver()
        assertTrue(LaunchFailureBus.hasObserver())

        LaunchFailureBus.detachObserver()
        assertFalse(LaunchFailureBus.hasObserver())
    }

    @Test
    fun dispatchOrFallbackPublishesOnlyToBusWhenObservedAndLocked() {
        val failure = LaunchResult.Failure.StartFailed("observed-locked-boom")
        var noticeCalls = 0
        LaunchFailureBus.attachObserver()

        LaunchFailureBus.dispatchOrFallback(
            value = failure,
            isLocked = { true },
            showNotice = { _ -> noticeCalls++ },
        )

        assertEquals(0, noticeCalls)
        assertEquals(failure, LaunchFailureBus.failure.value)
        assertEquals(failure, LaunchFailureBus.consumePending())
        assertNull(LaunchFailureBus.failure.value)
        assertNull(LaunchFailureBus.consumePending())
    }

    @Test
    fun clearDiscardsPendingFailureBeforeNewLaunch() {
        val failure = LaunchResult.Failure.StartFailed("stale-boom")
        LaunchFailureBus.publish(failure)
        assertEquals(failure, LaunchFailureBus.failure.value)

        LaunchFailureBus.clear()
        assertNull(LaunchFailureBus.failure.value)
        assertNull(LaunchFailureBus.consumePending())
    }
}
