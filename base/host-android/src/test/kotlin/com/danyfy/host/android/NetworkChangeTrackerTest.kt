package com.danyfy.host.android

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkChangeTrackerTest {
    @Test
    fun startupAvailableDoesNotDropIdleConnections() {
        val tracker = NetworkChangeTracker()
        assertFalse(tracker.onAvailable(101L))
        assertTrue(tracker.isCurrent(101L))
    }

    @Test
    fun directSwitchAndLossFollowedByReconnectBothSignalChange() {
        val tracker = NetworkChangeTracker()
        assertFalse(tracker.onAvailable(101L))

        // Direct handoff (Wi-Fi -> cellular / another Wi-Fi) without prior onLost.
        assertTrue(tracker.onAvailable(202L))
        assertTrue(tracker.isCurrent(202L))
        assertFalse(tracker.isCurrent(101L))

        // Stale onLost for the replaced network must not clear active handle.
        assertFalse(tracker.onLost(101L))
        assertTrue(tracker.isCurrent(202L))

        // Losing active network then reconnecting (even with same or new handle) must still notify.
        assertTrue(tracker.onLost(202L))
        assertFalse(tracker.isCurrent(202L))
        assertTrue(tracker.onAvailable(303L))
        assertTrue(tracker.onLost(303L))
        assertTrue(tracker.onAvailable(303L))
    }
}
